package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.ssh.GuardDeployPolicyBridge;
import com.aiops.ssh.guard.ReadOnlyCommandRules.Rule;
import com.aiops.ssh.guard.ShellRedirection.Redirection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import static com.aiops.ssh.guard.GuardRuleCatalog.CRITICAL_PATH_PREFIXES;
import static com.aiops.ssh.guard.GuardRuleCatalog.DANGEROUS_ENV;
import static com.aiops.ssh.guard.GuardRuleCatalog.DANGEROUS_EXES;
import static com.aiops.ssh.guard.GuardRuleCatalog.FIND_DESTRUCTIVE_ARGS;
import static com.aiops.ssh.guard.GuardRuleCatalog.WRAPPER_EXES;
import static com.aiops.ssh.guard.NetworkCommandRules.checkDate;
import static com.aiops.ssh.guard.NetworkCommandRules.checkEthtool;
import static com.aiops.ssh.guard.NetworkCommandRules.checkFirewall;
import static com.aiops.ssh.guard.NetworkCommandRules.checkHostname;
import static com.aiops.ssh.guard.NetworkCommandRules.checkHostnamectl;
import static com.aiops.ssh.guard.NetworkCommandRules.checkIfconfig;
import static com.aiops.ssh.guard.NetworkCommandRules.checkIp;
import static com.aiops.ssh.guard.NetworkCommandRules.checkOvsVsctl;
import static com.aiops.ssh.guard.NetworkCommandRules.checkSs;
import static com.aiops.ssh.guard.NetworkCommandRules.checkTimedatectl;
import static com.aiops.ssh.guard.NetworkCommandRules.checkVirsh;
import static com.aiops.ssh.guard.OutputArgumentRules.checkUniq;
import static com.aiops.ssh.guard.OutputArgumentRules.checkXxd;
import static com.aiops.ssh.guard.ProcessCommandRules.checkKill;
import static com.aiops.ssh.guard.ReadOnlyCommandRules.ALLOWED;
import static com.aiops.ssh.guard.ReadOnlyCommandRules.checkAllowedRule;
import static com.aiops.ssh.guard.ShellRedirection.detectRedirection;
import static com.aiops.ssh.guard.ShellTokenizer.isEnvAssignment;
import static com.aiops.ssh.guard.ShellTokenizer.splitSegments;
import static com.aiops.ssh.guard.ShellTokenizer.tokenize;

/** Built-in command inspection in the original security-sensitive order. */
public final class CommandInspectionRules {
    private CommandInspectionRules() {}

    /**
     * 判定一个「前置环境变量赋值」。安全返回 null。
     *
     * <p>值里出现 shell 元字符说明它可能被 {@code sh -c} 二次解析
     * （{@code LESSOPEN='|sh -c ...'}），一律按危险档；变量名本身是高危变量时同理。
     */
    public static GuardDecision judgeEnvAssignment(String token) {
        int eq = token.indexOf('=');
        if (eq <= 0) {
            return null;
        }
        String name = token.substring(0, eq).toUpperCase(Locale.ROOT);
        String value = token.substring(eq + 1);
        if (DANGEROUS_ENV.contains(name)) {
            return GuardDecision.dangerous(
                "命令前置了高危环境变量 " + name + "，它可以让后面的命令执行外部程序");
        }
        if (value.indexOf('|') >= 0 || value.indexOf('`') >= 0
            || value.indexOf('$') >= 0 || value.indexOf(';') >= 0
            || value.indexOf('&') >= 0 || value.indexOf('(') >= 0
            || value.indexOf(')') >= 0) {
            return GuardDecision.dangerous(
                "环境变量赋值里含 shell 元字符，展开后可能执行外部程序");
        }
        return null;
    }

