package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import static com.aiops.ssh.guard.GuardRuleCatalog.ETHTOOL_READ_OPTS;
import static com.aiops.ssh.guard.GuardRuleCatalog.ETHTOOL_WRITE_OPTS;
import static com.aiops.ssh.guard.GuardRuleCatalog.FIREWALL_CMD_WRITE_PREFIXES;
import static com.aiops.ssh.guard.GuardRuleCatalog.IPTABLES_WRITE_ARGS;
import static com.aiops.ssh.guard.GuardRuleCatalog.IP_READ_SUBS;
import static com.aiops.ssh.guard.GuardRuleCatalog.IP_READ_VERBS;
import static com.aiops.ssh.guard.GuardRuleCatalog.IP_WRITE_VERBS;
import static com.aiops.ssh.guard.ReadOnlyCommandRules.ALLOWED;

/** NetworkCommand checks. */
final class NetworkCommandRules {
    private NetworkCommandRules() {}

    /** hostname 带主机名或 -F/-b 时会修改系统，只有明确的查询形式只读。 */
    static GuardDecision checkHostname(List<String> argv) {
        Set<String> queryOptions = Set.of(
            "--alias", "--domain", "--fqdn", "--long", "--ip-address",
            "--all-ip-addresses", "--short", "--yp", "--nis", "--all-fqdns",
            "--help", "--version", "--verbose");
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (queryOptions.contains(arg) || arg.matches("-[adfiIsyAhVv]+")) {
                continue;
            }
            if ("--".equals(arg) && i == argv.size() - 1) {
                continue;
            }
            return GuardDecision.normalWrite("hostname 的设置主机名、读取文件或启动初始化用法会修改系统");
        }
        return GuardDecision.allow();
    }

    /** 找到真正的子命令；只跳过已知全局选项，避免把选项值当成查询动词。 */
    static int queryCommandIndex(List<String> args, Set<String> flags,
                                         Set<String> valueOptions) {
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (!arg.startsWith("-")) {
                return i;
            }
            if (flags.contains(arg)) {
                continue;
            }
            String option = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
            if (valueOptions.contains(option)) {
                if (arg.contains("=")) {
                    continue;
                }
                if (++i >= args.size()) {
                    return -1;
                }
                continue;
            }
            boolean gluedValue = valueOptions.stream()
                .anyMatch(v -> v.length() == 2 && arg.startsWith(v) && arg.length() > 2);
            if (!gluedValue) {
                return -1;
            }
        }
        return -1;
    }

    static GuardDecision checkVirsh(List<String> argv) {
        List<String> args = argv.subList(1, argv.size());
        if (args.stream().anyMatch(a -> a.contains(";"))) {
            return GuardDecision.normalWrite("virsh 的多命令文本不能作为只读查询执行");
        }
        Set<String> flags = Set.of("-q", "--quiet", "-r", "--readonly", "-t", "--timing",
            "--no-aliases");
        Set<String> values = Set.of("-c", "--connect", "-d", "--debug");
        int index = queryCommandIndex(args, flags, values);
        if (index < 0) {
            if (args.size() == 1 && Set.of("-h", "--help", "-v", "-V", "--version").contains(args.get(0))) {
                return GuardDecision.allow();
            }
            return GuardDecision.normalWrite("virsh 没有可确认的只读子命令");
        }
        String command = args.get(index);
        if (!ALLOWED.get("virsh").getSubcommands().contains(command)) {
            return GuardDecision.normalWrite("virsh " + command + " 不属于只读查询");
        }
        if ("schedinfo".equals(command)) {
            // schedinfo 既能查询，也支持 --set/--weight/--cap 修改调度参数。
            for (int i = index + 1; i < args.size(); i++) {
                String arg = args.get(i);
                if (Set.of("--live", "--config", "--current").contains(arg) || !arg.startsWith("-")) {
                    continue;
                }
                if ("--domain".equals(arg) && i + 1 < args.size()) {
                    i++;
                    continue;
                }
                if (arg.startsWith("--domain=")) {
                    continue;
                }
                return GuardDecision.normalWrite("virsh schedinfo 的设置参数会修改虚拟机调度配置");
            }
        }
        return GuardDecision.allow();
    }

    static GuardDecision checkOvsVsctl(List<String> argv) {
        Set<String> flags = Set.of("--no-wait", "--retry", "--dry-run", "--oneline", "--bare",
            "--no-headings", "--pretty", "--if-exists", "--if-not-exists");
        Set<String> values = Set.of("-t", "--timeout", "--db", "--format", "--data", "--columns", "--id",
            "-p", "--private-key", "-c", "--certificate", "-C", "--ca-cert");
        int start = 1;
        // ovs-vsctl 用 -- 连接多个事务内子命令，必须逐个验证而不能只找任意查询动词。
        for (int end = 1; end <= argv.size(); end++) {
            if (end != argv.size() && !"--".equals(argv.get(end))) {
                continue;
            }
            List<String> part = argv.subList(start, end);
            start = end + 1;
            if (part.isEmpty()) {
                continue;
            }
            int index = queryCommandIndex(part, flags, values);
            if (index < 0) {
                if (part.size() == 1 && Set.of("-h", "--help", "-V", "--version").contains(part.get(0))) {
                    continue;
                }
                // -- 前可以只有全局选项；用一个查询哨兵确认这些选项确实可识别。
                List<String> optionsOnly = new ArrayList<>(part);
                optionsOnly.add("show");
                if (queryCommandIndex(optionsOnly, flags, values) == part.size()) {
                    continue;
                }
                return GuardDecision.normalWrite("ovs-vsctl 的选项或子命令无法确认为只读");
            }
            if (!ALLOWED.get("ovs-vsctl").getSubcommands().contains(part.get(index))) {
                return GuardDecision.normalWrite("ovs-vsctl " + part.get(index) + " 会修改虚拟网络配置");
            }
        }
        return GuardDecision.allow();
    }

    /**
     * 防火墙命令：只放行查询形态，其余维持危险档。
     *
     * <p>这几个命令原本整体在危险名单里，结果连「看看端口暴露面」都做不了
     * （`nft list ruleset`、`iptables -L` 全被硬拒）。但整条降成只读又会放过
     * `iptables -F`（清空规则）。所以按参数分开：明确是查询才放行，
     * 其余仍然「任何模式下都需要人确认」，不比改动前宽松。
     */
    static GuardDecision checkFirewall(String exe, List<String> argv) {
        boolean query = false;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if ("iptables".equals(exe) || "ip6tables".equals(exe)) {
                if (IPTABLES_WRITE_ARGS.contains(a)) {
                    return GuardDecision.dangerous(exe + " " + a + " 会修改防火墙规则");
                }
                if ("-L".equals(a) || "--list".equals(a) || "-S".equals(a) || "--list-rules".equals(a)) {
                    query = true;
                }
            } else if ("firewall-cmd".equals(exe)) {
                if (FIREWALL_CMD_WRITE_PREFIXES.stream().anyMatch(a::startsWith)) {
                    return GuardDecision.dangerous(exe + " " + a + " 会修改防火墙规则");
                }
                if (a.startsWith("--list-") || a.startsWith("--get-") || a.startsWith("--query-")
                    || "--state".equals(a)) {
                    query = true;
                }
            }
        }
        if ("nft".equals(exe)) {
            // nft 的查询写法固定是 `nft list <对象>`
            query = argv.size() > 1 && "list".equals(argv.get(1));
        } else if ("ufw".equals(exe)) {
            query = argv.size() > 1 && ("status".equals(argv.get(1)) || "show".equals(argv.get(1)));
        }
        return query ? GuardDecision.allow()
            : GuardDecision.dangerous(exe + " 只在查询规则时算只读，当前写法会改防火墙");
    }

    /** ss -K 会强制关闭匹配的连接 —— 改状态，不是只读。 */
    static GuardDecision checkSs(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if ("--kill".equals(a) || (a.startsWith("-K") && !a.startsWith("--"))) {
                return GuardDecision.normalWrite(
                    "ss -K 会强制关闭匹配的连接，不属于只读操作");
            }
        }
        return GuardDecision.allow();
    }

    /**
     * ip 的读写是同一可执行文件：只读子命令（addr/route/link/neigh 的 show 类动词）放行，
     * 任何写动词或 netns exec / -batch 一律审批。
     */
    static GuardDecision checkIp(List<String> argv) {
        for (String a : argv) {
            String opt = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            if ("-b".equals(opt) || "-batch".equals(opt)) {
                return GuardDecision.dangerous(
                    "ip 的 -batch 会从文件读取并执行命令，内容无法静态判定");
            }
        }

        String sub = firstNonOption(argv, 1);
        if (sub == null) {
            return GuardDecision.allow();
        }
        if (!IP_READ_SUBS.contains(sub)) {
            return GuardDecision.dangerous(
                "ip " + sub + " 可能修改网络状态，需要你确认");
        }

        int idx = argv.indexOf(sub);
        for (int i = idx + 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (a.startsWith("-")) {
                continue;
            }
            if (IP_READ_VERBS.contains(a)) {
                return GuardDecision.allow();
            }
            if (IP_WRITE_VERBS.contains(a)) {
                return GuardDecision.dangerous(
                    "ip " + sub + " " + a + " 会修改网络状态，需要你确认");
            }
        }
        // `ip addr` / `ip route` / `ip link` 不带动词时等同 show
        return GuardDecision.allow();
    }

    /** ifconfig 无参数或只跟一个接口名是查看；再多的参数就是改配置。 */
    static GuardDecision checkIfconfig(List<String> argv) {
        int positional = 0;
        for (int i = 1; i < argv.size(); i++) {
            if (!argv.get(i).startsWith("-")) {
                positional++;
            }
        }
        if (positional <= 1) {
            return GuardDecision.allow();
        }
        return GuardDecision.dangerous(
            "ifconfig 带网络参数时会修改接口配置，需要你确认");
    }

    /** ethtool 的 -s/-E/-K 等会改网卡；未知参数按写处理，避免漏网。 */
    static GuardDecision checkEthtool(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (!a.startsWith("-")) {
                continue;
            }
            String opt = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            if (ETHTOOL_WRITE_OPTS.contains(opt)) {
                return GuardDecision.dangerous(
                    "ethtool 的 " + opt + " 会修改网卡配置，需要你确认");
            }
            if (!ETHTOOL_READ_OPTS.contains(opt) && !opt.startsWith("--show-")) {
                return GuardDecision.dangerous(
                    "ethtool 的参数 " + opt + " 无法确认是只读，需要你确认");
            }
        }
        return GuardDecision.allow();
    }

    /** date 只有无参、+格式、-u、-d/--date 是查看；裸参数和 -s/--set 都是改系统时间。 */
    static GuardDecision checkDate(List<String> argv) {
        boolean nextIsValue = false;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            String opt = a.contains("=") ? a.substring(0, a.indexOf('=')) : a;

            // 短选项可能粘连取值：`date -s2020-01-01` 与 `date -s 2020-01-01` 等价，
            // 只匹配精确的 "-s" 会把粘连写法当成普通开关放行。
            if ("-s".equals(opt) || "--set".equals(opt)
                || (opt.startsWith("-s") && !opt.startsWith("--"))
                || "-f".equals(opt) || "--file".equals(opt)
                || (opt.startsWith("-f") && !opt.startsWith("--"))) {
                return GuardDecision.dangerous(
                    "date 的 " + opt + " 会修改系统时间，需要你确认");
            }
            if (nextIsValue) {
                nextIsValue = false;
                continue;
            }
            if ("-d".equals(a) || "--date".equals(a)
                || "-r".equals(a) || "--reference".equals(a)) {
                nextIsValue = true;
                continue;
            }
            if (a.startsWith("-") || a.startsWith("+")) {
                continue;
            }
            return GuardDecision.dangerous(
                "date 的裸参数 '" + a + "' 会被用来设置系统时间，需要你确认");
        }
        return GuardDecision.allow();
    }

    static GuardDecision checkHostnamectl(List<String> argv) {
        String sub = firstNonOption(argv, 1);
        if (sub == null || "status".equals(sub) || "show".equals(sub)
            || "hostname".equals(sub) || "icon-name".equals(sub)) {
            return GuardDecision.allow();
        }
        return GuardDecision.dangerous(
            "hostnamectl " + sub + " 会修改主机信息，需要你确认");
    }

    static GuardDecision checkTimedatectl(List<String> argv) {
        String sub = firstNonOption(argv, 1);
        if (sub == null || "status".equals(sub) || "show".equals(sub)
            || "list-timezones".equals(sub) || "timesync-status".equals(sub)
            || "show-timesync".equals(sub)) {
            return GuardDecision.allow();
        }
        return GuardDecision.dangerous(
            "timedatectl " + sub + " 会修改时间或时区，需要你确认");
    }

    static String firstNonOption(List<String> argv, int from) {
        for (int i = from; i < argv.size(); i++) {
            String a = argv.get(i);
            if (!a.startsWith("-")) {
                return a;
            }
        }
        return null;
    }
}
