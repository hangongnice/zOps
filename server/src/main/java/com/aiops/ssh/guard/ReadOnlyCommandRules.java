package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import static com.aiops.ssh.guard.GuardRuleCatalog.DMESG_CLEAR_ARGS;
import static com.aiops.ssh.guard.GuardRuleCatalog.SYSTEMCTL_HARMFUL_VERBS;
import static com.aiops.ssh.guard.GuardRuleCatalog.SYSTEMCTL_IRREVERSIBLE_VERBS;
import static com.aiops.ssh.guard.OutputArgumentRules.checkProgramExecutorArgs;
import static com.aiops.ssh.guard.OutputArgumentRules.checkWriteArgs;
import static com.aiops.ssh.guard.TextCommandRules.checkAwk;
import static com.aiops.ssh.guard.TextCommandRules.checkSed;

/** Read-only command catalog and restricted subcommand rules. */
final class ReadOnlyCommandRules {
    private ReadOnlyCommandRules() {}

    static class Rule {
        private final boolean unrestricted;
        private final Set<String> subcommands;
        private final String note;

        Rule(boolean unrestricted, Set<String> subcommands, String note) {
            this.unrestricted = unrestricted;
            this.subcommands = subcommands;
            this.note = note;
        }

        boolean isUnrestricted() {
            return unrestricted;
        }

        Set<String> getSubcommands() {
            return subcommands;
        }

        String getNote() {
            return note;
        }
    }

    static final Rule UNRESTRICTED = new Rule(true, null, "只读命令");

    static final java.util.Set<String> SED_PRINT_ONLY = java.util.Set.of("__SED_PRINT_ONLY__");

    static final java.util.Set<String> AWK_READ_ONLY = java.util.Set.of("__AWK_READ_ONLY__");

    static final java.util.Set<String> DMESG_VIEW_ONLY = java.util.Set.of("__DMESG_VIEW_ONLY__");

    static final java.util.Set<String> CRONTAB_LIST_ONLY = java.util.Set.of("__CRONTAB_LIST_ONLY__");

    static final java.util.Set<String> MOUNT_VIEW_ONLY = java.util.Set.of("__MOUNT_VIEW_ONLY__");

    static final java.util.Set<String> BRIDGE_VIEW_ONLY = java.util.Set.of("__BRIDGE_VIEW_ONLY__");

    static Rule onlySubcommands(String note, String... subs) {
        return new Rule(false, Set.of(subs), note);
    }

    // 收录标准：语法上就无法修改系统状态。find / curl 因此不整体收录而是按参数区分
    // （find 看 -delete/-exec，curl 屏蔽写盘参数）；wget 裸跑会存盘，直接不收录。
    static final Map<String, Rule> ALLOWED = buildAllowed();

