package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.ArrayList;
import java.util.List;

/** Shell syntax helpers shared by diagnosis and deployment checks. */
public final class ShellTokenizer {
    private ShellTokenizer() {}

    static final String SEPARATORS = ";|&\n";

    /**
     * 把「命令位置上的分组符」剥掉，返回剥离后的命令；没有可剥的返回 null。
     *
     * <p>为什么需要：{@code (rm -rf /)}、{@code {reboot}}、{@code !(reboot)} 在 shell 里
     * 等价于执行内层命令，而分词器会把 {@code (rm} 当成一个完整的命令名 —— 不在任何名单里，
     * 于是部署模式落到「未知命令 = 普通写」，零审批执行；排查模式则把 {@code (df -h)}
     * 误判成写操作。剥离只影响判定对象，真正发给 sshd 的仍是原始命令。
     *
     * <p>只剥「词首的 {@code ( { !}」与「配对词尾的 {@code ) }}」：
     * {@code --exclude={a,b}}、{@code ${HOME}} 这类词内花括号是参数的一部分，剥了会改变判定；
     * 转义的 {@code \(}（如 find 的分组）与引号里的内容同样不动。
     */
    public static String stripGrouping(String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return null;
        }
        StringBuilder out = new StringBuilder(cmd.length());
        boolean changed = false;
        char quote = 0;
        boolean atWordStart = true;
        int paren = 0;
        int brace = 0;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote != 0) {
                out.append(c);
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\\') {
                // 转义字符：原样保留下一个字符（含 \( \) \{ \}），不参与分组剥离
                out.append(c);
                if (i + 1 < cmd.length()) {
                    out.append(cmd.charAt(++i));
                }
                atWordStart = false;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                out.append(c);
                atWordStart = false;
                continue;
            }
            boolean separator = Character.isWhitespace(c) || c == ';' || c == '|' || c == '&';
            if (atWordStart && (c == '(' || c == '{' || c == '!')) {
                // `!reboot` 在 shell 里不是「取反 + reboot」，而是另一个命令名，不能剥
                if (c == '!' && i + 1 < cmd.length()
                    && !Character.isWhitespace(cmd.charAt(i + 1))
                    && cmd.charAt(i + 1) != '(') {
                    out.append(c);
                    atWordStart = false;
                    continue;
                }
                if (c == '(') {
                    paren++;
                }
                if (c == '{') {
                    brace++;
                }
                out.append(' ');
                changed = true;
                atWordStart = true;
                continue;
            }
            if (c == ')' && paren > 0) {
                paren--;
                out.append(' ');
                changed = true;
                atWordStart = false;
                continue;
            }
            if (c == '}' && brace > 0) {
                brace--;
                out.append(' ');
                changed = true;
                atWordStart = false;
                continue;
            }
            out.append(c);
            atWordStart = separator;
        }
        return changed ? out.toString().trim() : null;
    }

    /**
     * 硬底线：命令替换一律拒绝。返回 null 表示通过。
     *
     * <p>独立成方法是为了让排查与部署两条分支共用同一份判定，
     * 避免「部署模式少判一条」这种漏洞。
     */
    public static GuardDecision checkHardBottom(String command) {
        if (command == null || command.isBlank()) {
            return GuardDecision.hardBlock("命令为空");
        }
        String cmd = command.trim();

        if (cmd.contains("`")) {
            return GuardDecision.hardBlock("命令中包含反引号命令替换，内容无法静态判定，不允许执行");
        }
        if (cmd.contains("$(")) {
            return GuardDecision.hardBlock("命令中包含 $(...) 命令替换，内容无法静态判定，不允许执行");
        }
        // <(...) 在子 shell 中真实执行，可绕过 cat/grep/df 等白名单命令的判定，
        // 与 $(...) 属同一威胁模型；=( 为 zsh 等价形态，一并拦截。
        if (cmd.contains("<(")) {
            return GuardDecision.hardBlock("命令中包含 <(...) 进程替换，内容无法静态判定，不允许执行");
        }
        if (cmd.contains("=(")) {
            return GuardDecision.hardBlock("命令中包含 =(...) 进程替换，内容无法静态判定，不允许执行");
        }
        return null;
    }

    /** 形如 KEY=value 的前导环境变量赋值；变量名必须是合法 shell 标识符。 */
    public static boolean isEnvAssignment(String token) {
        int eq = token.indexOf('=');
        if (eq <= 0) {
            return false;
        }
        for (int i = 0; i < eq; i++) {
            char c = token.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_'
                || (i > 0 && c >= '0' && c <= '9');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * 把 heredoc 的正文抹成空行，只保留命令骨架。
     *
     * <p>heredoc 正文是「要写入文件的数据」，不是要执行的命令。当前分词器按换行
     * 切开逐段判定，正文里出现 docker、kubectl 等字样就会被当成命令拒绝
     * （真实记录：写 DEPLOY.md 时被误拦）。
     *
     * <p>未闭合的 heredoc：正文一直延伸到命令末尾（POSIX shell 语义），后续行
     * 都是被写进 heredoc 的数据、不会被 shell 执行 —— 剥掉它们与真实执行语义一致。
     * 这与 {@code <<<}（here-string，单行结构）不同：后者之后的行是独立命令，
     * {@link #heredocStart} 会跳过它，不做正文剥离。
     */
    public static String stripHeredocBodies(String cmd) {
        if (cmd == null || !cmd.contains("<<")) {
            return cmd;
        }
        String[] lines = cmd.split("\n", -1);
        StringBuilder out = new StringBuilder(cmd.length());
        String terminator = null;
        boolean stripTabs = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (terminator != null) {
                String probe = stripTabs ? line.replaceFirst("^\t+", "") : line;
                if (probe.trim().equals(terminator)) {
                    terminator = null;
                    stripTabs = false;
                }
                out.append('\n');
                continue;
            }
            out.append(line);
            if (i < lines.length - 1) {
                out.append('\n');
            }
            HeredocStart start = heredocStart(line);
            if (start != null) {
                terminator = start.terminator();
                stripTabs = start.stripTabs();
            }
        }
        return out.toString();
    }

    private record HeredocStart(String terminator, boolean stripTabs) {
    }

    /**
     * 命令里是否有「未被引号包住」的 heredoc 操作符（{@code <<}）。
     *
     * <p>用于避免把引号里的 {@code echo "a << b"} 误当成 heredoc，
     * 同时让部署分支知道「这条命令的只读结论不可信」——
     * {@link #stripHeredocBodies} 会把正文抹掉，而正文会被真的执行。
     */
    public static boolean hasHeredocOperator(String cmd) {
        if (cmd == null || cmd.indexOf("<<") < 0) {
            return false;
        }
        for (String line : cmd.split("\n", -1)) {
            if (heredocOpIndex(line) >= 0) {
                return true;
            }
        }
        return false;
    }

    /** 行内未被引号包住的 {@code <<} 位置，没有则返回 -1。 */
    public static int heredocOpIndex(String line) {
        char quote = 0;
        for (int i = 0; i + 1 < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                continue;
            }
            if (c == '<' && line.charAt(i + 1) == '<') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 从一行里识别 heredoc 起始标记；没有则返回 null。
     *
     * <p>{@code <<<} 是 here-string：单行结构、没有正文行，起始行之后的行在 shell 里
     * 是会被独立执行的命令。误把它当 heredoc 起始，会把后续所有行都当正文剥掉 ——
     * {@code cat <<< x⏎rm -rf /} 的判定只看到 cat（只读、零审批放行），第二行却真实执行。
     * 扫描时跳过属于 {@code <<<} 的 {@code <<}，继续找行内真正的 heredoc。
     */
    static HeredocStart heredocStart(String line) {
        int idx = line.indexOf("<<");
        while (idx >= 0 && idx + 2 < line.length() && line.charAt(idx + 2) == '<') {
            idx = line.indexOf("<<", idx + 3);
        }
        if (idx < 0) {
            return null;
        }
        String rest = line.substring(idx + 2);
        boolean stripTabs = false;
        if (rest.startsWith("-")) {
            stripTabs = true;
            rest = rest.substring(1);
        }
        rest = rest.trim();
        if (rest.isEmpty()) {
            return null;
        }
        char quote = rest.charAt(0);
        if (quote == '\'' || quote == '"') {
            int end = rest.indexOf(quote, 1);
            if (end <= 1) {
                return null;
            }
            return new HeredocStart(rest.substring(1, end), stripTabs);
        }
        int end = 0;
        while (end < rest.length() && !Character.isWhitespace(rest.charAt(end))) {
            end++;
        }
        return end == 0 ? null : new HeredocStart(rest.substring(0, end), stripTabs);
    }

    public static List<String> splitSegments(String cmd) {
        cmd = stripHeredocBodies(cmd);
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;

        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote != 0) {
                // 双引号内的反斜杠转义下一个字符：`"a\"b"` 的第二个引号是字面引号，
                // 不结束引号。单引号内不存在反斜杠转义（`'\''` 是「结束+转义+重开」），
                // 所以只对双引号生效。
                if (c == '\\' && quote == '"' && i + 1 < cmd.length()) {
                    cur.append(c).append(cmd.charAt(++i));
                    continue;
                }
                cur.append(c);
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            // 引号外的反斜杠转义下一个字符，被转义的元字符失去特殊含义：
            // `echo \"; reboot` 里的 \" 是字面引号，不开启引号，因此 `;` 仍是真分隔符。
            // 少了这一步，`;` 会被当成「引号内内容」吞进同一段，`reboot` 对判定完全
            // 不可见，而真实 shell 照常执行它 —— 判定串与执行串必须一致。
            if (c == '\\' && i + 1 < cmd.length()) {
                cur.append(c).append(cmd.charAt(++i));
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                cur.append(c);
                continue;
            }

            // 与重定向相邻的 & 不是分隔符：`2>&1` 的 & 是描述符复制，`&>/dev/null` 的是重定向写法。
            // 不区分会导致 `systemctl status x 2>&1` 被从中间劈开，只读命令每次都要人工授权。
            boolean ampersandIsRedirect = false;
            if (c == '&') {
                boolean nextIsGt = i + 1 < cmd.length() && cmd.charAt(i + 1) == '>';
                boolean prevIsGt = cur.length() > 0 && cur.charAt(cur.length() - 1) == '>';
                ampersandIsRedirect = nextIsGt || prevIsGt;
            }
            // `>|` 是 shell 合法的覆盖重定向（noclobber 的覆盖写法），不是管道。
            // 当成管道处理会把 `echo x >| /etc/passwd` 拆成「echo x >」和「/etc/passwd」两段，
            // 重定向目标从此对判定不可见 —— 凭据文件硬拒、设备文件硬拒、
            // /proc/sysrq-trigger 硬拒会同时失效。判定串与执行串必须一致。
            boolean pipeIsRedirect = false;
            if (c == '|') {
                pipeIsRedirect = cur.length() > 0 && cur.charAt(cur.length() - 1) == '>';
            }
            if (SEPARATORS.indexOf(c) >= 0 && !ampersandIsRedirect && !pipeIsRedirect) {
                if (!cur.toString().isBlank()) {
                    out.add(cur.toString().trim());
                }
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString().trim());
        }
        return out;
    }

    public static List<String> tokenize(String segment) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;

        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (quote != 0) {
                // 双引号内的 \" 是字面引号，既不结束引号也不产生新词。
                if (c == '\\' && quote == '"' && i + 1 < segment.length()) {
                    cur.append(segment.charAt(++i));
                    has = true;
                    continue;
                }
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
                continue;
            }
            // 引号外的 \X 是字面 X：`echo \"` 得到一个双引号字符，不进入引号状态。
            // 与 splitSegments 保持同一套语义，两处的词边界才会对上。
            if (c == '\\' && i + 1 < segment.length()) {
                cur.append(segment.charAt(++i));
                has = true;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                has = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (has || !cur.isEmpty()) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
                continue;
            }
            cur.append(c);
        }
        if (has || !cur.isEmpty()) {
            out.add(cur.toString());
        }
        return out;
    }
}
