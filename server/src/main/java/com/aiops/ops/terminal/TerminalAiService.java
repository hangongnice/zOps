package com.aiops.ops.terminal;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmUserContext;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 终端 AI 助手：把「@ai 说人话」翻译成一条 shell 命令，回填到命令行上等用户回车。
 *
 * <p>采用「只生成、不执行」的交互策略：命令最终由用户在终端里按回车触发，
 * 所以这里不做命令护栏，只按用户维护的风险清单挡明显危险的生成结果。
 */
@Service
public class TerminalAiService {

    static final String KEY_ENABLED = "terminal.ai.enabled";
    static final String KEY_PREFIX = "terminal.ai.prefix";
    static final String KEY_RISK = "terminal.ai.risk_commands";

    static final String DEFAULT_PREFIX = "@ai";
    static final List<String> PREFIXES = List.of("@ai", "#ai", "/ai");

    /** 默认内置高危命令清单：这些片段一旦出现在生成命令里就直接拦下。 */
    static final List<String> DEFAULT_RISK = List.of(
        "rm", "mkfs", "dd if=", "dd of=/dev/", "wipefs", "fdisk", "parted", "sfdisk",
        "shred", "curl | sh", "wget | sh", "chmod -R 777 /", "shutdown", "reboot",
        "poweroff", "init 0", ":(){ :|:& };:");

    private static final int MAX_ITEMS = 200;
    private static final int MAX_ITEM_LEN = 200;
    private static final int MAX_QUESTION = 1000;
    private static final int MAX_COMMAND = 4000;

    private final SystemConfigService config;
    private final LlmClient llm;

    public TerminalAiService(SystemConfigService config, LlmClient llm) {
        this.config = config;
        this.llm = llm;
    }

    public record Settings(boolean enabled, String prefix, List<String> riskCommands) {
    }

    public Settings load() {
        String enabled = config.get(KEY_ENABLED);
        String prefix = config.get(KEY_PREFIX);
        List<String> risk = split(config.get(KEY_RISK));
        return new Settings(
            "true".equalsIgnoreCase(enabled == null ? "" : enabled.trim()),
            prefix == null || prefix.isBlank() ? DEFAULT_PREFIX : prefix.trim(),
            risk.isEmpty() ? DEFAULT_RISK : risk);
    }

    public Settings save(Boolean enabled, String prefix, List<String> riskCommands) {
        String p = prefix == null ? "" : prefix.trim();
        if (!PREFIXES.contains(p)) {
            throw new BizException(400, "触发前缀只能是 " + String.join(" / ", PREFIXES));
        }
        List<String> clean = new ArrayList<>(new LinkedHashSet<>(cleanItems(riskCommands)));
        config.set(KEY_ENABLED, Boolean.TRUE.equals(enabled) ? "true" : "false");
        config.set(KEY_PREFIX, p);
        config.set(KEY_RISK, String.join("\n", clean));
        return new Settings(Boolean.TRUE.equals(enabled), p, clean.isEmpty() ? DEFAULT_RISK : clean);
    }

    /** 命令行是否以触发前缀开头。前缀后面必须跟空格或以空格结束的整词。 */
    public static boolean matchesPrefix(String line, String prefix) {
        String l = line == null ? "" : line.trim();
        String p = prefix == null ? "" : prefix.trim();
        if (l.isEmpty() || p.isEmpty()) {
            return false;
        }
        return l.equals(p) || l.startsWith(p + " ");
    }

    /** 取出前缀后面的自然语言；没有内容时返回空串。 */
    public static String promptOf(String line, String prefix) {
        String l = line == null ? "" : line.trim();
        String p = prefix == null ? "" : prefix.trim();
        if (!matchesPrefix(l, p)) {
            return "";
        }
        return l.substring(p.length()).trim();
    }

    /**
     * 前端回传的是整行屏幕内容，通常带着提示符（{@code root@x:~# @ai 找大文件}）。
     * 这里把提示符切掉再判断，切不掉就原样返回，宁可不触发也不误触发。
     */
    public static String normalizeLine(String raw, String prefix) {
        String line = raw == null ? "" : raw.trim();
        String p = prefix == null ? "" : prefix.trim();
        if (line.isEmpty() || p.isEmpty() || matchesPrefix(line, p)) {
            return line;
        }
        int idx = line.indexOf(p);
        if (idx < 0) {
            return line;
        }
        for (String marker : List.of("# ", "$ ", "% ", "> ")) {
            int m = line.lastIndexOf(marker, idx);
            if (m < 0) {
                continue;
            }
            String promptPart = line.substring(0, m).trim();
            if (!promptPart.isEmpty() && promptPart.indexOf('\'') < 0
                    && promptPart.indexOf('"') < 0 && promptPart.indexOf('`') < 0) {
                return line.substring(m + marker.length()).trim();
            }
        }
        return line;
    }