    static Map<String, Rule> buildAllowed() {
        Map<String, Rule> m = new LinkedHashMap<>();

        for (String c : new String[]{
            "df", "free", "uptime", "uname", "who", "whoami", "id",
            "nproc", "lscpu", "lsblk", "stat", "vmstat", "iostat", "mpstat",
            "findmnt",
            "last", "w", "which", "du", "ls",
            "iotop", "sar", "sensors",
            "systemd-analyze", "journalctl-disk-usage",
            "echo", "printf", "true", "false", "seq", "expr"}) {
            m.put(c, UNRESTRICTED);
        }

        m.put("systemctl", onlySubcommands(
            "systemctl 只允许查询类子命令",
            "status", "is-active", "is-enabled", "is-failed",
            "list-units", "list-unit-files", "list-timers", "list-sockets", "list-jobs",
            "list-dependencies", "list-paths", "list-machines", "is-system-running",
            "show-environment", "show", "cat", "get-default"));
        // journalctl 的查询本来就不带子命令（journalctl -u nginx -n 50 是常态），
        // 真正会改状态的是 --vacuum-* / --rotate / --flush，这些已在 DENIED_ARGS 里。
        m.put("journalctl", UNRESTRICTED);

        // 系统包查询：只读本地包数据库，不改任何东西。
        // dpkg-query / apt-cache 本身没有写用法；apt 是前台命令，装/删/升级和查询共用
        // 同一个入口，所以只放行查询子命令 —— 未列出的（install/remove/purge/upgrade）
        // 会落到「修改类操作」，与放入白名单之前的表现一致。
        m.put("dpkg-query", UNRESTRICTED);
        m.put("apt-cache", UNRESTRICTED);
        m.put("apt", onlySubcommands("apt 只允许查询类子命令",
            "list", "show", "policy", "search", "depends", "rdepends"));

        m.put("kubectl", onlySubcommands(
            "kubectl 只允许查询类子命令",
            "get", "describe", "logs", "top", "version", "explain",
            "api-resources", "api-versions", "cluster-info", "config", "auth"));

        m.put("docker", onlySubcommands(
            "docker 只允许查询类子命令",
            "ps", "images", "inspect", "logs", "stats", "version", "info"));

        m.put("crictl", onlySubcommands(
            "crictl 只允许查询类子命令",
            "ps", "images", "inspect", "logs", "stats", "version", "info", "pods"));

        // 虚拟化 / 虚拟网络只放开「查询」：start/destroy/define/add-br/set 这些管理动作
        // 仍然按写操作走审批。之前整批命令不在白名单里，`virsh list` 这种纯查询会被
        // 判成「修改类操作」硬拒，巡检和排查里全是误拦。
        m.put("virsh", onlySubcommands("virsh 只允许查询类子命令",
            "list", "dominfo", "domstate", "domblkinfo", "domiflist", "domstats",
            "nodeinfo", "net-list", "net-info", "pool-list", "pool-info",
            "vol-list", "vol-info", "iface-list", "version", "capabilities",
            "hostname", "vcpuinfo", "vcpucount", "schedinfo", "dumpxml", "domid"));
        m.put("ovs-vsctl", onlySubcommands("ovs-vsctl 只允许查询类子命令",
            "show", "list-br", "list-ports", "list-ifaces", "get", "br-exists",
            "iface-to-br", "port-to-br", "version"));
        m.put("qemu-img", onlySubcommands("qemu-img 只允许查询类子命令",
            "info", "map", "measure"));
        // bridge 是两级语法：`bridge <对象> show`；set/add/del 会改网络配置
        m.put("bridge", new Rule(false, BRIDGE_VIEW_ONLY, "bridge 只允许 show 类查询"));

        for (String c : new String[]{
            "ps", "top", "htop", "netstat", "ss", "lsof",
            "ping", "tracepath", "traceroute", "dig", "nslookup", "host", "getent",
            "cat", "head", "tail", "more", "less", "grep", "egrep", "fgrep",
            "file", "wc", "sort", "uniq", "cut", "tr", "basename", "dirname",
            "diff", "cmp", "tac", "nl", "column", "od", "xxd",
            "strings", "md5sum", "sha256sum", "cksum", "readlink", "realpath"}) {
            m.put(c, UNRESTRICTED);
        }


        m.put("nginx", new Rule(false, java.util.Set.of("__NGINX_CHECK__"), "nginx 只允许 -t 配置检查"));
        m.put("apachectl", onlySubcommands("apachectl 只允许查询与配置检查", "configtest", "-t", "status"));
        m.put("httpd", onlySubcommands("httpd 只允许配置检查", "-t", "-S", "-M"));
        m.put("sshd", onlySubcommands("sshd 只允许配置检查", "-t", "-T"));
        m.put("visudo", onlySubcommands("visudo 只允许检查模式", "-c"));

        m.put("sed", new Rule(false, SED_PRINT_ONLY, "sed 只允许纯打印用法"));
        m.put("awk", new Rule(false, AWK_READ_ONLY, "awk 只允许只读用法"));
        // dmesg 默认就是看内核日志；只有 -C/-c 会清缓冲，单独判
        m.put("dmesg", new Rule(false, DMESG_VIEW_ONLY, "dmesg 只允许查看内核日志"));
        // crontab 只有 -l 是只读，-e/-r/装表都会改系统
        m.put("crontab", new Rule(false, CRONTAB_LIST_ONLY, "crontab 只允许 -l 列出"));
        // mount 裸跑或带查询参数是「看挂载表」，带设备/挂载点或 -o/-a/-B 才是改挂载
        m.put("mount", new Rule(false, MOUNT_VIEW_ONLY, "mount 只在列出挂载时算只读"));

        // 防火墙命令不在这里：读（list/status）和写（add/flush）共用一个可执行文件，
        // 统一归危险档会让「看端口暴露面」都做不了。改为按参数判，见 checkFirewall。
        m.put("iptables-save", UNRESTRICTED);
        m.put("ip6tables-save", UNRESTRICTED);

        m.put("curl", UNRESTRICTED);

        return Collections.unmodifiableMap(m);
    }

