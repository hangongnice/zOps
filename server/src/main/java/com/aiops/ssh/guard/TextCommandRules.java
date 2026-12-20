package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.ssh.GuardDeployPolicyBridge;
import java.util.ArrayList;
import java.util.List;
import static com.aiops.ssh.guard.GuardRuleCatalog.AWK_VALUE_OPTS;
import static com.aiops.ssh.guard.GuardRuleCatalog.NEVER_ALLOWED_EXES;

/** TextCommand checks. */
public final class TextCommandRules {
    private TextCommandRules() {}

    /**
     * sed 脚本里的执行型用法。
     *
     * <p>GNU sed 的 {@code e} 命令会把模式空间交给 shell 执行：
     * {@code sed -n '1e reboot'} 等价于执行 reboot。这是一条零审批的任意执行通道 ——
     * 因为 sed 平时是只读白名单命令。
     *
     * <p>脚本来自 {@code -f} 文件时内容无法静态判定，同样按危险档处理。
     *
     * <p>供 {@code DeployPolicy} 复用：部署模式只看 DeployPolicy 的判定，
     * CommandGuard 那边判对了也没用 —— 两份实现必须共用这一份，
     * 否则就会出现「Guard 判对了、DeployPolicy 没这条规则」的漂移。
     *
     * @return 危险档决定；脚本里没有执行型用法时返回 null（调用方按原有语义继续处理）
     */
    public static GuardDecision checkSedExecution(List<String> argv) {
        boolean scriptFromOption = false;
        List<String> scripts = new ArrayList<>();

        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("-f") || a.equals("--file") || a.startsWith("--file=")) {
                return GuardDecision.dangerous(
                    "sed 的 -f 会从文件读取脚本，内容无法静态判定，不允许执行");
            }
            if (a.equals("-e") || a.equals("--expression")) {
                if (i + 1 < argv.size()) {
                    scripts.add(argv.get(++i));
                    scriptFromOption = true;
                }
                continue;
            }
            if (a.startsWith("-e") && a.length() > 2) {
                scripts.add(a.substring(2));
                scriptFromOption = true;
                continue;
            }
            if (a.startsWith("-")) {
                continue;
            }
            // 未用 -e/-f 时，第一个非选项是脚本，其余都是输入文件。
            if (!scriptFromOption && scripts.isEmpty()) {
                scripts.add(a);
            }
        }

        for (String script : scripts) {
            java.util.regex.Matcher m = SED_EXEC_COMMAND.matcher(script.trim());
            if (!m.find()) {
                continue;
            }
            // e 命令后面就是被 shell 执行的那条命令。它关机重启时，
            // 不能因为被裹在 sed 脚本里就降成「需要确认」—— 那条命令本身任何模式都不允许。
            String inner = sedExecArgument(script);
            if (inner != null) {
                String exe = inner.split("\\s+")[0];
                if (NEVER_ALLOWED_EXES.contains(exe)) {
                    return GuardDecision.hardBlock(
                        "sed 的 e 命令要执行的 '" + exe + "' 在任何模式下都不允许执行");
                }
            }
            return GuardDecision.dangerous(
                "sed 脚本 '" + script + "' 里的 e 命令会把内容当 shell 命令执行，不允许执行");
        }
        return null;
    }

    /** 取 sed 脚本里 e 命令要执行的那条命令；取不到返回 null。 */
    static String sedExecArgument(String script) {
        java.util.regex.Matcher m = SED_EXEC_COMMAND.matcher(script.trim());
        if (!m.find()) {
            return null;
        }
        String rest = script.trim().substring(m.end()).trim();
        int cut = rest.indexOf(';');
        if (cut >= 0) {
            rest = rest.substring(0, cut).trim();
        }
        return rest.isEmpty() ? null : rest;
    }

    /**
     * sed 脚本里有没有 e（execute）命令。
     *
     * <p>e 的形态是 {@code [addr]e [command]}：地址之后紧跟 e，e 后面是空白或命令结束。
     * 判定要求 e 前面是「地址结束」的位置（行首 / 数字 / {@code $} / {@code ,} / {@code ;} /
     * 或 {@code /正则/} 之后），e 后面不是标识符字符 ——
     * 这样 {@code /etc/passwd/p} 不会被误判成 e 命令，而 {@code 1e reboot} 会被抓住。
     */
    static final java.util.regex.Pattern SED_EXEC_COMMAND =
        java.util.regex.Pattern.compile("(?:^|[0-9$,;]\\s*|/[^/]*/\\s*)e(?![A-Za-z0-9_])");

    static GuardDecision checkSed(List<String> argv) {
        boolean hasN = false;
        boolean scriptFromOption = false;
        List<String> scripts = new ArrayList<>();

        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.equals("-i") || a.startsWith("-i.") || a.equals("--in-place")
                || a.startsWith("--in-place=")) {
                for (int j = 1; j < argv.size(); j++) {
                    String candidate = argv.get(j);
                    if (!candidate.startsWith("-") && GuardDeployPolicyBridge.isCredentialFile(candidate)) {
                        return GuardDecision.hardBlock(
                            "sed -i 试图就地修改凭据或认证文件 '" + candidate + "'，不允许执行");
                    }
                }
                return GuardDecision.dangerous("sed 的 -i 会直接改写文件，不允许");
            }
            if (a.startsWith("-f") || a.equals("--file") || a.startsWith("--file=")) {
                return GuardDecision.dangerous(
                    "sed 的 -f 会从文件读取脚本，内容无法静态判定");
            }
            if (a.equals("-n") || a.equals("--quiet") || a.equals("--silent")
                || a.equals("-ne") || a.equals("-en")) {
                hasN = true;
                continue;
            }
            if (a.equals("-e") || a.equals("--expression")) {
                if (i + 1 >= argv.size()) {
                    return GuardDecision.dangerous("sed 的 -e 缺少脚本参数");
                }
                scripts.add(argv.get(++i));
                scriptFromOption = true;
                continue;
            }
            if (a.startsWith("-e") && a.length() > 2) {
                scripts.add(a.substring(2));
                scriptFromOption = true;
                continue;
            }
            if (a.startsWith("-")) {
                continue;
            }
            // 未用 -e/-f 时，第一个非选项是脚本，其余都是输入文件。
            if (!scriptFromOption && scripts.isEmpty()) {
                scripts.add(a);
            }
        }

        if (!hasN) {
            return GuardDecision.dangerous(
                "sed 只允许配合 -n 使用（不加 -n 时 p 命令会把内容重复打印，且难以判断意图）");
        }
        if (scripts.isEmpty()) {
            return GuardDecision.dangerous("sed 缺少脚本参数");
        }

        // 每个脚本都必须检查；否则 `sed -n -e '40p' -e 'e id'` 中的第二个
        // 脚本可以执行任意命令。
        for (String script : scripts) {
            if (!isPrintOnlyScript(script)) {
                return GuardDecision.dangerous(
                    "sed 脚本 '" + script + "' 不是纯打印用法。"
                        + "只允许形如 '40,55p' 或 '/关键字/p' 的行号/模式打印");
            }
        }
        return GuardDecision.allow();
    }

    // sed 脚本用【白名单】匹配（只认 40p / 40,55p / $p / /关键字/p 几种）而不是排除危险字符：
    // 黑名单漏一个（sed 还有 W、R、GNU 的 e）防护就失效了。
    static boolean isPrintOnlyScript(String script) {
        if (script == null || script.isBlank()) {
            return false;
        }
        String t = script.trim();

        if (t.matches("^[0-9]+(,[0-9]+)?p$")) {
            return true;
        }

        if (t.equals("$p")) {
            return true;
        }

        if (t.length() > 3 && t.startsWith("/") && t.endsWith("/p")) {
            String pattern = t.substring(1, t.length() - 2);
            return !pattern.isEmpty()
                && pattern.indexOf('/') < 0
                && pattern.indexOf(';') < 0
                && pattern.indexOf('\\') < 0;
        }

        if (t.matches("^[0-9]+,\\$p$")) {
            return true;
        }
        return false;
    }

    static GuardDecision checkAwk(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("-f") || a.equals("--file") || a.startsWith("--file=")) {
                return GuardDecision.dangerous(
                    "awk 的 -f 会从文件读取脚本，内容无法静态判定");
            }
            if (a.equals("--source") || a.startsWith("--source=")) {
                return GuardDecision.dangerous(
                    "awk 的 --source 会当程序文本执行，内容无法静态判定");
            }
            // gawk 的 -i inplace 是原地改写文件（写盘），-l 加载扩展，-E 从文件读程序。
            // 漏掉它们时 firstAwkScript 会把 `inplace` 当成脚本返回，
            // 真正的 {system("reboot")} 从未被检查 —— 排查模式零审批 RCE。
            if (a.startsWith("-i") || a.startsWith("--include")) {
                return GuardDecision.dangerous(
                    "awk 的 -i/--include 会加载外部源文件，-i inplace 还会原地改写，不允许");
            }
            if (a.startsWith("-l") || a.startsWith("--load")) {
                return GuardDecision.dangerous(
                    "awk 的 -l/--load 会加载外部扩展，内容无法静态判定");
            }
            if (a.startsWith("-E") || a.startsWith("--exec")) {
                return GuardDecision.dangerous(
                    "awk 的 -E/--exec 会从文件读取程序，内容无法静态判定");
            }
        }

        String script = firstAwkScript(argv);
        if (script != null && awkLooksLikeExecOrWrite(script)) {
            return GuardDecision.dangerous(
                "awk 脚本里出现执行外部命令或写文件的用法，不允许");
        }
        return GuardDecision.allow();
    }

    static String firstAwkScript(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (AWK_VALUE_OPTS.contains(a)) {
                i++;
                continue;
            }
            if (a.startsWith("-")) {
                continue;
            }
            return a;
        }
        return null;
    }

    /** 子串黑名单必须覆盖加空格的写法：system ("id") 与 system("id") 等价。 */
    static boolean awkLooksLikeExecOrWrite(String script) {
        return script.contains("system")
            || script.contains("getline")
            || script.contains("|")
            || script.contains(">")
            || script.contains("@include")
            || script.contains("/dev/");
    }
}