    /** 取更严的一档判定（null 视为「没有判定」）。 */
    static GuardDecision stricterOf(GuardDecision a, GuardDecision b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a.hardBlocked()) {
            return a;
        }
        if (b.hardBlocked()) {
            return b;
        }
        return b.getLevel().compareTo(a.getLevel()) >= 0 ? b : a;
    }

    /**
     * 关键路径保护：把文件落到系统关键路径的写操作判危险档。
     *
     * <p>为什么需要：{@code mv /etc/passwd /tmp/} 这类命令在判定表里是「未知命令 =
     * 普通写」，全自动模式下会被直接执行，而它实际上让系统登不进去；{@code cp} 覆盖
     * {@code /etc/ssh/sshd_config} 同理。它们不是不可逆的删除，所以不硬拒，但必须
     * 让人确认 —— 归到危险档，与 rm/mkfs 同一档。
     *
     * <p>只看「目标」不看「源」：{@code cp /etc/nginx/nginx.conf /data/backup/} 是
     * 备份，不该弹窗；只有 {@code mv} 例外 —— 它会把源文件从原位置移走。
     */
    static GuardDecision checkCriticalPathTargets(String exe, List<String> argv) {
        String e = exe.toLowerCase(Locale.ROOT);
        boolean isMv = "mv".equals(e);
        boolean destOnly = "cp".equals(e) || "ln".equals(e) || "install".equals(e)
            || "rsync".equals(e);
        boolean allTargets = "tee".equals(e);
        if (!isMv && !destOnly && !allTargets) {
            return null;
        }

        List<String> positional = new ArrayList<>();
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("-")) {
                continue;
            }
            positional.add(a);
        }
        if (positional.isEmpty()) {
            return null;
        }

        List<String> targets = new ArrayList<>();
        // cp / ln / install 支持 -t / --target-directory 写法：目标目录写在选项里，
        // 位置参数反而**全是源文件**。此时若仍取最后一个位置参数当目标，目标会被
        // 漏判 —— `cp -t /etc/systemd/system/ evil.service` 就能把 unit 文件写进
        // 系统目录而判为普通写，全自动模式下直接执行。
        String targetDir = targetDirectoryOption(e, argv);
        if (targetDir != null) {
            targets.add(targetDir);
        } else if (isMv || allTargets) {
            targets.addAll(positional);
        } else {
            targets.add(positional.get(positional.size() - 1));
        }

        for (String raw : targets) {
            String t = GuardDeployPolicyBridge.policyPath(raw);
            if (GuardDeployPolicyBridge.isCredentialFile(t)) {
                return GuardDecision.hardBlock(
                    "'" + exe + "' 的目标 '" + t + "' 是凭据 / 认证 / 提权文件，不允许执行");
            }
            for (String prefix : CRITICAL_PATH_PREFIXES) {
                String bare = prefix.substring(0, prefix.length() - 1);
                if (t.startsWith(prefix) || t.equals(bare)) {
                    return GuardDecision.dangerous(
                        "'" + exe + "' 的目标 '" + t + "' 落在系统关键路径 "
                            + bare + "，改动后可能导致服务或系统起不来");
                }
            }
        }
        return null;
    }

    /**
     * 取出 cp / ln / install 的 {@code -t} / {@code --target-directory} 目录，没有则返回 null。
     *
     * <p>rsync 的 {@code -t} 是「保留时间戳」，含义完全不同，所以只认它的长选项。
     * 支持 {@code -t DIR}、{@code -tDIR}、{@code --target-directory DIR}、
     * {@code --target-directory=DIR} 四种写法。
     */
    static String targetDirectoryOption(String exeLower, List<String> argv) {
        boolean shortFormUsable = !"rsync".equals(exeLower);
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.equals("--target-directory")) {
                return i + 1 < argv.size() ? argv.get(i + 1) : null;
            }
            if (a.startsWith("--target-directory=")) {
                return a.substring("--target-directory=".length());
            }
            if (shortFormUsable && a.equals("-t")) {
                return i + 1 < argv.size() ? argv.get(i + 1) : null;
            }
            if (shortFormUsable && a.startsWith("-t") && a.length() > 2) {
                return a.substring(2);
            }
        }
        return null;
    }

    // 内置判定：不依赖任何用户配置。拆出来是因为要先把"内置怎么看"算出来，
    // check() 才知道规则表是在放宽还是在加严。
    static GuardDecision checkBuiltin(String cmd) {
        GuardDecision result = GuardDecision.allow();
        Redirection redir = detectRedirection(cmd);
        if (redir == Redirection.OVERWRITE) {
            result = GuardDecision.dangerous(
                "命令中包含覆盖式重定向（>），会直接覆盖目标文件的原有内容");
        }
        if (redir == Redirection.APPEND) {
            result = GuardDecision.normalWrite("命令中包含追加式重定向（>>），只读命令不应写文件");
        }

        List<String> segments = splitSegments(cmd);
        if (segments.isEmpty()) {
            return GuardDecision.hardBlock("命令解析后为空");
        }

        for (String seg : segments) {
            GuardDecision d = checkSegment(seg);
            if (d.hardBlocked()) {
                return d;
            }
            // 后面的分段可能更危险；普通写或危险档都不能遮住后面的硬拒绝。
            result = stricterOf(result, d);
        }

        // 受保护组件的判定刻意不放段内、只放 check()：它只对"会改系统"的命令生效。
        // 放段内的话 docker ps、kubectl get nodes 这类查询也会被拦，AI 排查跑着 K8s 的机器就没法看了。
        return result;
    }

    static GuardDecision checkSegment(String segment) {
        List<String> argv = tokenize(segment);
        GuardDecision redirCred = GuardDeployPolicyBridge.checkCredentialRedirect(argv);
        if (redirCred != null) {
            return redirCred;
        }
        return checkArgv(argv);
    }

    /**
     * 单条命令段的判定入口。
     *
     * <p>顺序是护栏正确性的核心，不能随意调整：
     * 先剥离环境变量 / 取反 / 路径前缀 → 包装命令 → 特殊命令分派 → 关键路径 →
     * 只读白名单（子命令、外部执行器、写盘参数、受限子命令、curl）。
     * 每一步都拆成具名方法，主流程只保留“按顺序问一遍”。
     */
    static GuardDecision checkArgv(List<String> argv) {
        if (argv.isEmpty()) {
            return GuardDecision.allow();
        }

        // 第 1 步：剥离前导环境变量赋值。
        // `X=1 rm -rf /` 的 argv[0] 是 X=1，不剥离就会把 rm 降级成「未知命令 → 普通写」。
        // 但赋值本身也要判：`LESSOPEN='|sh -c ...' less file` 的赋值里藏着可执行内容。
        GuardDecision envDecision = null;
        int prefix = 0;
        while (prefix < argv.size() && isEnvAssignment(argv.get(prefix))) {
            envDecision = stricterOf(envDecision, judgeEnvAssignment(argv.get(prefix)));
            prefix++;
        }
        if (prefix >= argv.size()) {
            return envDecision == null ? GuardDecision.allow() : envDecision;
        }
        if (prefix > 0) {
            GuardDecision inner = checkArgv(new ArrayList<>(argv.subList(prefix, argv.size())));
            return stricterOf(envDecision, inner);
        }

        // 第 2 步：剥离 `!` 取反前缀（`! reboot` 的 exe 是 "!"）。
        int bang = 0;
        while (bang < argv.size() && "!".equals(argv.get(bang))) {
            bang++;
        }
        if (bang > 0) {
            if (bang >= argv.size()) {
                return GuardDecision.allow();
            }
            return checkArgv(new ArrayList<>(argv.subList(bang, argv.size())));
        }

        // 第 3 步：把 exe 归一化（去掉反斜杠、多余的 !、目录前缀）。
        String exe = normalizedExe(argv.get(0));

        // 第 4 步：包装命令必须看它包着的真实命令。
        if (WRAPPER_EXES.contains(exe)) {
            return checkWrapper(exe, argv);
        }

        // 第 5 步：按命令分派（kill / 危险名单 / find / ip 等读写同体命令）。
        GuardDecision special = checkSpecialCommand(exe, argv);
        if (special != null) {
            return special;
        }

        // 第 6 步：关键路径保护（cp/mv/tee 落到 /etc、/boot 等）。
        GuardDecision critical = checkCriticalPathTargets(exe, argv);
        if (critical != null) {
            return critical;
        }

        // 第 7 步：只读白名单。不在名单内的命令一律按「修改类」处理。
        Rule rule = ALLOWED.get(exe);
        if (rule == null) {
            return GuardDecision.normalWrite("命令 '" + exe + "' 属于修改类操作");
        }

        // 第 8 步：白名单命令的细化判定（子命令、外部执行器、写盘参数、curl）。
        return checkAllowedRule(exe, argv, rule);
    }

    /** 去掉反斜杠、多余的 `!` 与目录前缀，得到真实命令名。 */
    static String normalizedExe(String raw) {
        String exe = raw;
        while (exe.startsWith("\\")) {
            exe = exe.substring(1);
        }
        while (exe.startsWith("!") && exe.length() > 1) {
            exe = exe.substring(1);
        }
        int slash = exe.lastIndexOf('/');
        if (slash >= 0) {
            exe = exe.substring(slash + 1);
        }
        return exe;
    }

    /** 包装命令（command/nice/timeout 等）：递归检查它包着的真实命令。 */
    static GuardDecision checkWrapper(String exe, List<String> argv) {
        // `command -v X` / `command -V X` 只查询 X 是否在 PATH 里，不会执行它。
        // 排查时常用它探测环境；若剥掉外壳按 X 判定，X 没有子命令就会被误判成写操作。
        if ("command".equals(exe) && argv.size() > 1
            && ("-v".equals(argv.get(1)) || "-V".equals(argv.get(1)))) {
            return GuardDecision.allow();
        }
        int cmdIdx = wrappedCommandIndex(argv, exe);
        if (cmdIdx < 0) {
            return GuardDecision.normalWrite(
                "无法确认包装命令 '" + exe + "' 实际执行了什么");
        }
        return checkArgv(new ArrayList<>(argv.subList(cmdIdx, argv.size())));
    }

    /**
     * 按命令名分派到专用判定；未命中返回 null，交给后面的白名单流程。
     *
     * <p>这些都是「读和写共用一个可执行文件」的命令，不能整体当只读或整体当写。
     */
    static GuardDecision checkSpecialCommand(String exe, List<String> argv) {
        String all = String.join(" ", argv).toLowerCase(Locale.ROOT);
        String allNorm = all.replaceAll("\\s+", " ");
        GuardDecision authBlock = GuardDeployPolicyBridge.judgeAccountAndAuth(exe, argv, all, allNorm);
        if (authBlock != null) {
            return authBlock;
        }
        // kill 按信号分档：kill -CONT 是恢复操作，不能按命令名一刀切。
        if ("kill".equals(exe) || "pkill".equals(exe) || "killall".equals(exe)) {
            return checkKill(exe, argv);
        }
        // 危险判定放在白名单之前：白名单回答「能否自动执行」，危险名单回答「能否挽回」。
        if (DANGEROUS_EXES.contains(exe)) {
            if ("sudo".equals(exe) || "doas".equals(exe) || "pkexec".equals(exe)
                || "su".equals(exe) || "runuser".equals(exe)) {
                for (int i = 1; i < argv.size(); i++) {
                    String a = argv.get(i);
                    if (a.startsWith("-") || isEnvAssignment(a)) {
                        continue;
                    }
                    GuardDecision inner = checkArgv(new ArrayList<>(argv.subList(i, argv.size())));
                    if (inner.hardBlocked()) {
                        return inner;
                    }
                    break;
                }
            }
            return GuardDecision.dangerous(
                "「" + exe + "」属于不可逆或影响面难预估的操作，"
                    + "任何模式下都需要你确认后才会执行");
        }
        // find 本身只读，但 -delete/-exec 能删能跑，按参数判。
        if ("find".equals(exe)) {
            return checkFind(argv);
        }
        if ("ip".equals(exe)) {
            return checkIp(argv);
        }
        if ("ifconfig".equals(exe)) {
            return checkIfconfig(argv);
        }
        if ("iptables".equals(exe) || "ip6tables".equals(exe) || "nft".equals(exe)
            || "ufw".equals(exe) || "firewall-cmd".equals(exe)) {
            return checkFirewall(exe, argv);
        }
        if ("ethtool".equals(exe)) {
            return checkEthtool(argv);
        }
        if ("date".equals(exe)) {
            return checkDate(argv);
        }
        if ("hostnamectl".equals(exe)) {
            return checkHostnamectl(argv);
        }
        if ("hostname".equals(exe)) {
            return checkHostname(argv);
        }
        if ("virsh".equals(exe)) {
            return checkVirsh(argv);
        }
        if ("ovs-vsctl".equals(exe)) {
            return checkOvsVsctl(argv);
        }
        if ("timedatectl".equals(exe)) {
            return checkTimedatectl(argv);
        }
        // uniq 的第二个文件名是输出文件、xxd -r 会覆盖文件、ss -K 会掐断连接。
        if ("uniq".equals(exe)) {
            return checkUniq(argv);
        }
        if ("xxd".equals(exe)) {
            return checkXxd(argv);
        }
        if ("ss".equals(exe)) {
            return checkSs(argv);
        }
        return null;
    }

    /** 找出包装命令实际执行的子命令下标；找不到返回 -1（按未知写操作处理）。 */
    static int wrappedCommandIndex(List<String> argv, String exe) {
        if ("timeout".equals(exe)) {
            int i = 1;
            while (i < argv.size() && argv.get(i).startsWith("-")) {
                String a = argv.get(i);
                i += ("-s".equals(a) || "-k".equals(a)) ? 2 : 1;
            }
            // 选项之后第一个非选项是时长
            i++;
            return i < argv.size() ? i : -1;
        }

        int i = 1;
        while (i < argv.size()) {
            String a = argv.get(i);
            if (a.startsWith("-")) {
                boolean takesValue = ("nice".equals(exe) && "-n".equals(a))
                    || ("ionice".equals(exe)
                        && ("-c".equals(a) || "-n".equals(a) || "-p".equals(a)))
                    || ("stdbuf".equals(exe)
                        && ("-i".equals(a) || "-o".equals(a) || "-e".equals(a)));
                i += takesValue ? 2 : 1;
                continue;
            }
            return i;
        }
        return -1;
    }

    static GuardDecision checkFind(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (FIND_DESTRUCTIVE_ARGS.contains(a)) {
                return GuardDecision.dangerous(
                    "find 的参数 '" + a + "' 会删除文件或执行外部命令，属于不可逆操作");
            }
        }
        // 不带 -delete/-exec/-fprint* 的 find 就是查文件，属于只读排查的日常。
        // 原先一律判普通写，导致排查模式下「找大文件/找旧日志」被整条硬拒。
        return GuardDecision.allow();
    }
}