    /** 白名单命令的细化判定：子命令 → 外部执行器 → 写盘参数 → 受限子命令 → curl。 */
    static GuardDecision checkAllowedRule(String exe, List<String> argv, Rule rule) {
        GuardDecision readOnlySpecial = checkReadOnlySpecial(exe, argv, rule);
        if (readOnlySpecial != null) {
            return readOnlySpecial;
        }

        // 只读白名单命令带「把活交给外部程序」的参数 → 危险档。
        GuardDecision executor = checkProgramExecutorArgs(exe, argv);
        if (executor != null) {
            return executor;
        }

        // curl 的写盘、外泄和请求方法检查由同一个检测器按原顺序执行。
        if ("curl".equals(exe)) {
            return CurlExfilDetector.check(argv);
        }

        GuardDecision write = checkWriteArgs(exe, argv);
        if (write != null) {
            return write;
        }

        if (!rule.isUnrestricted()) {
            GuardDecision sub = checkRestrictedSubcommands(exe, argv, rule);
            if (sub != null) {
                return sub;
            }
        }

        return GuardDecision.allow();
    }

    /** 只读命令里的特殊子命令规则（nginx / sed / awk / dmesg / crontab / mount / bridge）。 */
    static GuardDecision checkReadOnlySpecial(String exe, List<String> argv, Rule rule) {
        if (rule.getSubcommands() != null && rule.getSubcommands().contains("__NGINX_CHECK__")) {
            for (int i = 1; i < argv.size(); i++) {
                String a = argv.get(i);
                if (!a.equals("-t") && !a.equals("-q") && !a.equals("-c")) {
                    return GuardDecision.dangerous(
                        "nginx 只允许 -t（配置语法检查）及其配套开关 -q/-c，不允许 '" + a
                            + "'（-s reload/stop 会改变服务状态）");
                }
            }
            if (!argv.contains("-t")) {
                return GuardDecision.dangerous("nginx 必须配合 -t 使用（仅做配置检查）");
            }
            return GuardDecision.allow();
        }
        if (SED_PRINT_ONLY.equals(rule.getSubcommands())) {
            return checkSed(argv);
        }
        if (AWK_READ_ONLY.equals(rule.getSubcommands())) {
            return checkAwk(argv);
        }
        if (DMESG_VIEW_ONLY.equals(rule.getSubcommands())) {
            return checkDmesg(argv);
        }
        if (CRONTAB_LIST_ONLY.equals(rule.getSubcommands())) {
            return checkCrontab(argv);
        }
        if (MOUNT_VIEW_ONLY.equals(rule.getSubcommands())) {
            return checkMount(argv);
        }
        if (BRIDGE_VIEW_ONLY.equals(rule.getSubcommands())) {
            return checkBridge(argv);
        }
        return null;
    }

    /**
     * 受限命令（systemctl / docker / kubectl 等）的子命令审查。
     *
     * <p>必须扫描整条命令，不能只看 argv[1]：例如 {@code systemctl -q stop nginx}
     * 的 argv[1] 是 "-q"，只查首个参数会跳过子命令校验，将其误判为只读。
     * 判定规则：
     * <ul>
     *   <li>出现 systemctl 的不可逆动词（reboot / poweroff…）→ 危险档</li>
     *   <li>任意位置出现允许的只读子命令 → 放行（继续后面的参数判定）</li>
     *   <li>只有开关、没有任何子命令（--version / --failed）→ 放行</li>
     *   <li>其余（含选项后面的写子命令）→ 普通写，需要确认</li>
     * </ul>
     */
    static GuardDecision checkRestrictedSubcommands(String exe, List<String> argv, Rule rule) {
        boolean sawAllowed = false;
        boolean onlyOptions = true;
        boolean kubectlConfig = false;
        boolean kubectlConfigRead = false;
        boolean kubectlAuth = false;
        boolean kubectlAuthRead = false;

        for (int i = 1; i < argv.size(); i++) {
            String token = argv.get(i);
            String name = token.contains("=") ? token.substring(0, token.indexOf('=')) : token;

            if (!token.startsWith("-")) {
                onlyOptions = false;
            }
            if ("systemctl".equals(exe)
                && SYSTEMCTL_IRREVERSIBLE_VERBS.contains(token.toLowerCase(Locale.ROOT))) {
                return GuardDecision.dangerous(
                    "systemctl 的 " + token + " 会让机器停机或失去控制，任何模式下都需要你确认");
            }
            if ("systemctl".equals(exe)
                && SYSTEMCTL_HARMFUL_VERBS.contains(token.toLowerCase(Locale.ROOT))) {
                return GuardDecision.dangerous(
                    "systemctl " + token + " 会让服务再也起不来（要 unmask 才能恢复），任何模式下都需要你确认");
            }
            if (rule.getSubcommands().contains(token) || rule.getSubcommands().contains(name)) {
                sawAllowed = true;
            }
            if ("kubectl".equals(exe)) {
                if ("config".equals(token)) {
                    kubectlConfig = true;
                }
                if ("view".equals(token) || "get-contexts".equals(token)
                    || "current-context".equals(token)) {
                    kubectlConfigRead = true;
                }
                if ("auth".equals(token)) {
                    kubectlAuth = true;
                }
                if ("can-i".equals(token) || "whoami".equals(token)) {
                    kubectlAuthRead = true;
                }
            }
        }

        // kubectl config 既读又写：只有 view / get-contexts / current-context 算只读。
        if (kubectlConfig && !kubectlConfigRead) {
            return GuardDecision.normalWrite(
                "kubectl config 只有 view / get-contexts / current-context 是只读用法，"
                    + "set-context / delete-context 等会改本机 kubeconfig");
        }

        // kubectl auth 同样既读又写：can-i / whoami 是查询权限，而 reconcile 会改写
        // 集群的 RBAC 规则（Role / RoleBinding / ClusterRole / ClusterRoleBinding）。
        // 这里只判到「非只读」即可 —— kubectl 属于受保护组件，check() 会据此把它
        // 升级为硬禁止。若误判成只读，则连受保护组件那道闸也会被跳过
        // （check() 里那道检查只在 builtin 非只读时才执行）。
        if (kubectlAuth && !kubectlAuthRead) {
            return GuardDecision.dangerous(
                "kubectl auth 只有 can-i / whoami 是只读查询，"
                    + "reconcile 会改写集群的 RBAC 规则");
        }

        if (sawAllowed || onlyOptions) {
            return null;
        }
        return GuardDecision.normalWrite(
            rule.getNote() + "：允许的子命令是 " + String.join(" ", rule.getSubcommands())
                + "；这条命令里没有可识别的只读子命令，按修改类操作处理");
    }