    /**
     * 生成命令。失败时抛 {@link LlmClient.LlmException}，由调用方转成用户在终端里看到的提示。
     *
     * @return 单行命令；模型没给出可用内容时返回空串
     */
    public String generate(Long userId, boolean admin, String question, String shell,
                           List<String> recentCommands) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            return "";
        }
        if (q.length() > MAX_QUESTION) {
            throw new BizException(400, "问题太长，请控制在 " + MAX_QUESTION + " 字以内");
        }
        String command;
        LlmUserContext.set(userId, admin);
        try {
            command = llm.chat(List.of(
                LlmClient.ChatMessage.system(SYSTEM_PROMPT),
                LlmClient.ChatMessage.user(userPrompt(q, shell, recentCommands))));
        } finally {
            LlmUserContext.clear();
        }
        String cleaned = sanitize(command);
        if (cleaned.length() > MAX_COMMAND) {
            throw new BizException(400, "生成的命令过长，请把需求说具体一些");
        }
        return cleaned;
    }

    public static boolean isRiskCommand(String command, List<String> rules) {
        String c = command == null ? "" : command.toLowerCase(Locale.ROOT).trim();
        if (c.isEmpty()) {
            return false;
        }
        for (String rule : rules == null ? List.<String>of() : rules) {
            String r = rule == null ? "" : rule.toLowerCase(Locale.ROOT).trim();
            if (!r.isEmpty() && c.contains(r)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 模型经常裹着 ```bash 或加一句解释，这里只留第一行真正的命令。
     * 带控制字符的输出一律作废——把转义序列塞进终端等于让远端执行看不见的东西。
     */
    static String sanitize(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return "";
        }
        text = text.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "").trim();
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            if (l.toLowerCase(Locale.ROOT).startsWith("command:")) {
                l = l.substring("command:".length()).trim();
            }
            l = stripBackticks(l);
            if (l.isEmpty() || !isPrintableSingleLine(l)) {
                return "";
            }
            return l;
        }
        return "";
    }

    private static String stripBackticks(String s) {
        String out = s.strip();
        while (out.startsWith("`")) {
            out = out.substring(1);
        }
        while (out.endsWith("`")) {
            out = out.substring(0, out.length() - 1);
        }
        return out.strip();
    }

    private static boolean isPrintableSingleLine(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u001b' || Character.isISOControl(c)) {
                return false;
            }
            int type = Character.getType(c);
            if (type == Character.FORMAT) {
                return false;
            }
        }
        return true;
    }

    private static List<String> cleanItems(List<String> items) {
        if (items == null) {
            return List.of();
        }
        if (items.size() > MAX_ITEMS) {
            throw new BizException(400, "最多 " + MAX_ITEMS + " 条");
        }
        List<String> out = new ArrayList<>();
        for (String item : items) {
            if (item == null) {
                continue;
            }
            String t = item.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.length() > MAX_ITEM_LEN) {
                throw new BizException(400, "单条规则过长（上限 " + MAX_ITEM_LEN + " 字）");
            }
            out.add(t);
        }
        return out;
    }

    private static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static final String SYSTEM_PROMPT = """
        You are a shell command generator.
        Return exactly one command suitable for direct execution in the user's shell.
        Do not include markdown, code fences, explanations, numbering, comments, or backticks.
        If multiple commands are required, join them with shell operators in a single line.
        Prefer safe, non-destructive commands unless the user explicitly asks for destructive behavior.
        Preserve the user's language when filenames or arguments are ambiguous, but output only the command.
        """;

    private static String userPrompt(String question, String shell, List<String> recentCommands) {
        StringBuilder sb = new StringBuilder();
        sb.append("Task:\n").append(question);
        if (shell != null && !shell.isBlank()) {
            sb.append("\n\nEnvironment:\nShell: ").append(shell.trim())
                .append("\nOperating system: Linux");
        }
        if (recentCommands != null && !recentCommands.isEmpty()) {
            sb.append("\n\nRecent commands:\n");
            for (String c : recentCommands) {
                if (c != null && !c.isBlank()) {
                    sb.append("- ").append(c.trim()).append('\n');
                }
            }
        }
        sb.append("\nOutput requirement:\nReturn one shell command only.");
        return sb.toString();
    }
}
