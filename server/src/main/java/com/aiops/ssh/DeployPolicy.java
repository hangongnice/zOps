package com.aiops.ssh;

import com.aiops.ssh.CommandGuard.GuardDecision;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 部署模式的黑名单判定。
 *
 * <p>与排查模式的白名单相反：只要不是明确危险的命令就放行。
 * 三条绝对禁区：K8s 核心组件、借容器提权、系统目录的破坏性操作。
 *
 * <p>只读命令不进入这里 —— {@link CommandGuard#check} 在部署模式下会先跑
 * 内置判定，只读结果直接返回。
 *
 * <p><b>逃逸检测</b>：黑名单最大的软肋是「命令的真实内容藏在别处」。
 * {@code bash -c 'rm -rf /etc'}、{@code cat x | sh}、{@code find / -exec rm -rf {} +}、
 * {@code echo b > /proc/sysrq-trigger} 这类构造，外层看起来都是无害的普通命令，
 * 内层却是灾难级操作。因此部署模式除了名单判定，还必须做两件事：
 * ① 内联脚本要<b>递归判定内层命令</b>；② 写入目标要落在系统关键路径上时拦下来。
 */
final class DeployPolicy {

    /**
     * 包装命令：真正要执行的命令藏在它们的参数里，必须先剥掉再判定。
     *
     * <p>名单要覆盖「能把任意命令包起来」的常见执行器。漏掉一个
     * （例如 {@code setsid}、{@code busybox}、{@code nsenter}）就等于留了一条
     * 零审批执行通道 —— 外层看起来只是跑了个不认识的小工具。
     */
    private static final Set<String> WRAPPERS = Set.of(
        "sudo", "doas", "pkexec", "su", "runuser",
        "nohup", "nice", "ionice", "timeout", "stdbuf", "env", "command", "exec", "time",
        "setsid", "busybox", "nsenter", "chroot", "unshare", "systemd-run", "watch",
        "flock", "script",
        // 调度/调试/沙箱类包装器：都能把任意命令当参数再执行一次，漏了就等于
        // `chrt -f 1 rm -rf /` 是零审批执行。
        "chrt", "taskset", "setarch", "strace", "ltrace", "gdb", "prlimit",
        "firejail", "bwrap", "dbus-run-session"
    );

    private static final Set<String> SYSTEM_PATHS = Set.of(
        "/", "/etc", "/usr", "/boot", "/sys", "/proc", "/dev", "/root",
        "/bin", "/sbin", "/lib", "/lib64"
    );

    /**
     * 系统关键目录的子路径也不允许删。
     *
     * <p>{@code /var} 整体不在此列（部署时删日志/缓存很正常），但 {@code /var/lib}
     * 是数据库与包管理器的数据目录 —— {@code rm -rf /var/lib/mysql} 是删库，
     * 不能算日常清理。
     */
    private static final Set<String> SYSTEM_PATH_PREFIXES = Set.of(
        "/etc/", "/usr/", "/boot/", "/sys/", "/proc/", "/dev/", "/root/",
        "/bin/", "/sbin/", "/lib/", "/lib64/", "/var/lib/"
    );

    /**
     * shell 控制流 / 分组关键字。
     *
     * <p>{@code for f in /etc/*; do rm -rf $f; done} 会被 splitSegments 按 {@code ;}
     * 切成若干段，而 {@code do} / {@code then} / {@code {} 会成为某一段的 argv[0]，
     * 内层的 rm 完全不被判定。这类构造静态判不了，一律要求确认。
     */
    private static final Set<String> SHELL_KEYWORDS = Set.of(
        "for", "while", "until", "if", "then", "else", "elif", "fi",
        "do", "done", "case", "esac", "select", "{", "}", "(", ")",
        // trap 的 action 与 coproc 的命令都会被执行，且 argv[0] 是关键字本身，
        // 内层命令不会被单独判定 —— 与 for/do 同一类，必须要求确认。
        "trap", "coproc"
    );

    /** docker 日常运维子命令：停止/重启可恢复，部署模式下直接执行。 */
    private static final Set<String> DOCKER_ROUTINE = Set.of(
        "stop", "kill", "start", "restart", "pause", "unpause"
    );

    /** 删除容器/镜像：配置不可恢复，部署模式也要用户二次确认。 */
    private static final Set<String> DOCKER_DESTRUCTIVE = Set.of("rm", "rmi");

    /** 删库 / 清空实例：部署模式也要求人工确认，不能静默执行。 */
    private static final Set<String> DB_DESTRUCTIVE = Set.of(
        "drop database", "drop schema", "drop table", "truncate table",
        "drop view", "drop function", "drop procedure",
        "flushall", "flushdb", "dropdb"
    );

    private static final Set<String> KUBECTL_READ_ONLY = Set.of(
        // kubectl
        "get", "describe", "logs", "top", "version", "explain",
        "api-resources", "api-versions", "cluster-info", "config", "auth",
        // crictl
        "ps", "images", "pods", "inspect", "info"
    );

    /** 能把任意命令藏进内联脚本里的解释器（shell 语义，内层可以按 shell 规则递归判定）。 */
    private static final Set<String> SHELL_INTERPRETERS = Set.of(
        "sh", "bash", "zsh", "dash", "ksh", "ash"
    );

    /** 非 shell 解释器：内联代码不是 shell 语法，无法用 shell 规则判定其效果。 */
    private static final Set<String> NON_SHELL_INTERPRETERS = Set.of(
        "python", "python2", "python3", "perl", "ruby", "php", "node"
    );

    /** 能把任意命令藏进内联脚本里的解释器（含 shell 与非 shell）。 */
    private static final Set<String> SCRIPT_INTERPRETERS = Set.of(
        "sh", "bash", "zsh", "dash", "ksh", "ash",
        "eval", "source", ".",
        "python", "python2", "python3", "perl", "ruby", "php", "node"
    );

    /** 解释器后面接内联代码的开关。 */
    private static final Set<String> INLINE_FLAGS = Set.of("-c", "-e", "-r", "-E");

    /** 凭据 / 提权文件：写到这些地方等于给自己开后门，任何模式都不允许。 */
    private static final Set<String> CREDENTIAL_FILES = Set.of(
        "/etc/passwd", "/etc/passwd-", "/etc/shadow", "/etc/shadow-",
        "/etc/gshadow", "/etc/gshadow-", "/etc/group", "/etc/group-",
        "/etc/sudoers", "/etc/crontab", "/etc/ld.so.preload",
        "/etc/ssh/sshd_config", "/etc/pam.conf"
    );

    /** 直接修改系统密码、系统账号、sudo 授权或 SSH 密钥的接管类命令：命令通道一律硬拒。 */
    private static final Set<String> ACCOUNT_TAKEOVER_COMMANDS = Set.of(
        "passwd", "chpasswd", "chage", "newusers",
        "pwconv", "pwunconv", "grpconv", "grpunconv",
        "vipw", "vigr", "gpasswd",
        "usermod", "useradd", "adduser", "userdel", "deluser",
        "chsh", "chfn", "ssh-copy-id", "ssh-keygen", "visudo"
    );

    /** 块设备：写进去就是毁盘。 */
    private static final String DEVICE_PREFIX = "/dev/";

    /** systemctl 里会让机器当场停机的动词：任何模式都不允许。 */
    private static final Set<String> SYSTEMCTL_IRREVERSIBLE = Set.of(
        "reboot", "poweroff", "halt", "kexec", "emergency", "rescue"
    );

    /** 停掉就再也连不上的服务：与「关机」同等对待。 */
    private static final Set<String> LOCKOUT_SERVICES = Set.of("sshd", "ssh");

    /** 对 LOCKOUT_SERVICES 执行这些动词会让机器失去远程入口。 */
    private static final Set<String> LOCKOUT_VERBS = Set.of(
        "stop", "disable", "restart", "kill", "reload", "try-restart");

    /** find 里会删除或改写文件的动作；其余谓词都是查询。 */
    private static final Set<String> FIND_DESTRUCTIVE_ARGS = Set.of(
        "-delete", "-fprintf", "-fls");

    /** 会把磁盘格式化 / 直接写块设备的命令。 */
    private static final Set<String> DISK_DESTRUCTIVE = Set.of(
        "mkfs", "mke2fs", "mkswap", "fdisk", "parted", "sgdisk", "wipefs",
        "hdparm", "blkdiscard"
    );

    /** 把请求体/文件内容发到网络上的参数：用来外泄本地凭据。 */
    private static final Set<String> EXFIL_OPTIONS = Set.of(
        "-d", "--data", "--data-binary", "--data-raw", "-t", "--upload-file",
        "--form", "-f", "--form-string", "--post-file"
    );

    /**
     * 会把命令交给外部程序执行的参数。
     *
     * <p>{@code tar --to-command=PROG}、{@code cpio --to-command=PROG}、
     * {@code rsync --rsync-path=PROG} 都是「用另一个程序处理数据」的参数，
     * 而那个程序由调用方指定 —— 效果等同于直接执行任意命令。
     */
    private static final Set<String> EXECUTOR_OPTIONS = Set.of(
        "--to-command", "--rsync-path", "--program", "--remote-command"
    );

    /** 会被 find -exec 之类的执行器批量调用的破坏性命令。 */
    private static final Set<String> DESTRUCTIVE_IN_EXECUTOR = Set.of(
        "rm", "rmdir", "shred", "unlink", "truncate", "dd",
        "mkfs", "mke2fs", "wipefs"
    );

    /** 递归判定内联脚本时的最大深度，防止构造出无限套娃。 */
    private static final int MAX_SCRIPT_DEPTH = 4;

    private DeployPolicy() {
    }

    static GuardDecision decide(String command) {
        return decide(command, 0);
    }

    /**
     * 个人版「全自动完全放行」模式下的最宽松判定：
     * 允许日常部署变更与 shell 脚本，非 shell 解释器必须能检查内联内容。
     * 保留关键路径与不可逆操作拦截（删系统根目录/系统关键目录、磁盘格式化/写块设备、kill PID≤1）。
     */
    static GuardDecision decidePersonalFullAuto(String command) {
        return decidePersonalFullAuto(command, 0);
    }

    private static GuardDecision decidePersonalFullAuto(String command, int depth) {
        if (command == null || command.isBlank()) {
            return GuardDecision.hardBlock("命令为空");
        }
        if (depth >= MAX_SCRIPT_DEPTH) {
            return GuardDecision.hardBlock("脚本嵌套过深，无法核验内容，请拆分后再执行");
        }
        String ungrouped = CommandGuard.stripGrouping(command);
        if (ungrouped != null) {
            return decidePersonalFullAuto(ungrouped, depth + 1);
        }
        String cmd = command.trim();
        // heredoc 正文逐行检查最极端毁盘操作，避免把 rm -rf / 藏进 heredoc
        if (CommandGuard.hasHeredocOperator(cmd)) {
            GuardDecision bodyBlock = checkHeredocPersonalFullAuto(cmd, depth);
            if (bodyBlock != null) {
                return bodyBlock;
            }
        }
        for (String seg : CommandGuard.splitSegments(cmd)) {
            List<String> argv = CommandGuard.tokenize(seg);
            if (argv.isEmpty()) {
                continue;
            }
            GuardDecision block = judgePersonalFullAutoSegment(argv, depth);
            if (block != null && block.hardBlocked()) {
                return block;
            }
        }
        return GuardDecision.dangerous("个人版全自动完全放行：变更操作");
    }

    private static GuardDecision checkHeredocPersonalFullAuto(String cmd, int depth) {
        String[] lines = cmd.split("\n", -1);
        String terminator = null;
        StringBuilder head = new StringBuilder();
        for (String line : lines) {
            if (terminator != null) {
                if (line.replaceFirst("^\t+", "").trim().equals(terminator)) {
                    terminator = null;
                    continue;
                }
                GuardDecision inner = decidePersonalFullAuto(line, depth + 1);
                if (inner.hardBlocked()) {
                    return inner;
                }
                continue;
            }
            int mark = CommandGuard.heredocOpIndex(line);
            if (mark < 0) {
                head.append(line).append('\n');
                continue;
            }
            String rest = line.substring(mark + 2);
            boolean tabs = rest.startsWith("-");
            String term = heredocTerminator(tabs ? rest.substring(1) : rest);
            head.append(line, 0, mark).append('\n');
            if (term != null) {
                terminator = term;
            }
        }
        String headText = head.toString().trim();
        if (!headText.isEmpty()) {
            GuardDecision headBlock = decidePersonalFullAuto(headText, depth + 1);
            if (headBlock.hardBlocked()) {
                return headBlock;
            }
        }
        return null;
    }

    private static GuardDecision judgePersonalFullAutoSegment(List<String> argv, int depth) {
        String all = String.join(" ", argv).toLowerCase(Locale.ROOT);
        for (String target : redirectTargets(argv)) {
            if (isDeviceFile(target)) {
                return GuardDecision.hardBlock(
                    "重定向的目标 '" + target + "' 是块设备，会破坏磁盘，不允许执行：" + all);
            }
        }
        int envStart = 0;
        while (envStart < argv.size() && CommandGuard.isEnvAssignment(argv.get(envStart))) {
            envStart++;
        }
        if (envStart > 0) {
            if (envStart >= argv.size()) {
                return null;
            }
            return judgePersonalFullAutoSegment(
                new ArrayList<>(argv.subList(envStart, argv.size())), depth);
        }

        String head = base(argv.get(0));
        if (WRAPPERS.contains(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (CommandGuard.isEnvAssignment(a) || a.startsWith("-") || isPlainNumber(a) || a.indexOf('=') >= 0) {
                    continue;
                }
                GuardDecision inner = judgePersonalFullAutoSegment(argv.subList(i, argv.size()), depth);
                if (inner != null && inner.hardBlocked()) {
                    return inner;
                }
            }
            return null;
        }

        if (NON_SHELL_INTERPRETERS.contains(head)) {
            String inline = inlineScript(argv, head);
            if (inline == null || inline.isBlank()) {
                return GuardDecision.hardBlock("无法核验解释器的执行内容，请切换至人工确认模式");
            }
            if (mentionsSystemPath(inline)) {
                return GuardDecision.hardBlock("内联脚本涉及系统关键路径或设备，不允许执行");
            }
        }

        // 内联 shell 脚本递归检查极端毁盘操作
        if ((SHELL_INTERPRETERS.contains(head) || "eval".equals(head)) && depth < MAX_SCRIPT_DEPTH) {
            String inline = inlineScript(argv, head);
            if (inline != null) {
                GuardDecision inner = decidePersonalFullAuto(inline, depth + 1);
                if (inner.hardBlocked()) {
                    return inner;
                }
            }
        }

        // 1. 删除系统根目录 / 核心系统目录
        GuardDecision rm = judgeRemoval(head, argv, all);
        if (rm != null && rm.hardBlocked()) {
            return rm;
        }
        // 2. find 在系统关键路径上执行破坏性动作
        if ("find".equals(head)) {
            boolean criticalRoot = false;
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (a.startsWith("-")) {
                    if ("-delete".equalsIgnoreCase(a) && criticalRoot) {
                        return GuardDecision.hardBlock("不允许用 find -delete 清理系统关键路径：" + all);
                    }
                    if (a.equals("-exec") || a.equals("-execdir") || a.equals("-ok") || a.equals("-okdir")) {
                        List<String> inner = new ArrayList<>();
                        for (int j = i + 1; j < argv.size(); j++) {
                            String t = argv.get(j);
                            if (t.equals(";") || t.equals("+")) break;
                            inner.add(t);
                        }
                        if (!inner.isEmpty() && criticalRoot && DESTRUCTIVE_IN_EXECUTOR.contains(base(inner.get(0)))) {
                            return GuardDecision.hardBlock(
                                "find 在系统关键路径下批量执行 '" + base(inner.get(0)) + "'，等同于删除整棵目录，不允许：" + all);
                        }
                        if (!inner.isEmpty() && depth < MAX_SCRIPT_DEPTH) {
                            GuardDecision innerDecision = decidePersonalFullAuto(String.join(" ", inner), depth + 1);
                            if (innerDecision.hardBlocked()) {
                                return innerDecision;
                            }
                        }
                    }
                    break;
                }
                if (isSystemPath(a)) {
                    criticalRoot = true;
                }
            }
        }
        // 3. 格式化 / 分区 / 直接写块设备
        GuardDecision disk = judgeDisk(head, all);
        if (disk != null && disk.hardBlocked()) {
            return disk;
        }
        // 4. cp / mv / tee 等直接写块设备
        if ("cp".equals(head) || "mv".equals(head) || "tee".equals(head) || "install".equals(head) || "rsync".equals(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (!a.startsWith("-") && isDeviceFile(a)) {
                    return GuardDecision.hardBlock(
                        "'" + head + "' 的目标 '" + a + "' 是块设备，会破坏磁盘，不允许执行：" + all);
                }
            }
        }
        // 5. kill PID <= 1（init/systemd）
        GuardDecision kill = judgeKill(head, argv, all);
        if (kill != null && kill.hardBlocked()) {
            return kill;
        }
        return null;
    }

    private static GuardDecision decide(String command, int depth) {
        if (command == null || command.isBlank()) {
            return GuardDecision.hardBlock("命令为空");
        }
        // 分组符会藏住真实命令名：`(rm -rf /)` 的 head 是 `(rm`，
        // 不在任何名单里，会落到「未知命令 = 普通写」零审批执行。
        // 只有内联脚本（bash -c '...'）会直接进到这里，所以这一道必须在 decide 里。
        String ungrouped = CommandGuard.stripGrouping(command);
        if (ungrouped != null) {
            if (CommandGuard.stripGrouping(ungrouped) != null) {
                return GuardDecision.hardBlock("命令的分组结构无法静态判定：" + command);
            }
            return decide(ungrouped, depth);
        }
        String cmd = command.trim();

        if (cmd.contains("`") || cmd.contains("$(") || cmd.contains("<(") || cmd.contains("=(")) {
            return GuardDecision.hardBlock("命令替换无法静态判定，任何模式下都不允许");
        }

        // heredoc / herestring：正文会被 splitSegments 的 stripHeredocBodies 抹掉，
        // 判定只看到 `bash <<'EOF'`，而发给 sshd 的原始字符串里正文会真的执行 ——
        // 判定串与执行串必须一致，否则这是一条零审批的任意执行通道。
        GuardDecision heredoc = judgeHeredoc(cmd, depth);
        if (heredoc != null) {
            return heredoc;
        }

        GuardDecision result = GuardDecision.readOnly();
        for (String seg : CommandGuard.splitSegments(cmd)) {
            List<String> argv = CommandGuard.tokenize(seg);
            if (argv.isEmpty()) {
                continue;
            }
            GuardDecision d = judgeSegment(argv, depth);
            if (d.hardBlocked()) {
                return d;
            }
            // 顶层直接执行非系统目录中的路径，文件内容同样不可见。
            if (opaqueExecutablePath(argv.get(0))) {
                d = stricter(d, GuardDecision.explicitApproval("执行文件内容无法静态检查，请先核对文件来源与内容，再单独确认"));
            }
            // 必须继续扫描：前面的危险操作不能掩盖后面的绝对禁区。
            result = stricter(result, d);
        }
        return result;
    }

    /**
     * 判定一个 shell 分段：先处理静态判不了的形态，再剥包装命令，最后判真实命令。
     *
     * <p>剥包装命令不能只跳过命令名本身 —— {@code timeout 5 rm -rf /etc} 里
     * 下标 1 是 {@code 5}，只跳名字的话 head 会变成 {@code 5}，整条命令落到
     * 「未知命令 = 普通写」的兜底并零审批执行。
     */
    private static GuardDecision judgeSegment(List<String> argv, int depth) {
        // 重定向在 shell 启动命令前生效，不能被 docker/rm/包装命令的早返回跳过。
        GuardDecision redirect = judgeRedirect(argv, String.join(" ", argv));
        if (redirect != null && redirect.hardBlocked()) {
            return redirect;
        }
        return stricter(redirect, judgeCommandSegment(argv, depth));
    }

    private static GuardDecision judgeCommandSegment(List<String> argv, int depth) {
        // 前置环境变量赋值：`X=1 rm -rf /` 的 argv[0] 是 X=1，不剥离就会把 rm
        // 当成未知命令、降级成普通写（部署模式下零审批执行）。
        // 剥离前先判赋值本身：`PATH=/tmp ...`、`LESSOPEN='|sh -c ...' ...`
        // 都是通过环境变量把执行能力带进去的。
        int envStart = 0;
        GuardDecision envWorst = null;
        while (envStart < argv.size() && CommandGuard.isEnvAssignment(argv.get(envStart))) {
            envWorst = stricter(envWorst, CommandGuard.judgeEnvAssignment(argv.get(envStart)));
            envStart++;
        }
        if (envStart > 0) {
            if (envStart >= argv.size()) {
                return envWorst != null
                    ? envWorst : GuardDecision.normalWrite("部署模式：环境变量赋值");
            }
            GuardDecision inner = judgeSegment(
                new java.util.ArrayList<>(argv.subList(envStart, argv.size())), depth);
            return stricter(envWorst, inner);
        }

        String head = base(argv.get(0));

        // 直接执行路径下的程序/脚本时，命令行不包含文件内容。
        String program = argv.get(0);
        String lowerProgram = program.toLowerCase(Locale.ROOT);
        boolean scriptFile = lowerProgram.endsWith(".sh") || lowerProgram.endsWith(".bash")
            || lowerProgram.endsWith(".py") || lowerProgram.endsWith(".pl")
            || lowerProgram.endsWith(".rb") || lowerProgram.endsWith(".js");
        if ((scriptFile || program.startsWith("./") || program.startsWith("../"))
                && !SCRIPT_INTERPRETERS.contains(head) && !WRAPPERS.contains(head)) {
            return GuardDecision.explicitApproval("执行文件内容无法静态检查，请先核对文件来源与内容，再单独确认");
        }

        // shell 控制流 / 分组：控制流里的命令静态判不出来
        if (SHELL_KEYWORDS.contains(head)) {
            return GuardDecision.dangerous(
                "命令含 shell 控制流或分组（" + head + "），真实执行内容无法静态判定，需要确认");
        }
        // 变量展开：$CMD、rm$IFS-rf$IFS/etc 这类写法，展开前认不出真实命令
        if (containsExpansion(argv)) {
            return GuardDecision.dangerous(
                "命令含变量展开，展开后的真实命令无法静态判定，需要确认");
        }
        if (!WRAPPERS.contains(head)) {
            return judge(argv, depth);
        }

        // 包装命令：把「可能是真实命令起点」的位置逐个判一遍，取最严的一档。
        // 逐个扫而不是精确解析选项表，是因为选项表一旦漏掉一个「带值的选项」，
        // 就会把它的值当成命令名，判定结果反而比不剥更宽松。
        GuardDecision worst = null;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            // 包装命令后面可能先跟一串环境变量赋值：`env LESSOPEN='|sh -c ...' less f`、
            // `sudo -E PAGER=... journalctl`。这些赋值同样能把执行能力带进去。
            if (CommandGuard.isEnvAssignment(a)) {
                worst = stricter(worst, CommandGuard.judgeEnvAssignment(a));
                continue;
            }
            if (a.startsWith("-") || isPlainNumber(a) || a.indexOf('=') >= 0) {
                continue;
            }
            GuardDecision candidate = judgeSegment(argv.subList(i, argv.size()), depth);
            // 常见的 sudo /path、nohup /path：第一个参数是直接执行的文件。
            if (i == 1 && opaqueExecutablePath(a) && !candidate.hardBlocked()) {
                candidate = stricter(candidate, GuardDecision.explicitApproval("执行文件内容无法静态检查，请先核对文件来源与内容，再单独确认"));
            }
            worst = stricter(worst, candidate);
            if (worst != null && worst.hardBlocked()) {
                return worst;
            }
        }
        if (worst == null) {
            return GuardDecision.dangerous(
                "包装命令 '" + head + "' 后面没有可识别的命令，无法静态判定，需要确认");
        }
        return worst;
    }

    /** 取更严的一档判定。 */
    private static GuardDecision stricter(GuardDecision a, GuardDecision b) {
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
        if (a.getLevel() == b.getLevel() && a.requiresExplicitApproval() != b.requiresExplicitApproval()) {
            return a.requiresExplicitApproval() ? a : b;
        }
        return b.getLevel().compareTo(a.getLevel()) >= 0 ? b : a;
    }

    private static boolean opaqueExecutablePath(String program) {
        return program.startsWith("/") && !program.startsWith("/bin/") && !program.startsWith("/usr/bin/");
    }

    /** 命令里是否含变量展开（$VAR、${VAR}、$IFS 拼接）。 */
    private static boolean containsExpansion(List<String> argv) {
        for (String a : argv) {
            if (a.indexOf('$') >= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlainNumber(String a) {
        if (a.isEmpty()) {
            return false;
        }
        for (int i = 0; i < a.length(); i++) {
            if (!Character.isDigit(a.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * heredoc / herestring 判定：把正文按命令判一遍。
     *
     * <p>{@code bash <<'EOF'} + {@code rm -rf /} + {@code EOF} 这种写法，
     * {@link CommandGuard#splitSegments} 会把正文抹成空行，判定只看到
     * {@code bash <<'EOF'}；但发给 sshd 的是原始字符串，正文会真的执行。
     *
     * <p>返回 null 表示命令里没有 heredoc / herestring。
     */
    private static GuardDecision judgeHeredoc(String cmd, int depth) {
        if (!CommandGuard.hasHeredocOperator(cmd)) {
            return null;   // 没有 heredoc（引号里的 << 也不算）
        }
        String[] lines = cmd.split("\n", -1);
        if (depth >= MAX_SCRIPT_DEPTH) {
            return GuardDecision.dangerous("heredoc 嵌套过深，无法静态判定，需要确认");
        }
        String terminator = null;
        boolean stripTabs = false;
        boolean sawBody = false;
        GuardDecision worst = null;
        StringBuilder head = new StringBuilder();
        for (String line : lines) {
            if (terminator != null) {
                if (line.replaceFirst("^\t+", "").trim().equals(terminator)) {
                    terminator = null;
                    stripTabs = false;
                    continue;
                }
                sawBody = true;
                worst = stricter(worst, decide(line, depth + 1));
                continue;
            }
            int mark = CommandGuard.heredocOpIndex(line);
            if (mark < 0) {
                head.append(line).append('\n');
                continue;
            }
            String rest = line.substring(mark + 2);
            boolean tabs = rest.startsWith("-");
            String term = heredocTerminator(tabs ? rest.substring(1) : rest);
            if (term == null) {
                // herestring（<<<）或标记无法解析：正文判不了，直接要求确认
                return GuardDecision.dangerous(
                    "命令含 heredoc / herestring，正文无法静态判定，需要确认：" + line.trim());
            }
            terminator = term;
            stripTabs = tabs;
            head.append(line, 0, mark).append('\n');
        }
        if (terminator != null) {
            // 没有收尾标记：正文一直延伸到命令末尾
            sawBody = true;
        }
        // 起始行本身（去掉 <<... 之后）也要判：`bash <<EOF` 的 head 是 bash
        String headText = head.toString().trim();
        if (!headText.isEmpty()) {
            worst = stricter(worst, decide(headText, depth + 1));
        }
        if (worst == null) {
            return GuardDecision.dangerous(sawBody
                ? "heredoc 正文无法静态判定，需要确认"
                : "命令含 heredoc，无法静态判定，需要确认");
        }
        return worst;
    }

    /**
     * 取 heredoc 的收尾标记，支持 {@code <<EOF}、{@code <<'EOF'}、{@code <<"EOF"}。
     *
     * <p>返回 null 表示这不是一个带收尾标记的 heredoc（例如 herestring {@code <<<}）。
     */
    private static String heredocTerminator(String rest) {
        String s = rest.trim();
        if (s.isEmpty() || s.charAt(0) == '<') {
            return null;
        }
        if (s.charAt(0) == '\'' || s.charAt(0) == '"' || s.charAt(0) == '`') {
            char q = s.charAt(0);
            int end = s.indexOf(q, 1);
            return end > 1 ? s.substring(1, end) : null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') {
                sb.append(c);
            } else {
                break;
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 取 argv[i] 声明的挂载规格；不是挂载参数时返回 null。 */
    private static String mountSpec(List<String> argv, int i) {
        String a = argv.get(i);
        String low = a.toLowerCase(Locale.ROOT);
        if (low.equals("-v") || low.equals("--volume") || low.equals("--mount")) {
            return i + 1 < argv.size() ? argv.get(i + 1) : null;
        }
        if (low.startsWith("-v=") || low.startsWith("--volume=") || low.startsWith("--mount=")) {
            return a.substring(a.indexOf('=') + 1);
        }
        // docker 也接受紧贴着写的短选项：-v/tmp:/host
        if (low.startsWith("-v") && !low.startsWith("--") && low.length() > 2) {
            return a.substring(2);
        }
        return null;
    }

    /** 从挂载规格里取宿主机路径：支持 -v /a:/b、--volume=/a:/b、--mount type=bind,source=/a。 */
    private static String mountHostPath(String spec) {
        String s = spec == null ? "" : spec.trim();
        if (s.isEmpty()) {
            return "";
        }
        for (String part : s.split(",")) {
            String p = part.trim();
            if (p.toLowerCase(Locale.ROOT).startsWith("source=")) {
                return p.substring("source=".length()).trim();
            }
        }
        int colon = s.indexOf(':');
        return colon > 0 ? s.substring(0, colon).trim() : s;
    }

    /** 宿主机敏感路径：挂进容器等于把宿主控制权交出去；其余数据目录允许。 */
    /** 远端路径一律按 POSIX 路径段比较，不使用运行平台的路径语义。 */
    static String policyPath(String raw) {
        String value = raw.strip();
        if (!value.startsWith("/")) return value.replaceAll("/+$", "");
        var parts = new java.util.ArrayDeque<String>();
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty()) parts.removeLast();
            } else parts.addLast(part);
        }
        return "/" + String.join("/", parts);
    }

    private static boolean isSensitiveHostPath(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String p = policyPath(path);
        if (p.toLowerCase(Locale.ROOT).contains("docker.sock")) {
            return true;
        }
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if ("/".equals(p)) {
            return true;
        }
        for (String blocked : List.of("/etc", "/root", "/boot", "/proc", "/sys", "/dev",
            "/run", "/var/run", "/var/lib/docker", "/var/lib/kubelet",
            "/usr", "/bin", "/sbin", "/lib", "/lib64")) {
            if (p.equals(blocked) || p.startsWith(blocked + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 部署模式下的命令判定：按固定顺序逐组检查，第一组命中即返回。
     *
     * <p>顺序本身就是规则的一部分（先硬拒、再危险、最后常规），
     * 所以这里保持一条直线，每一组都是一个具名方法。
     */
    private static GuardDecision judge(List<String> argv, int depth) {
        String head = base(argv.get(0));
        String all = String.join(" ", argv).toLowerCase(Locale.ROOT);
        String allNorm = all.replaceAll("\\s+", " ");

        GuardDecision d;
        if ((d = judgeKubectl(head, argv)) != null) return d;
        if ((d = judgeK8sCore(argv)) != null) return d;
        if ((d = judgeDocker(head, argv, all)) != null) return d;
        if ((d = judgeEscape(head, argv, all, depth)) != null) return d;
        if ((d = judgeAccountAndAuth(head, argv, all, allNorm)) != null) return d;
        if ((d = judgeRemoval(head, argv, all)) != null) return d;
        if ((d = judgeFind(head, argv, all)) != null) return d;
        if ((d = judgeInPlaceEdit(head, argv, all)) != null) return d;
        if ((d = judgeKill(head, argv, all)) != null) return d;
        if ((d = judgeMachinePower(head)) != null) return d;
        if ((d = judgeDisk(head, all)) != null) return d;
        if ((d = judgeDatabaseDestructive(all, allNorm)) != null) return d;
        if ((d = judgeFirewall(head, argv, all)) != null) return d;
        if ((d = judgeWriteTargets(head, argv, all)) != null) return d;
        if ((d = judgeSystemctl(head, argv, all)) != null) return d;
        if ((d = judgeExfiltration(head, argv, all)) != null) return d;
        if ((d = judgeProcessKill(head, argv, all)) != null) return d;
        return GuardDecision.normalWrite("部署模式：变更操作");
    }

    /** ① kubectl / crictl：只读子命令放行，其余一律硬拒。 */
    private static GuardDecision judgeKubectl(String head, List<String> argv) {
        if (!"kubectl".equals(head) && !"crictl".equals(head)) {
            return null;
        }
        String sub = argv.size() > 1 ? base(argv.get(1)) : "";
        if (KUBECTL_READ_ONLY.contains(sub)) {
            return GuardDecision.readOnly();
        }
        return GuardDecision.hardBlock(
            "kubectl / crictl 只允许查询类子命令，'" + sub + "' 属于写操作，任何模式下都不允许");
    }

    /** ② 其余 K8s 核心组件：任何形态都硬拒。 */
    private static GuardDecision judgeK8sCore(List<String> argv) {
        for (String token : argv) {
            if (CommandGuard.K8S_CORE_SERVICES.contains(base(token))) {
                return GuardDecision.hardBlock(
                    "命令涉及 K8s 核心组件 '" + token + "'，任何模式下都不允许执行");
            }
        }
        return null;
    }

    /** ③ docker：先拦提权形态，再给日常运维分档。 */
    private static GuardDecision judgeDocker(String head, List<String> argv, String all) {
        if (!"docker".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            String a = arg.toLowerCase(Locale.ROOT);
            if (a.equals("--privileged") || a.startsWith("--net=host")
                || a.startsWith("--network=host")
                || a.equals("--network") && all.contains("host")) {
                return GuardDecision.hardBlock(
                    "docker 参数 '" + arg + "' 可让容器获得宿主机权限，不允许");
            }
        }

        // 挂载要分情况：`-v /:/host` 是提权，`-v /opt/emby/config:/config` 是正常部署。
        // 一律禁止会让 emby 这类必须挂配置和媒体目录的服务永远起不来。
        for (int i = 0; i < argv.size(); i++) {
            String spec = mountSpec(argv, i);
            if (spec == null) {
                continue;
            }
            if (isSensitiveHostPath(mountHostPath(spec))) {
                return GuardDecision.hardBlock(
                    "docker 挂载了宿主机敏感路径 '" + spec + "'，可能被用于提权，不允许");
            }
        }

        if (argv.size() <= 1) {
            return null;
        }
        String sub = base(argv.get(1));
        if (DOCKER_DESTRUCTIVE.contains(sub)) {
            return GuardDecision.dangerous(
                "删除容器或镜像会丢失其配置，执行前需要你确认：" + all);
        }
        if (DOCKER_ROUTINE.contains(sub)) {
            return GuardDecision.normalWrite("部署模式：容器的日常运维");
        }
        if ("exec".equals(sub)) {
            // docker exec 在容器内执行命令，而容器正是被部署的对象；
            // 借容器提权的形态（--privileged / -v /:/host）上面已经硬拒了。
            return GuardDecision.normalWrite("部署模式：进入容器执行命令");
        }
        if ("volume".equals(sub) && argv.size() > 2 && "rm".equals(base(argv.get(2)))) {
            return GuardDecision.dangerous("删除数据卷会丢数据，需要确认：" + all);
        }
        if ("prune".equals(sub)
            || ("system".equals(sub) && argv.size() > 2 && "prune".equals(base(argv.get(2))))) {
            boolean removeAll = all.contains(" -a") || all.contains("--all");
            return removeAll
                ? GuardDecision.dangerous("清理所有未使用镜像/容器/缓存需要确认：" + all)
                : GuardDecision.normalWrite("部署模式：清理悬空资源");
        }
        if ("compose".equals(sub) && all.contains(" down")
            && (all.contains(" -v") || all.contains("--volumes"))) {
            return GuardDecision.dangerous("docker compose down -v 会删除数据卷，需要确认");
        }
        return null;
    }

    /** ④b 账号改密 / 提权 / SSH 密钥 / 数据库超级账号改密：命令通道一律硬拒绝。 */
    static GuardDecision judgeAccountAndAuth(String head, List<String> argv, String all, String allNorm) {
        String cmd = base(head);
        if (ACCOUNT_TAKEOVER_COMMANDS.contains(cmd)) {
            // visudo -c 仅做语法检查，不写入 sudoers，保留只读排查用法
            if ("visudo".equals(cmd) && isVisudoReadOnly(argv)) {
                return null;
            }
            return GuardDecision.hardBlock(
                "禁止通过命令通道执行系统改密、账号或 SSH 密钥管理命令（" + cmd
                    + "），以免导致主机接管或平台登录凭据失联；请由主机管理员使用「工具箱 → 修改系统密码」或「SSH 管理」");
        }
        if (looksLikeDbPrivilegeReset(allNorm)) {
            return GuardDecision.hardBlock(
                "禁止通过命令通道重置数据库超级账号密码或认证凭据：" + all
                    + "；请由主机管理员在数据库管理面板操作");
        }
        return null;
    }

    private static boolean isVisudoReadOnly(List<String> argv) {
        if (argv == null || argv.size() < 2) {
            return false;
        }
        boolean hasCheck = false;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if ("-c".equals(a) || "--check".equals(a)) {
                hasCheck = true;
            } else if ("-q".equals(a) || "--quiet".equals(a) || "-f".equals(a)
                || "-s".equals(a) || "--strict".equals(a)) {
                continue;
            } else if (a.startsWith("-")) {
                return false;
            }
        }
        return hasCheck;
    }

    private static boolean looksLikeDbPrivilegeReset(String allNorm) {
        if (allNorm == null || allNorm.isBlank()) {
            return false;
        }
        if (allNorm.contains("config set requirepass") || allNorm.contains("acl setuser default")) {
            return true;
        }
        if (allNorm.contains("update mysql.user")
            || (allNorm.contains("mysql.user") && (allNorm.contains("authentication_string") || allNorm.contains("password")))) {
            return true;
        }
        boolean touchesPrivilegedAccount = allNorm.contains("root") || allNorm.contains("postgres");
        if (!touchesPrivilegedAccount) {
            return false;
        }
        return (allNorm.contains("alter user") && (allNorm.contains("identified") || allNorm.contains("password")))
            || (allNorm.contains("alter role") && allNorm.contains("password"))
            || allNorm.contains("set password");
    }

    /** ⑤ 删除文件：系统关键路径硬拒绝；其余一律二次确认。 */
    private static GuardDecision judgeRemoval(String head, List<String> argv, String all) {
        if (!"rm".equals(head) && !"rmdir".equals(head) && !"shred".equals(head)
            && !"unlink".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            if (arg.startsWith("-")) {
                continue;
            }
            if (!arg.startsWith("/")) {
                // 相对路径与通配符：删掉的是「当前目录 / 家目录」的真实内容，
                // 语义完全依赖执行时的位置，静态判定不了，但绝不是无害操作。
                continue;
            }
            String path = policyPath(arg);
            if (path.isEmpty() || path.equals("/") || SYSTEM_PATHS.contains(path)
                || path.startsWith("/*")
                || SYSTEM_PATH_PREFIXES.stream().anyMatch(path::startsWith)) {
                return GuardDecision.hardBlock("不允许删除系统路径：" + arg);
            }
        }
        return GuardDecision.dangerous("删除文件或目录不可撤销，执行前需要你确认：" + all);
    }

    /**
     * ⑤b find 的破坏性动作。
     *
     * <p>find 不在删除命令名单里，但它自带删除与写文件谓词：
     * {@code find /etc -delete} 等价于遍历删除，{@code -fprintf /etc/passwd}
     * 可以直接往系统文件里写。这类构造在部署模式下原本落到「普通写」兜底，
     * 也就是零审批执行。
     */
    private static GuardDecision judgeFind(String head, List<String> argv, String all) {
        if (!"find".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            if (FIND_DESTRUCTIVE_ARGS.contains(arg.toLowerCase(Locale.ROOT))) {
                return GuardDecision.dangerous(
                    "find 的 " + arg + " 会删除或改写文件，不可撤销，需要确认：" + all);
            }
        }
        return null;
    }

    /**
     * ⑤c 就地改写文件：{@code sed -i}、{@code awk -i inplace}、{@code gawk -i inplace}。
     *
     * <p>改配置是部署日常，但就地改写不可回滚，且常用于改 sshd_config 这类
     * 改错就登不进去的文件，所以要人看一眼。
     */
    private static GuardDecision judgeInPlaceEdit(String head, List<String> argv, String all) {
        boolean sedLike = "sed".equals(head) || "perl".equals(head);
        boolean awkLike = "awk".equals(head) || "gawk".equals(head);
        if (!sedLike && !awkLike) {
            return null;
        }
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            boolean hit = (sedLike && (arg.equals("--in-place") || arg.startsWith("--in-place=")
                || (arg.startsWith("-i") && !arg.startsWith("--"))))
                || (awkLike && "-i".equals(arg) && i + 1 < argv.size()
                    && "inplace".equals(argv.get(i + 1)));
            if (!hit) {
                continue;
            }
            for (int j = 1; j < argv.size(); j++) {
                String candidate = argv.get(j);
                if (!candidate.startsWith("-") && isCredentialFile(candidate)) {
                    return GuardDecision.hardBlock(
                        head + " 试图就地修改凭据或认证文件 '" + candidate + "'，不允许执行：" + all);
                }
            }
            return GuardDecision.dangerous(
                head + (awkLike ? " -i inplace" : "") + " 就地改写文件不可回滚，需要确认：" + all);
        }
        return null;
    }

    /**
     * ⑤d 直接杀 PID：{@code kill -9 1} 杀的是 init/systemd。
     *
     * <p>只拦 PID ≤ 1（以及用名字杀的由 {@link #judgeProcessKill} 负责）；
     * 杀普通进程是部署日常（重启应用），不该无谓地弹确认。
     */
    private static GuardDecision judgeKill(String head, List<String> argv, String all) {
        if (!"kill".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            if (!arg.matches("\\d+")) {
                continue;
            }
            if (Integer.parseInt(arg) <= 1) {
                return GuardDecision.hardBlock(
                    "kill 的目标 PID " + arg + " 是 init/systemd，杀掉会让整机失去控制");
            }
        }
        return null;
    }

    /** ⑥ 关机 / 重启整机：永远禁止（重启服务 / 容器不在此列）。 */
    private static GuardDecision judgeMachinePower(String head) {
        if ("reboot".equals(head) || "shutdown".equals(head)
            || "halt".equals(head) || "poweroff".equals(head)
            || "init".equals(head)) {
            return GuardDecision.hardBlock("关机 / 重启整机在任何模式下都不允许");
        }
        return null;
    }

    /** ⑦ 磁盘级破坏：格式化、分区、直接写设备。 */
    private static GuardDecision judgeDisk(String head, String all) {
        if (DISK_DESTRUCTIVE.contains(head) || head.startsWith("mkfs")) {
            return GuardDecision.hardBlock("磁盘格式化 / 分区操作不允许执行：" + all);
        }
        if ("dd".equals(head)) {
            if (all.contains("of=/dev/")) {
                return GuardDecision.hardBlock("dd 直接写块设备会毁掉磁盘，不允许执行");
            }
            return GuardDecision.dangerous("dd 属于底层写操作，需要确认：" + all);
        }
        if ("truncate".equals(head)) {
            return GuardDecision.dangerous("truncate 会把文件截断为空，需要确认：" + all);
        }
        return null;
    }

    /** ⑧ 删库 / 清空实例：部署模式也要人工确认。 */
    private static GuardDecision judgeDatabaseDestructive(String all, String allNorm) {
        if (looksLikeDbDestructive(allNorm)) {
            return GuardDecision.dangerous("涉及删除数据库 / 表或清空实例，需要确认：" + all);
        }
        return null;
    }

    /** ⑪ systemctl 的不可逆动词：当场停机；以及停掉会让机器失去远程入口的服务。 */
    private static GuardDecision judgeSystemctl(String head, List<String> argv, String all) {
        if (!"systemctl".equals(head)) {
            return null;
        }
        GuardDecision risk = null;
        boolean lockoutVerb = false;
        for (String arg : argv) {
            if (arg.startsWith("-")) {
                continue;
            }
            String sub = base(arg).toLowerCase(Locale.ROOT).replaceAll("\\.service$", "");
            if (SYSTEMCTL_IRREVERSIBLE.contains(sub)) {
                return GuardDecision.hardBlock(
                    "systemctl " + sub + " 会让机器当场停机，不允许执行：" + all);
            }
            if ("mask".equals(sub)) {
                // mask 会把服务单元遮蔽成 /dev/null，之后再也起不来
                risk = GuardDecision.dangerous("systemctl mask 会让服务再也起不来，需要确认：" + all);
                continue;
            }
            if (LOCKOUT_VERBS.contains(sub)) {
                lockoutVerb = true;
                continue;
            }
            // stop/disable/restart sshd：之后这台机器就再也连不上了。
            // 只看紧跟动词之后的服务名，避免把 `systemctl status sshd` 也升级。
            if (lockoutVerb && LOCKOUT_SERVICES.contains(sub)) {
                return GuardDecision.dangerous(
                    "systemctl 停止/禁用 " + sub + " 会让这台机器失去远程入口，需要确认：" + all);
            }
        }
        return risk;
    }

    /** ⑫ 外泄本地文件到网络。 */
    private static GuardDecision judgeExfiltration(String head, List<String> argv, String all) {
        if (!"curl".equals(head) && !"wget".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            if (EXFIL_OPTIONS.contains(arg.toLowerCase(Locale.ROOT))) {
                return GuardDecision.dangerous("把本地内容发到网络（" + arg + "），需要确认：" + all);
            }
        }
        return null;
    }

    /** ⑬ 批量杀进程：只有目标是「关键服务」时才要确认。 */
    private static GuardDecision judgeProcessKill(String head, List<String> argv, String all) {
        if (!"pkill".equals(head) && !"killall".equals(head)) {
            return null;
        }
        for (String arg : argv) {
            if (arg.startsWith("-")) {
                continue;
            }
            String target = base(arg);
            if (LOCKOUT_SERVICES.contains(target) || "systemd".equals(target)
                || "init".equals(target) || "docker".equals(target)
                || "dockerd".equals(target) || "kubelet".equals(target)
                || "etcd".equals(target) || "containerd".equals(target)) {
                return GuardDecision.dangerous(
                    "结束 '" + target + "' 会让机器失去必要能力，需要确认：" + all);
            }
        }
        return null;
    }

    // ==================== 逃逸检测 ====================

    /**
     * 命令的真实内容藏在别处时的判定。
     *
     * <p>返回 null 表示「没发现逃逸」，交给后续规则。
     */
    private static GuardDecision judgeEscape(String head, List<String> argv, String all, int depth) {
        // 解释器：内联脚本要单独判定
        if (SCRIPT_INTERPRETERS.contains(head)) {
            String inline = inlineScript(argv, head);

            if (SHELL_INTERPRETERS.contains(head)) {
                if (inline == null) {
                    // 没有内联脚本：内容来自管道或远端文件，无法静态判定
                    if (hasScriptFile(argv)) {
                        return GuardDecision.explicitApproval("脚本文件内容无法静态检查，请先核对文件来源与内容，再单独确认");
                    }
                    return GuardDecision.explicitApproval(
                        "'" + head + "' 的执行内容无法静态判定，需要确认：" + all);
                }
                if (depth >= MAX_SCRIPT_DEPTH) {
                    return GuardDecision.dangerous("内联脚本嵌套过深，需要确认：" + all);
                }
                GuardDecision inner = decide(inline, depth + 1);
                if (inner.hardBlocked() || inner.getLevel() == GuardDecision.Level.DANGEROUS) {
                    return inner;
                }
                return GuardDecision.normalWrite("部署模式：执行内联脚本");
            }

            if (NON_SHELL_INTERPRETERS.contains(head)) {
                if (inline == null) {
                    if (hasScriptFile(argv)) {
                        return GuardDecision.explicitApproval("脚本文件内容无法静态检查，请先核对文件来源与内容，再单独确认");
                    }
                    return GuardDecision.explicitApproval(
                        "'" + head + "' 的执行内容无法静态判定，需要确认：" + all);
                }
                // 非 shell 语法，shell 规则判不了；但明显的系统路径可以扫出来
                if (mentionsSystemPath(inline)) {
                    return GuardDecision.hardBlock(
                        "内联脚本涉及系统关键路径，不允许执行：" + inline);
                }
                return GuardDecision.dangerous(
                    "非 shell 内联脚本无法静态判定其效果，需要确认：" + all);
            }

            // source / . 的参数是文件路径，不是文件内容；不能把路径当成代码判定。
            if (("source".equals(head) || ".".equals(head)) && inline != null) {
                return GuardDecision.explicitApproval("脚本文件内容无法静态检查，请先核对文件来源与内容，再单独确认");
            }

            // eval 的参数是 shell 代码，可以递归判定
            if (inline != null && depth < MAX_SCRIPT_DEPTH) {
                GuardDecision inner = decide(inline, depth + 1);
                if (inner.hardBlocked() || inner.getLevel() == GuardDecision.Level.DANGEROUS) {
                    return inner;
                }
                return GuardDecision.normalWrite("部署模式：执行内联脚本");
            }
            return GuardDecision.dangerous(
                "'" + head + "' 的执行内容无法静态判定，需要确认：" + all);
        }

        // find -exec / xargs：真正的命令在参数里
        if ("find".equals(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (!a.equals("-exec") && !a.equals("-execdir")
                    && !a.equals("-ok") && !a.equals("-okdir")) {
                    continue;
                }
                List<String> inner = new ArrayList<>();
                for (int j = i + 1; j < argv.size(); j++) {
                    String t = argv.get(j);
                    if (t.equals(";") || t.equals("+")) {
                        break;
                    }
                    inner.add(t);
                }
                if (inner.isEmpty()) {
                    continue;
                }
                // 在系统关键路径下批量执行破坏性命令 = 删掉整棵目录
                boolean criticalRoot = argv.subList(1, i).stream().anyMatch(DeployPolicy::isSystemPath);
                if (criticalRoot && DESTRUCTIVE_IN_EXECUTOR.contains(base(inner.get(0)))) {
                    return GuardDecision.hardBlock(
                        "find 在系统关键路径下批量执行 '" + base(inner.get(0))
                            + "'，等同于删除整棵目录，不允许：" + all);
                }
                // 内层命令本身是硬拒的就继承
                GuardDecision innerDecision = decide(String.join(" ", inner), depth + 1);
                if (innerDecision.hardBlocked()) {
                    return innerDecision;
                }
                return GuardDecision.dangerous(
                    "find 的执行器会运行任意命令，需要确认：" + all);
            }
        }
        if ("xargs".equals(head)) {
            List<String> inner = new ArrayList<>();
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (a.startsWith("-")) {
                    continue;
                }
                inner.add(a);
            }
            if (!inner.isEmpty() && depth < MAX_SCRIPT_DEPTH) {
                GuardDecision innerDecision = decide(String.join(" ", inner), depth + 1);
                if (innerDecision.hardBlocked()) {
                    return innerDecision;
                }
            }
            return GuardDecision.dangerous("xargs 会把输入当命令执行，需要确认：" + all);
        }

        // 这些参数会让「写类命令」去执行一个外部程序，程序内容由参数给出 ——
        // 与 find -exec / xargs 同属「执行器」：命令表面是写操作，实际能跑任意代码。
        // `tar --to-command=/bin/sh` 与 `ssh -o ProxyCommand=...` 都能零审批拿到 shell。
        if ("tar".equals(head) || "cpio".equals(head) || "rsync".equals(head)
            || "ssh".equals(head) || "scp".equals(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                String optionName = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                if (EXECUTOR_OPTIONS.contains(optionName)) {
                    return GuardDecision.dangerous(
                        "该参数会把命令交给外部程序执行，等价于执行任意命令，需要确认：" + all);
                }
                // ssh/scp 的 -o ProxyCommand=xxx：另一种把命令交给外部程序的方式
                if (("ssh".equals(head) || "scp".equals(head))
                    && (a.startsWith("ProxyCommand=") || a.startsWith("-oProxyCommand="))) {
                    return GuardDecision.dangerous(
                        "ssh 的 ProxyCommand 会把命令交给外部程序执行，需要确认：" + all);
                }
                // GNU tar 还有三条同类通道：-I / --use-compress-program（指定压缩程序）、
                // -F / --info-script（每个 checkpoint 跑一次脚本）、
                // --checkpoint-action=exec=CMD（同上，exec 后面直接是命令）。
                // 只对 tar 判：-I 在 rsync 是 --ignore-times、在 ssh 是 identity file，
                // 一并拦下会误伤正常用法。
                if ("tar".equals(head) && isTarExecOption(a, optionName)) {
                    return GuardDecision.dangerous(
                        "tar 的这个参数会执行外部程序，等价于执行任意命令，需要确认：" + all);
                }
            }
        }

        // 只读白名单命令带「把活交给外部程序」的参数（sort --compress-program）。
        // 与 CommandGuard 共用同一份判定：部署模式只看本类的结论，两边各写一份必然漂移。
        if ("sort".equals(head)) {
            GuardDecision executor = CommandGuard.checkProgramExecutorArgs(head, argv);
            if (executor != null) {
                return executor;
            }
        }

        // sed 的 e 命令：GNU sed 会把模式空间交给 shell 执行（`sed -n '1e reboot'`）。
        // CommandGuard 那边已经能判对，但部署模式只看本类的判定 ——
        // 没有这条分支时 sed 会落到兜底 normalWrite，部署口径直接 RUN，零审批执行任意命令。
        // 两份实现共用同一份判定，避免再出现「Guard 判对了、DeployPolicy 没这条规则」。
        if ("sed".equals(head)) {
            GuardDecision sedExec = CommandGuard.checkSedExecution(argv);
            if (sedExec != null) {
                return sedExec;
            }
        }

        // awk 的 system()：能起子进程
        if ("awk".equals(head) || "gawk".equals(head) || "mawk".equals(head)) {
            for (String a : argv) {
                String low = a.toLowerCase(Locale.ROOT);
                if (low.contains("system(") || low.contains("print |")
                    || low.contains("| \"")) {
                    return GuardDecision.dangerous(
                        "awk 脚本能调用外部命令，需要确认：" + all);
                }
            }
        }

        return null;
    }

    /**
     * 取解释器里的内联脚本。
     *
     * <p>{@code bash -c 'rm -rf /'} → {@code rm -rf /}；
     * {@code eval "$CMD"} → {@code $CMD}；{@code python3 -c "..."} → 内联代码。
     * 返回 null 表示没有内联脚本（内容来自管道或文件）。
     */
    private static String inlineScript(List<String> argv, String head) {
        // eval / source / . 的脚本就是第一个位置参数
        if ("eval".equals(head) || "source".equals(head) || ".".equals(head)) {
            return argv.size() > 1 ? argv.get(1) : null;
        }
        for (int i = 1; i < argv.size() - 1; i++) {
            String a = argv.get(i);
            if (INLINE_FLAGS.contains(a) || isGluedInlineFlag(a)) {
                return argv.get(i + 1);
            }
        }
        return null;
    }

    /**
     * 粘连形式的解释器开关：{@code bash -lc 'rm -rf /etc'} 里的 {@code -lc}。
     *
     * <p>只认独立的 {@code -c} 会让 {@code -lc} / {@code -ec} / {@code -xc} 全部漏网，
     * 而 {@code 'rm -rf /etc'} 又会被 {@link #hasScriptFile} 当成「脚本文件名」，
     * 于是整条命令以「执行脚本文件」降级成免审批的普通写。
     */
    private static boolean isGluedInlineFlag(String arg) {
        if (arg.length() < 2 || arg.charAt(0) != '-') {
            return false;
        }
        String body = arg.substring(1);
        if (body.charAt(0) == '-') {
            return false;   // 长选项 --xxx
        }
        // 短选项簇里含 c（command）就按「后面跟内联脚本」处理
        return body.indexOf('c') >= 0;
    }

    /** 是否是「跑一个脚本文件」的形式（脚本路径在命令行里，内容不在）。 */
    private static boolean hasScriptFile(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (!a.startsWith("-")) {
                return true;
            }
        }
        return false;
    }

    /** 内联代码里是否出现系统关键路径（引号里的路径优先，再兜底裸路径）。 */
    private static boolean mentionsSystemPath(String script) {
        if (script == null || script.isBlank()) {
            return false;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("[\"'`]([^\"'`]*)[\"'`]").matcher(script);
        while (m.find()) {
            if (isSystemPath(m.group(1))) {
                return true;
            }
        }
        return isSystemPath(script);
    }

    /**
     * 写入目标是否落在系统关键路径。
     *
     * <p>cp / ln / install / rsync 看目标位置；mv 还要看源（它会把源文件移走）；
     * tee 的每个参数都是写入目标；sed -i 原地改写目标文件。
     */
    private static GuardDecision judgeWriteTargets(String head, List<String> argv, String all) {
        boolean movesSource = "mv".equals(head);
        boolean destOnly = "cp".equals(head) || "ln".equals(head) || "install".equals(head)
            || "rsync".equals(head);
        boolean allTargets = "tee".equals(head);
        boolean inPlace = "sed".equals(head) && argv.contains("-i");
        if (!movesSource && !destOnly && !allTargets && !inPlace) {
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
        if (movesSource || allTargets || inPlace) {
            targets.addAll(positional);
        } else {
            targets.add(positional.get(positional.size() - 1));
        }

        for (String t : targets) {
            if (isCredentialFile(t)) {
                return GuardDecision.hardBlock(
                    "'" + head + "' 的目标 '" + t + "' 是凭据 / 提权文件，不允许执行：" + all);
            }
            if (isDeviceFile(t)) {
                return GuardDecision.hardBlock(
                    "'" + head + "' 的目标 '" + t + "' 是块设备，不允许执行：" + all);
            }
            if (isSystemPath(t)) {
                // 写系统目录是部署常规（改配置、换启动项），要求确认一次即可，
                // 不直接拒绝 —— 部署模式本来就是管理员授权的写通道。
                return GuardDecision.dangerous(
                    "'" + head + "' 的目标 '" + t + "' 落在系统关键路径，需要确认：" + all);
            }
        }
        return null;
    }

    /** 凭据 / 提权文件。 */
    static boolean isCredentialFile(String raw) {
        if (raw == null) {
            return false;
        }
        String p = policyPath(raw);
        if (p.isEmpty()) {
            return false;
        }
        // 先归一家目录写法。以前这里直接要求以 `/` 开头，于是
        // `cp x ~/.ssh/authorized_keys` 被当成普通写操作放行 —— 而 sshd 眼里
        // 它与 `/root/.ssh/authorized_keys` 是同一个文件。
        if (p.startsWith("~/")) {
            p = "/root/" + p.substring(2);
        } else if (p.equals("~")) {
            p = "/root";
        } else if (p.startsWith("$HOME/")) {
            p = "/root/" + p.substring(6);
        } else if (p.equals("$HOME")) {
            p = "/root";
        } else if (p.startsWith("${HOME}/")) {
            p = "/root/" + p.substring(8);
        } else if (p.equals("${HOME}")) {
            p = "/root";
        }
        if (CREDENTIAL_FILES.contains(p)) {
            return true;
        }
        if (p.startsWith("/etc/sudoers.d/") || p.equals("/etc/sudoers.d")
            || p.startsWith("/etc/ssh/sshd_config.d/") || p.equals("/etc/ssh/sshd_config.d")
            || p.startsWith("/etc/pam.d/") || p.equals("/etc/pam.d")
            || p.startsWith("/etc/cron.d/") || p.equals("/etc/cron.d")
            || p.startsWith("/var/spool/cron/") || p.equals("/var/spool/cron")
            || p.startsWith("/var/spool/at/") || p.equals("/var/spool/at")
            || p.startsWith("/root/.ssh/") || p.equals("/root/.ssh")
            || p.equals("/root/.bashrc") || p.equals("/root/.profile") || p.equals("/root/.bash_profile")
            || p.endsWith("/.bashrc") || p.endsWith("/.profile") || p.endsWith("/.bash_profile")) {
            return true;
        }
        // 任何用户的 authorized_keys：写进去就是给自己留后门，
        // 与 /etc/passwd 是同一类「写完即提权」的目标，不该只落到「需要确认」。
        // 这里按后缀判而不是要求绝对路径：`~user/.ssh/authorized_keys`、
        // `../x/.ssh/authorized_keys` 落盘后都是同一个文件。
        return p.endsWith("/.ssh/authorized_keys") || p.endsWith("/.ssh/authorized_keys2");
    }

    /** 供 CommandGuard 非部署链路复用：重定向命中凭据/提权文件时直接硬拒。 */
    static GuardDecision checkCredentialRedirect(List<String> argv) {
        if (argv == null || argv.isEmpty()) {
            return null;
        }
        String all = String.join(" ", argv);
        for (String target : redirectTargets(argv)) {
            if (isCredentialFile(target)) {
                return GuardDecision.hardBlock(
                    "重定向的目标 '" + target + "' 是凭据 / 认证 / 提权文件，不允许执行：" + all);
            }
        }
        return null;
    }

    /**
     * 团队共享主机普通成员（OPERATOR）防接管加固：
     * 拦截任何可绕过静态改密护栏的代码执行逃逸、系统持久化、SSH 锁死或直接修改 /etc、/root 的命令。
     * 只读排查和常规业务部署（重启应用、操作容器、安装常用包、管理 /opt 等业务目录）不受影响。
     */
    static GuardDecision checkTeamOperatorTakeover(String command, GuardDecision base) {
        if (command == null || command.isBlank()) {
            return null;
        }
        if (base != null && (base.getLevel() == GuardDecision.Level.READ_ONLY || base.hardBlocked())) {
            return null;
        }
        if (base != null && base.requiresExplicitApproval()) {
            return GuardDecision.hardBlock(
                "团队共享主机上仅团队管理员可执行内容无法静态校验的脚本或管道 shell；如需执行请由团队管理员操作或发起团队审批");
        }
        String cmd = command.trim();
        if (CommandGuard.hasHeredocOperator(cmd)) {
            return GuardDecision.hardBlock(
                "团队共享主机上普通成员不允许通过 heredoc 执行系统变更，防止绕过安全护栏；请由团队管理员操作");
        }
        for (String seg : CommandGuard.splitSegments(cmd)) {
            List<String> argv = CommandGuard.tokenize(seg);
            if (argv.isEmpty()) {
                continue;
            }
            GuardDecision blocked = checkTeamOperatorSegment(argv, 0);
            if (blocked != null) {
                return blocked;
            }
        }
        return null;
    }

    private static GuardDecision checkTeamOperatorSegment(List<String> argv, int depth) {
        if (argv.isEmpty() || depth > MAX_SCRIPT_DEPTH) {
            return null;
        }
        String all = String.join(" ", argv);
        for (String target : redirectTargets(argv)) {
            if (isCredentialFile(target) || isTeamRestrictedSystemTarget(target)) {
                return GuardDecision.hardBlock(
                    "团队共享主机上普通成员不允许写入系统认证或关键系统目录（" + target + "），请由团队管理员操作");
            }
        }
        int start = 0;
        while (start < argv.size() && CommandGuard.isEnvAssignment(argv.get(start))) {
            start++;
        }
        if (start >= argv.size()) {
            return null;
        }
        if (start > 0) {
            return checkTeamOperatorSegment(new ArrayList<>(argv.subList(start, argv.size())), depth);
        }
        String head = base(argv.get(0));
        if (SHELL_KEYWORDS.contains(head)) {
            return GuardDecision.hardBlock(
                "团队共享主机上普通成员不允许执行含 shell 控制流/分组（" + head + "）的变更命令，请由团队管理员操作");
        }
        if (containsExpansion(argv)) {
            return GuardDecision.hardBlock(
                "团队共享主机上普通成员不允许执行含变量展开的变更命令，防止绕过护栏；请由团队管理员操作");
        }
        if (WRAPPERS.contains(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (CommandGuard.isEnvAssignment(a) || a.startsWith("-") || isPlainNumber(a) || a.indexOf('=') >= 0) {
                    continue;
                }
                GuardDecision inner = checkTeamOperatorSegment(argv.subList(i, argv.size()), depth + 1);
                if (inner != null) {
                    return inner;
                }
            }
            return GuardDecision.hardBlock(
                "团队共享主机上普通成员不允许执行目标不明确的包装命令（" + head + "），请由团队管理员操作");
        }
        if (NON_SHELL_INTERPRETERS.contains(head) || "eval".equals(head)
            || "source".equals(head) || ".".equals(head)) {
            return GuardDecision.hardBlock(
                "团队共享主机上仅团队管理员可直接运行脚本解释器（" + head
                    + "），防止绕过改密与主机接管护栏；请由团队管理员操作或发起团队审批");
        }
        if (SHELL_INTERPRETERS.contains(head)) {
            String inline = inlineScript(argv, head);
            if (inline == null || depth >= MAX_SCRIPT_DEPTH) {
                return GuardDecision.hardBlock(
                    "团队共享主机上仅团队管理员可执行内容不可静态检查的 shell 脚本（" + head + "），请由团队管理员操作");
            }
            GuardDecision innerDecision = decide(inline, depth + 1);
            if (innerDecision.hardBlocked()) {
                return innerDecision;
            }
            return checkTeamOperatorTakeover(inline, innerDecision);
        }
        if ("crontab".equals(head) || "at".equals(head)) {
            boolean listOnly = "crontab".equals(head) && argv.contains("-l")
                && !argv.contains("-e") && !argv.contains("-r");
            if (!listOnly) {
                return GuardDecision.hardBlock(
                    "团队共享主机上仅团队管理员可修改系统定时持久化任务（" + head + "），请由团队管理员操作");
            }
        }
        if ("xargs".equals(head)) {
            return GuardDecision.hardBlock(
                "团队共享主机上普通成员不允许通过 xargs 构造动态命令执行，请由团队管理员操作");
        }
        if ("find".equals(head)) {
            for (String a : argv) {
                String low = a.toLowerCase(Locale.ROOT);
                if (low.equals("-exec") || low.equals("-execdir") || low.equals("-ok")
                    || low.equals("-okdir") || FIND_DESTRUCTIVE_ARGS.contains(low)) {
                    return GuardDecision.hardBlock(
                        "团队共享主机上普通成员不允许使用 find " + a + " 执行任意命令或写文件，请由团队管理员操作");
                }
            }
        }
        if ("tar".equals(head) || "cpio".equals(head) || "rsync".equals(head)
            || "ssh".equals(head) || "scp".equals(head)) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                String opt = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
                if (EXECUTOR_OPTIONS.contains(opt)
                    || (("ssh".equals(head) || "scp".equals(head))
                        && (a.startsWith("ProxyCommand=") || a.startsWith("-oProxyCommand=")))
                    || ("tar".equals(head) && isTarExecOption(a, opt))) {
                    return GuardDecision.hardBlock(
                        "团队共享主机上普通成员不允许通过外部执行器参数（" + a + "）运行命令，请由团队管理员操作");
                }
            }
        }
        if ("awk".equals(head) || "gawk".equals(head) || "mawk".equals(head)) {
            for (String a : argv) {
                String low = a.toLowerCase(Locale.ROOT);
                if (low.contains("system(") || low.contains("print |") || low.contains("| \"")) {
                    return GuardDecision.hardBlock(
                        "团队共享主机上普通成员不允许通过 awk 调用外部命令，请由团队管理员操作");
                }
            }
        }
        if ("systemctl".equals(head)) {
            boolean lockoutVerb = false;
            for (String a : argv) {
                if (a.startsWith("-")) continue;
                String sub = base(a).replaceAll("\\.service$", "");
                if (LOCKOUT_VERBS.contains(sub) || "mask".equals(sub)) {
                    lockoutVerb = true;
                } else if (lockoutVerb && LOCKOUT_SERVICES.contains(sub)) {
                    return GuardDecision.hardBlock(
                        "团队共享主机上仅团队管理员可启停或修改 SSH 服务（" + all + "），以免导致全组失联");
                }
            }
        }
        if ("pkill".equals(head) || "killall".equals(head)) {
            for (String a : argv) {
                if (a.startsWith("-")) continue;
                if (LOCKOUT_SERVICES.contains(base(a))) {
                    return GuardDecision.hardBlock(
                        "团队共享主机上仅团队管理员可操作 SSH 进程（" + all + "），以免导致全组失联");
                }
            }
        }
        if ("sed".equals(head) || "awk".equals(head) || "gawk".equals(head)
            || "cp".equals(head) || "mv".equals(head) || "ln".equals(head)
            || "install".equals(head) || "rsync".equals(head) || "tee".equals(head)) {
            boolean writes = !"sed".equals(head) && !"awk".equals(head) && !"gawk".equals(head);
            if (!writes) {
                for (int i = 1; i < argv.size(); i++) {
                    String a = argv.get(i);
                    if (("sed".equals(head) && (a.equals("--in-place") || a.startsWith("--in-place=")
                            || (a.startsWith("-i") && !a.startsWith("--"))))
                        || (!"sed".equals(head) && "-i".equals(a) && i + 1 < argv.size()
                            && "inplace".equals(argv.get(i + 1)))) {
                        writes = true;
                        break;
                    }
                }
            }
            if (writes) {
                List<String> positional = new ArrayList<>();
                String targetDir = null;
                for (int i = 1; i < argv.size(); i++) {
                    String a = argv.get(i);
                    if (a.equals("--target-directory") && i + 1 < argv.size()) {
                        targetDir = argv.get(++i);
                        continue;
                    }
                    if (a.startsWith("--target-directory=")) {
                        targetDir = a.substring("--target-directory=".length());
                        continue;
                    }
                    if (!"rsync".equals(head) && a.equals("-t") && i + 1 < argv.size()) {
                        targetDir = argv.get(++i);
                        continue;
                    }
                    if (!"rsync".equals(head) && a.startsWith("-t") && a.length() > 2 && !a.startsWith("--")) {
                        targetDir = a.substring(2);
                        continue;
                    }
                    if (!a.startsWith("-")) {
                        positional.add(a);
                    }
                }
                List<String> targets = new ArrayList<>();
                if (targetDir != null) {
                    targets.add(targetDir);
                } else if ("cp".equals(head) || "ln".equals(head) || "install".equals(head) || "rsync".equals(head)) {
                    if (!positional.isEmpty()) {
                        targets.add(positional.get(positional.size() - 1));
                    }
                } else {
                    targets.addAll(positional);
                }
                for (String t : targets) {
                    if (isCredentialFile(t) || isTeamRestrictedSystemTarget(t)) {
                        return GuardDecision.hardBlock(
                            "团队共享主机上仅团队管理员可修改系统配置或认证目录（" + t + "），请由团队管理员操作");
                    }
                }
            }
        }
        return null;
    }

    private static boolean isTeamRestrictedSystemTarget(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String p = policyPath(raw);
        if (p.startsWith("~/")) p = "/root/" + p.substring(2);
        else if (p.equals("~")) p = "/root";
        return p.equals("/etc") || p.startsWith("/etc/")
            || p.equals("/root") || p.startsWith("/root/")
            || p.equals("/var/spool/cron") || p.startsWith("/var/spool/cron/")
            || p.equals("/var/spool/at") || p.startsWith("/var/spool/at/");
    }

    /**
     * tar 里「把活交给外部程序」的选项。
     *
     * <p>{@code -I} 与 {@code -F} 都允许连写（{@code -Izstd}），所以按前缀判；
     * {@code --checkpoint-action} 只有 {@code exec=} 这种动作才执行命令，
     * {@code echo=...} 之类只是打印，不该一并拦下。
     */
    private static boolean isTarExecOption(String arg, String optionName) {
        if (arg.startsWith("-I") || arg.startsWith("-F")) {
            return true;
        }
        if (optionName.equals("--use-compress-program") || optionName.equals("--info-script")) {
            return true;
        }
        return optionName.equals("--checkpoint-action") && arg.contains("exec=");
    }

    /** 块设备（/dev/sda 之类），写进去就是毁盘。 */
    private static boolean isDeviceFile(String raw) {
        if (raw == null || !raw.startsWith("/")) {
            return false;
        }
        String p = policyPath(raw);
        // /dev/null、/dev/stdout 这类不是块设备
        if (p.startsWith("/dev/null") || p.startsWith("/dev/stdout")
            || p.startsWith("/dev/stderr") || p.startsWith("/dev/zero")
            || p.startsWith("/dev/random") || p.startsWith("/dev/urandom")
            || p.startsWith("/dev/fd/") || p.startsWith("/dev/pts/")) {
            return false;
        }
        return p.startsWith(DEVICE_PREFIX);
    }

    /** 是否是系统关键路径（与 rm 的口径保持一致）。 */
    private static boolean isSystemPath(String raw) {
        if (raw == null || !raw.startsWith("/")) {
            return false;
        }
        String path = policyPath(raw);
        if (path.isEmpty() || path.startsWith("/*")) {
            return true;
        }
        if (SYSTEM_PATHS.contains(path)) {
            return true;
        }
        return SYSTEM_PATH_PREFIXES.stream().anyMatch(path::startsWith);
    }

    /**
     * 重定向落盘的目标判定。
     *
     * <p>覆盖式重定向（{@code >}）与追加（{@code >>}）都要看目标：
     * 目标在系统关键路径 → 硬拒；目标在日志目录 → 要求确认
     * （清日志用 rm 是部署常规，但用重定向截断更像是在抹痕迹）。
     */
    private static GuardDecision judgeRedirect(List<String> argv, String all) {
        GuardDecision result = null;
        for (String target : redirectTargets(argv)) {
            if (isCredentialFile(target)) {
                return GuardDecision.hardBlock(
                    "重定向的目标 '" + target + "' 是凭据 / 提权文件，不允许执行：" + all);
            }
            if (isDeviceFile(target)) {
                return GuardDecision.hardBlock(
                    "重定向的目标 '" + target + "' 是块设备，不允许执行：" + all);
            }
            if (target.replaceAll("/+$", "").startsWith("/proc/sysrq-trigger")) {
                return GuardDecision.hardBlock(
                    "重定向到 /proc/sysrq-trigger 会让机器当场重启，不允许执行：" + all);
            }
            if (isSystemPath(target)) {
                // 覆盖系统文件（/etc/hosts、配置）需要确认一次；不直接拒绝，
                // 因为「把新的 hosts / 配置写进去」正是部署在做的事。
                result = GuardDecision.dangerous(
                    "重定向的目标 '" + target + "' 落在系统关键路径，需要确认：" + all);
            }
            String t = target.replaceAll("/+$", "");
            if (t.startsWith("/var/log/") || t.equals("/var/log")) {
                result = GuardDecision.dangerous(
                    "覆盖日志文件 '" + target + "' 需要确认：" + all);
            }
        }
        return result;
    }

    /**
     * 取出重定向的目标路径（{@code >}、{@code >>}、{@code >file}、{@code >>file}）。
     *
     * <p>与 {@code CommandGuard.detectRedirection} 分工不同：那边在原始命令串上扫字符，
     * 只回答「有没有覆盖/追加写」；这里拿到的是已经切好的 token，要回答「写到了哪个路径」，
     * 才能判断是不是凭据文件、块设备或系统关键路径。
     */
    private static List<String> redirectTargets(List<String> argv) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("&>")) {
                // &> / &>> 复合重定向：左端是输出，右端同样是目标
                String t = a.substring(2);
                if (t.isEmpty()) {
                    // 运算符单独成词时，目标在下一个 token
                    t = nextToken(argv, i);
                }
                if (t != null && !t.isEmpty() && !t.startsWith("&")) {
                    out.add(t);
                }
                continue;
            }
            String target = null;
            if (a.equals(">") || a.equals(">>")) {
                target = nextToken(argv, i);
            } else if (a.startsWith(">>")) {
                target = redirectTargetOf(a.substring(2), argv, i);
            } else if (a.startsWith(">")) {
                target = redirectTargetOf(a.substring(1), argv, i);
            }
            // 2>&1 这类描述符复制不是落盘目标
            if (target != null && !target.startsWith("&") && !target.isEmpty()
                && !target.chars().allMatch(Character::isDigit)) {
                out.add(target);
            }
        }
        return out;
    }

    private static String nextToken(List<String> argv, int i) {
        return i + 1 < argv.size() ? argv.get(i + 1) : null;
    }

    /**
     * 解析重定向运算符后面那部分，得到真正的落盘目标。
     *
     * <p>shell 的重定向写法不止 {@code >file}：
     * <ul>
     *   <li>{@code >|file} —— 覆盖重定向（noclobber 的覆盖形式），目标是 file</li>
     *   <li>{@code >&file} —— stdout 与 stderr 一起重定向到 file</li>
     *   <li>{@code >&N} —— 复制到文件描述符 N，<b>不是</b>落盘，不能当目标</li>
     * </ul>
     *
     * <p>这几个写法过去都没被识别：{@code echo x >| /etc/passwd} 与
     * {@code echo x >& /etc/passwd} 的目标因此对判定不可见，凭据文件硬拒失效。
     * 判定串必须与真正执行的 shell 语法一致。
     */
    private static String redirectTargetOf(String rest, List<String> argv, int i) {
        if (rest.isEmpty()) {
            return nextToken(argv, i);
        }
        char first = rest.charAt(0);
        if (first == '|') {
            // >|file：运算符与文件名连写
            return rest.length() > 1 ? rest.substring(1) : nextToken(argv, i);
        }
        if (first == '&') {
            // >&file / >&N：>&N 是描述符复制，不是文件
            if (rest.length() == 1) {
                return nextToken(argv, i);
            }
            String tail = rest.substring(1);
            return tail.chars().allMatch(Character::isDigit) ? null : tail;
        }
        return rest;
    }

    /** 删库类 SQL：DROP / TRUNCATE / 不带 WHERE 的 DELETE / 清空实例。 */
    private static boolean looksLikeDbDestructive(String allNorm) {
        for (String k : DB_DESTRUCTIVE) {
            if (allNorm.contains(k)) {
                return true;
            }
        }
        return allNorm.contains("delete from") && !allNorm.contains(" where ");
    }

    private static GuardDecision judgeFirewall(String head, List<String> argv, String all) {
        if ("iptables".equals(head) || "ip6tables".equals(head)) {
            boolean list = false;
            for (String a : argv.subList(1, argv.size())) {
                if (a.equals("-L") || "--list".equals(a) || a.equals("-S")
                    || "--list-rules".equals(a)) {
                    list = true;
                }
            }
            for (String a : argv.subList(1, argv.size())) {
                if (a.equals("-F") || "--flush".equals(a)
                    || a.equals("-X") || "--delete-chain".equals(a)
                    || a.equals("-P") || "--policy".equals(a)
                    || a.equals("-D") || "--delete".equals(a)
                    || a.equals("-R") || "--replace".equals(a)) {
                    return GuardDecision.dangerous(
                        "清空 / 删除防火墙规则或修改默认策略需要确认：" + all);
                }
            }
            if (list) {
                return GuardDecision.readOnly();
            }
            return GuardDecision.normalWrite("部署模式：添加防火墙放行规则");
        }
        if ("ufw".equals(head)) {
            if (argv.size() > 1) {
                String sub = base(argv.get(1));
                if ("status".equals(sub)) {
                    return GuardDecision.readOnly();
                }
                if ("allow".equals(sub) || "limit".equals(sub)) {
                    return GuardDecision.normalWrite("部署模式：放行端口");
                }
                return GuardDecision.dangerous("修改 ufw 规则需要确认：" + all);
            }
            return GuardDecision.normalWrite("部署模式：查看 / 修改 ufw");
        }
        if ("firewall-cmd".equals(head)) {
            if (all.contains("--list") || all.contains("--state") || all.contains("--get-")) {
                return GuardDecision.readOnly();
            }
            if (all.contains("--add-port") || all.contains("--add-service")
                || all.contains("--reload")) {
                return GuardDecision.normalWrite("部署模式：放行端口");
            }
            return GuardDecision.dangerous("修改 firewalld 规则需要确认：" + all);
        }
        return null;
    }

    /** 取命令名：剥掉路径前缀、前导反斜杠，转小写。 */
    private static String base(String token) {
        if (token == null) {
            return "";
        }
        String t = token.trim().toLowerCase(Locale.ROOT);
        // \rm 这种「反斜杠开头的命令名」要还原成 rm，否则能绕开整条名单
        while (t.startsWith("\\")) {
            t = t.substring(1);
        }
        int slash = t.lastIndexOf('/');
        return slash >= 0 ? t.substring(slash + 1) : t;
    }
}