    /** dmesg：看日志放行，清缓冲属于不可逆写。 */
    static GuardDecision checkDmesg(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            if (DMESG_CLEAR_ARGS.contains(argv.get(i))) {
                return GuardDecision.dangerous(
                    "dmesg 的参数 '" + argv.get(i) + "' 会清空内核日志缓冲，属于不可逆操作");
            }
        }
        return GuardDecision.allow();
    }

    /** crontab：只有 {@code -l}（列出）是只读，其余都会改计划任务。 */
    /** mount 裸跑或带查询参数是「看挂载表」，带设备/挂载点或 -o/-a/-B 才是改挂载。 */
    static GuardDecision checkMount(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.equals("-o") || a.startsWith("-o") || a.equals("-a") || a.equals("--all")
                || a.equals("-B") || a.equals("--bind") || a.equals("-M") || a.equals("--move")
                || a.equals("-r") || a.equals("--read-only") || a.equals("-w") || a.equals("--rw")) {
                return GuardDecision.normalWrite(
                    "mount 的参数 '" + a + "' 会改变挂载状态");
            }
            if (!a.startsWith("-")) {
                // 出现设备名或挂载点：这是一次真实挂载
                return GuardDecision.normalWrite("mount 带了设备或挂载点参数，会改变挂载状态");
            }
        }
        return GuardDecision.allow();
    }

    /**
     * {@code bridge} 是两级语法：{@code bridge <对象> <动作>}。
     *
     * <p>只有 {@code bridge link show} / {@code bridge fdb show} 这类查询是只读；
     * {@code bridge link set dev eth0 ...} 会改网络配置，必须走审批。
     * 之前按单级子命令判定会误把 set/add 也当查询，所以这里单独按第二个词判断。
     */
    static GuardDecision checkBridge(List<String> argv) {
        List<String> rest = new ArrayList<>();
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("-")) {
                continue; // -j / -p / -c / -n 等输出格式开关
            }
            rest.add(a);
        }
        if (rest.size() >= 2 && "show".equals(rest.get(1))) {
            return GuardDecision.allow();
        }
        return GuardDecision.normalWrite(
            "bridge 只放行「对象 + show」的查询；set/add/del 会修改网络配置");
    }

    static GuardDecision checkCrontab(List<String> argv) {
        boolean list = false;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.equals("-u") || a.equals("--user")) {
                i++;                       // 跳过用户名，它只是限定作用对象
                continue;
            }
            if (a.equals("-l") || a.equals("--list")) {
                list = true;
                continue;
            }
            return GuardDecision.normalWrite(
                "crontab 的参数 '" + a + "' 会修改计划任务，属于修改类操作");
        }
        if (!list) {
            return GuardDecision.normalWrite("crontab 不带 -l 时属于修改类操作");
        }
        return GuardDecision.allow();
    }
}
