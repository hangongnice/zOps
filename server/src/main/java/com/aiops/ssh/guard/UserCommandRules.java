package com.aiops.ssh.guard;

import com.aiops.config.SystemConfigService;
import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static com.aiops.ssh.CommandGuard.KEY_ALLOW;
import static com.aiops.ssh.CommandGuard.KEY_ASK;
import static com.aiops.ssh.CommandGuard.KEY_DENY;
import static com.aiops.ssh.guard.ShellTokenizer.splitSegments;

/** Custom-rule matching using one configuration snapshot per decision. */
public final class UserCommandRules {
    UserCommandRules(SystemConfigService configService) {
        this.configService = configService;
    }

    private final SystemConfigService configService;

    // ---------------- 用户规则表 ----------------
    GuardDecision matchRules(String command) {
        if (configService == null) {
            return null;
        }
        // 不要在这里先 normalize：那会把命令里的 sudo 前缀提前剥掉，
        // 导致以 sudo 开头的规则（`sudo *`）永远匹配不到。matches() 内部
        // 会同时用原文与剥前缀后的形式比对。
        String cmd = command == null ? "" : command.strip();
        Map<String, String> rules = configService.all();

        // deny / ask 必须按 shell 分段逐段匹配：若只匹配整条命令，
        // `df -h && chmod 777 /etc/shadow` 中真正危险的 chmod 段不会命中规则。
        // 只要有一段命中，整条命令就按该规则处理。
        String hit = firstSegmentMatch(parse(rules.get(KEY_DENY)), cmd);
        if (hit != null) {
            return GuardDecision.hardBlock("命令命中「永不执行」规则：" + hit);
        }

        hit = firstSegmentMatch(parse(rules.get(KEY_ASK)), cmd);
        if (hit != null) {
            return GuardDecision.dangerousByUserRule("命令命中「必须授权」规则：" + hit);
        }

        hit = firstMatch(parse(rules.get(KEY_ALLOW)), cmd);
        // 放行规则必须覆盖链式命令的每一段：写一条 `df` 不能顺带放行
        // `df -h && iptables -F` 里的 iptables。单条命令不受影响，预批准语义保留。
        if (hit != null && coversEverySegment(hit, cmd)) {
            return GuardDecision.normalWriteByUserRule("命令命中「放行」规则：" + hit
                + "（需审批模式下仍会确认；全自动模式下由 AI 自主执行）");
        }

        return null;
    }

    List<String> list(String key) {
        return parse(configService.get(key));
    }

    public static List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) {
                continue;
            }
            out.add(s);
        }
        return out;
    }

    /** 放行规则要覆盖整条命令：链式命令的每一段都必须命中同一条规则。 */
    static boolean coversEverySegment(String rule, String cmd) {
        List<String> segments = splitSegments(cmd);
        if (segments.size() <= 1) {
            return true;
        }
        for (String segment : segments) {
            if (!matches(rule, segment)) {
                return false;
            }
        }
        return true;
    }

    public static String firstMatch(List<String> rules, String cmd) {
        for (String r : rules) {
            if (matches(r, cmd)) {
                return r;
            }
        }
        return null;
    }

    /** 逐段匹配：链式命令里任意一段命中就够了（deny / ask 用）。 */
    public static String firstSegmentMatch(List<String> rules, String cmd) {
        List<String> segments = splitSegments(cmd);
        for (String r : rules) {
            for (String segment : segments) {
                if (matches(r, segment)) {
                    return r;
                }
            }
        }
        return null;
    }

    public static boolean matches(String rule, String cmd) {
        // 规则本身不剥前缀：`sudo *` 是用户写的「所有 sudo 命令」，
        // 若把规则也剥成 "*"，它就会误伤全部命令。
        String p = normalizeRule(rule);
        if (p.isEmpty()) {
            return false;
        }
        // 命令同时按原文和剥前缀后的形式匹配：
        //   · 规则 `rm`       命中 `sudo rm ...`（剥前缀后的形式）
        //   · 规则 `sudo *`   命中 `sudo rm ...`（原文形式）
        String raw = whitespace(cmd);
        return matchOne(p, raw) || matchOne(p, normalize(cmd));
    }

    static boolean matchOne(String pattern, String c) {
        String p = pattern;
        if (p.equals("*")) {
            return true;
        }
        if (p.endsWith("*")) {
            p = p.substring(0, p.length() - 1).strip();
            if (p.isEmpty()) {
                return true;
            }
        }
        return c.equals(p) || c.startsWith(p + " ");
    }

    public static String normalize(String s) {
        return stripPrefixes(whitespace(s));
    }

    public static String normalizeRule(String s) {
        return whitespace(s);
    }

    static String whitespace(String s) {
        return s == null ? "" : s.strip().replaceAll("\\s+", " ");
    }

    /**
     * 剥掉不影响命令本质的 shell 前缀，让规则看得到真实命令：
     * {@code sudo rm -rf /} 要能被 {@code rm} 规则命中，
     * {@code \rm} / {@code ! reboot} 同理。
     */
    static String stripPrefixes(String t) {
        String s = t;
        boolean changed = true;
        while (changed) {
            changed = false;
            if (s.startsWith("!")) {
                s = s.substring(1).strip();
                changed = true;
            }
            while (s.startsWith("\\")) {
                s = s.substring(1);
                changed = true;
            }
            for (String w : new String[]{"sudo", "doas", "pkexec", "runuser"}) {
                if (s.startsWith(w + " ")) {
                    s = s.substring(w.length() + 1).strip();
                    changed = true;
                    break;
                }
            }
        }
        return s;
    }
}
