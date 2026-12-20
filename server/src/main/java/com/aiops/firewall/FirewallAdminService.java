package com.aiops.firewall;

import com.aiops.managed.ManagedExecutor;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 主机防火墙的读写。
 *
 * <p>只做两件写入：加一条带 {@code aiops-managed} 注释的 INPUT 规则、删掉带同样标记的规则。
 * 系统原有的规则一律只读——SSH 放行、回环、Docker 链都在里面，误删一条就能把机器锁在门外，
 * 而平台正是靠 SSH 干活。清空、改策略、关防火墙都不提供。
 *
 * <p>命令由服务端拼装，参数逐个校验后再进来，不经过模型，也不拼用户原文；
 * 与指标采集同一条理由：护栏针对的是"人/模型让它执行什么"，这里执行的是平台自己写的命令。
 */
@Service
public class FirewallAdminService {
    private static final Logger log = LoggerFactory.getLogger(FirewallAdminService.class);

    /** 平台添加的规则统一带这个注释，删除时按它判定归属。 */
    static final String MANAGED_COMMENT = "aiops-managed";

    private static final int SSH_TIMEOUT_SECONDS = 30;

    /**
     * 一次连读取齐：可用工具、ufw 状态、INPUT 规则、禁 ping、Docker。
     * 每台主机一次建连，比逐项连五次快得多，也少五次握手失败的机会。
     */
    static final String PROBE_COMMAND = String.join("; ",
        "echo @@TOOLS", "command -v ufw 2>/dev/null || true",
        "command -v iptables 2>/dev/null || true",
        "command -v docker 2>/dev/null || true",
        "echo @@UFW", "ufw status 2>/dev/null || true",
        "echo @@INPUT", "if command -v iptables >/dev/null; then iptables -S INPUT || exit 1; fi",
        "echo @@NAT_PRE", "if command -v iptables >/dev/null; then iptables -t nat -S PREROUTING || exit 1; fi",
        "echo @@NAT_POST", "if command -v iptables >/dev/null; then iptables -t nat -S POSTROUTING || exit 1; fi",
        "echo @@FWD", "cat /proc/sys/net/ipv4/ip_forward 2>/dev/null || echo unknown",
        "echo @@DUSER", "iptables -S DOCKER-USER 2>/dev/null || true",
        "echo @@DPORTS", "docker ps --format '{{.Names}}|{{.Ports}}' 2>/dev/null || true",
        "echo @@ICMP", "cat /proc/sys/net/ipv4/icmp_echo_ignore_all 2>/dev/null || echo unknown", "echo @@END");

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    private final ManagedExecutor managed;

    public FirewallAdminService(HostService hostService, SshExecutor ssh,
                                SshReadGate gate, AuditQueryService audit,
                                ManagedExecutor managed) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.managed = managed;
    }

    public FirewallModels.State state(Long hostId, String operator) {
        Host h = require(hostId, operator);
        String raw = run(h, PROBE_COMMAND, "读取防火墙规则", operator);
        if (!raw.stripTrailing().endsWith("\n@@END")) throw new BizException(502, "未取得完整防火墙状态，请刷新核对");
        return parse(h, raw);
    }

    public FirewallModels.State addRule(Long hostId, String operator, String action,
                                        String protocol, Integer port, String source) {
        Host h = require(hostId, operator);
        managed.assertHostWritable(h, operator);
        String act = switch (norm(action)) {
            case "accept", "allow", "allow_in" -> "ACCEPT";
            case "drop", "deny", "block" -> "DROP";
            default -> throw new BizException(400, "动作只能是允许或拒绝");
        };
        String proto = switch (norm(protocol)) {
            case "", "tcp" -> "tcp";
            case "udp" -> "udp";
            default -> throw new BizException(400, "协议只支持 tcp 或 udp");
        };
        if (port == null || port < 1 || port > 65535) {
            throw new BizException(400, "端口必须在 1~65535 之间");
        }
        if (act.equals("DROP") && proto.equals("tcp") && port.equals(h.getPort() == null ? 22 : h.getPort()))
            throw new BizException(400, "该端口用于当前 SSH 管理连接，不能直接阻断");
        String src = source == null ? "" : source.trim();
        if (!src.isEmpty() && !validAddress(src, true)) {
            throw new BizException(400, "来源只能是空、IPv4 地址或 CIDR，例如 10.0.0.0/8");
        }
        FirewallModels.State before = state(hostId, operator);
        if (!"iptables".equals(before.engine()) && !"ufw".equals(before.engine())) {
            throw new BizException(400, "这台主机没有可用的 iptables，暂不支持从平台改规则");
        }
        if (before.ufwActive()) {
            throw new BizException(400,
                "这台主机启用了 ufw，直接改 iptables 会被 ufw 覆盖。请先在主机上关闭 ufw 再用平台管理");
        }
        StringBuilder cmd = new StringBuilder("iptables -I INPUT 1 -p ").append(proto)
            .append(" --dport ").append(port);
        if (!src.isEmpty()) {
            cmd.append(" -s ").append(src);
        }
        cmd.append(" -m comment --comment ").append(MANAGED_COMMENT).append(" -j ").append(act);
        run(h, cmd.toString(), "新增防火墙规则", operator);
        log.info("防火墙规则已新增 host={} by={} {} {}", hostId, operator, proto + "/" + port, act);
        return state(hostId, operator);
    }

    public FirewallModels.State deleteRule(Long hostId, String operator, int num, String revision, String spec) {
        Host h = require(hostId, operator);
        managed.assertHostWritable(h, operator);
        FirewallModels.State before = state(hostId, operator);
        requireRevision(before, revision);
        FirewallModels.Rule target = before.rules().stream()
            .filter(r -> r.num() == num && r.spec().equals(spec))
            .findFirst()
            .orElseThrow(() -> new BizException(409, "确认的规则已变化，请刷新后再试"));
        if (!target.managed()) {
            throw new BizException(403,
                "系统自带的规则不允许从平台删除（平台只删自己加了 aiops-managed 标记的规则）");
        }
        // 按规则原文删，不按序号：序号在两次读取之间可能已经变了
        run(h, "iptables -D INPUT " + safeSpec(target.spec()), "删除防火墙规则", operator);
        log.info("防火墙规则已删除 host={} by={} num={}", hostId, operator, num);
        FirewallModels.State after = state(hostId, operator);
        long previousCount = before.rules().stream().filter(r -> r.spec().equals(spec)).count();
        if (after.rules().stream().filter(r -> r.spec().equals(spec)).count() != previousCount - 1)
            throw new BizException(409, "无法确认该规则已删除，请刷新核对");
        return after;
    }

    private static void requireRevision(FirewallModels.State current, String expected) {
        if (current.ufwActive() || !current.available()) throw new BizException(409, "防火墙当前不可写，请刷新核对");
        if (!current.revision().equals(expected)) throw new BizException(409, "防火墙规则已变化，请刷新后重新确认");
    }

    public FirewallModels.State setIcmp(Long hostId, String operator, boolean enabled) {
        Host h = require(hostId, operator);
        managed.assertHostWritable(h, operator);
        run(h, "sysctl -w net.ipv4.icmp_echo_ignore_all=" + (enabled ? "0" : "1"),
            enabled ? "允许 ping" : "禁 ping", operator);
        return state(hostId, operator);
    }

    private Host require(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        return h;
    }

    /** 包内可见：单测直接喂 ip 输出验证解析。 */
    FirewallModels.State parse(Host h, String raw) {
        String tools = section(raw, "@@TOOLS", "@@UFW");
        String ufw = section(raw, "@@UFW", "@@INPUT");
        String input = section(raw, "@@INPUT", "@@NAT_PRE");
        String natPre = section(raw, "@@NAT_PRE", "@@NAT_POST");
        String natPost = section(raw, "@@NAT_POST", "@@FWD");
        String duser = section(raw, "@@DUSER", "@@DPORTS");
        String dports = section(raw, "@@DPORTS", "@@ICMP").trim();
        String fwd = section(raw, "@@FWD", "@@DUSER").trim();
        String icmp = section(raw, "@@ICMP", "@@END").trim();

        boolean hasIptables = tools.contains("iptables");
        boolean ufwActive = ufw.contains("Status: active");
        String engine = hasIptables ? "iptables" : (ufwActive ? "ufw" : "none");

        String policy = "";
        List<FirewallModels.Rule> rules = new ArrayList<>();
        int num = 0;
        for (String line : input.split("\n")) {
            String s = line.trim();
            if (s.startsWith("-P INPUT")) {
                policy = s.replace("-P INPUT", "").trim();
                continue;
            }
            if (!s.startsWith("-A INPUT")) {
                continue;
            }
            num++;
            String spec = s.substring("-A INPUT".length()).trim();
            rules.add(toRule(num, spec));
        }

        String note = "";
        if (ufwActive) {
            note = "主机启用了 ufw：规则以 ufw 为准，平台只展示 iptables 视图，改规则请在主机上操作";
        } else if (!hasIptables) {
            note = "未检测到 iptables，无法通过平台管理该主机的防火墙";
        }
        List<String> dockerUserRules = new ArrayList<>();
        for (String line : duser.split("\\n")) {
            String t = line.trim();
            if (t.startsWith("-A DOCKER-USER")) {
                dockerUserRules.add(t);
            }
        }
        List<String> publishedPorts = new ArrayList<>();
        for (String line : dports.split("\\n")) {
            String t = line.trim();
            if (!t.isEmpty() && t.contains("|")) {
                publishedPorts.add(t.replace("|", "  "));
            }
        }
        return new FirewallModels.State(h.getId(), h.getName(), engine, hasIptables,
            policy, rules, parseForwards(natPre, natPost), "1".equals(fwd),
            "1".equals(icmp), tools.contains("docker"), ufwActive, note,
            dockerUserRules, publishedPorts, revision(h.getId() + "\n" + input + "\n" + natPre + "\n" + natPost));
    }

    private static String revision(String snapshot) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 解析平台加的端口转发：PREROUTING 里的 DNAT 规则 + 对应的 POSTROUTING MASQUERADE。
     * 只认带 aiops-fwd 标记的，别的 NAT 规则（Docker、系统自建）不碰也不显示。
     */
    private List<FirewallModels.Forward> parseForwards(String natPre, String natPost) {
        List<FirewallModels.Forward> out = new ArrayList<>();
        for (String line : natPre.split("\n")) {
            String s = line.trim();
            if (!s.startsWith("-A PREROUTING") || !s.contains("aiops-fwd") || !s.contains("DNAT")) {
                continue;
            }
            String proto = token(s, "-p");
            String srcPort = token(s, "--dport");
            String target = token(s, "--to-destination");
            int src = parseInt(srcPort);
            int idx = target.lastIndexOf(':');
            if (src <= 0 || idx <= 0) {
                continue;
            }
            String destIp = target.substring(0, idx);
            int destPort = parseInt(target.substring(idx + 1));
            if (destPort <= 0) {
                continue;
            }
            String postSpec = "";
            for (String p : natPost.split("\n")) {
                String ps = p.trim();
                if (ps.startsWith("-A POSTROUTING") && ps.contains("aiops-fwd")
                    && proto.equals(token(ps, "-p"))
                    && destIp.equals(stripMask(token(ps, "-d")))
                    && String.valueOf(destPort).equals(token(ps, "--dport"))) {
                    postSpec = ps.substring("-A POSTROUTING".length()).trim();
                    break;
                }
            }
            out.add(new FirewallModels.Forward(src, proto, destIp, destPort,
                s.substring("-A PREROUTING".length()).trim(), postSpec));
        }
        return out;
    }

    public FirewallModels.State addForward(Long hostId, String operator, String protocol,
                                           Integer srcPort, String destIp, Integer destPort) {
        Host h = require(hostId, operator);
        managed.assertHostWritable(h, operator);
        String proto = switch (norm(protocol)) {
            case "", "tcp" -> "tcp";
            case "udp" -> "udp";
            default -> throw new BizException(400, "协议只支持 tcp 或 udp");
        };
        if (srcPort == null || srcPort < 1 || srcPort > 65535) {
            throw new BizException(400, "源端口必须在 1~65535 之间");
        }
        if (destPort == null || destPort < 1 || destPort > 65535) {
            throw new BizException(400, "目标端口必须在 1~65535 之间");
        }
        if (proto.equals("tcp") && srcPort.equals(h.getPort() == null ? 22 : h.getPort()))
            throw new BizException(400, "不能转发当前 SSH 管理端口");
        String ip = destIp == null ? "" : destIp.trim();
        if (!validAddress(ip, false)) {
            throw new BizException(400, "目标地址要填 IPv4，例如 192.168.1.10");
        }
        FirewallModels.State before = state(hostId, operator);
        if (before.ufwActive()) {
            throw new BizException(400, "这台主机启用了 ufw，NAT 规则会被覆盖，请先在主机上关闭 ufw");
        }
        String dnat = "iptables -t nat -A PREROUTING -p " + proto + " --dport " + srcPort
            + " -m comment --comment aiops-fwd -j DNAT --to-destination " + ip + ":" + destPort;
        String snat = "iptables -t nat -A POSTROUTING -p " + proto + " -d " + ip
            + " --dport " + destPort + " -m comment --comment aiops-fwd -j MASQUERADE";
        // 转发要内核允许转发；这一条是全局开关，改完立即生效
        run(h, "sysctl -w net.ipv4.ip_forward=1", "开启内核转发", operator);
        run(h, dnat + "; " + snat, "新增端口转发", operator);
        log.info("端口转发已新增 host={} by={} {}/{} -> {}:{}",
            hostId, operator, proto, srcPort, ip, destPort);
        return state(hostId, operator);
    }

    public FirewallModels.State deleteForward(Long hostId, String operator, int srcPort, String protocol, String revision, String spec) {
        Host h = require(hostId, operator);
        managed.assertHostWritable(h, operator);
        FirewallModels.State before = state(hostId, operator);
        requireRevision(before, revision);
        FirewallModels.Forward target = before.forwards().stream()
            .filter(f -> f.srcPort() == srcPort && norm(protocol).equals(f.protocol()) && f.preSpec().equals(spec))
            .findFirst()
            .orElseThrow(() -> new BizException(409, "确认的端口转发已变化，请刷新后再试"));
        String cmd = "iptables -t nat -D PREROUTING " + safeSpec(target.preSpec());
        if (!target.postSpec().isEmpty()) {
            cmd += " && iptables -t nat -D POSTROUTING " + safeSpec(target.postSpec());
        }
        run(h, cmd, "删除端口转发", operator);
        log.info("端口转发已删除 host={} by={} {}", hostId, operator, srcPort);
        FirewallModels.State after = state(hostId, operator);
        long previousCount = before.forwards().stream().filter(f -> f.preSpec().equals(spec)).count();
        if (after.forwards().stream().filter(f -> f.preSpec().equals(spec)).count() != previousCount - 1)
            throw new BizException(409, "无法确认该转发已删除，请刷新核对");
        return after;
    }

    /** iptables 会把单个地址显示成 a.b.c.d/32，配对时去掉掩码再比。 */
    static boolean validAddress(String raw, boolean cidr) {
        String[] pieces = raw.split("/", -1);
        if (pieces.length > 1 && (!cidr || pieces.length != 2 || !pieces[1].matches("[0-9]{1,2}")
                || Integer.parseInt(pieces[1]) > 32)) return false;
        String[] fields = pieces[0].split("\\.", -1);
        if (fields.length != 4) return false;
        for (String x : fields)
            if (!x.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(x) > 255) return false;
        return cidr || !(raw.startsWith("0.") || raw.startsWith("127.") || raw.startsWith("169.254.")
                || Integer.parseInt(fields[0]) >= 224);
    }

    private static String safeSpec(String spec) {
        if (!spec.matches("[a-zA-Z0-9:./_ =!,-]+")) throw new BizException(409, "无法安全解析规则，请刷新后核对");
        return java.util.Arrays.stream(spec.trim().split(" +")).map(com.aiops.managed.ManagedArgs::quote)
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private static String stripMask(String v) {
        int i = v.indexOf('/');
        return i > 0 ? v.substring(0, i) : v;
    }

    private static int parseInt(String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private FirewallModels.Rule toRule(int num, String spec) {
        String proto = token(spec, "-p");
        String source = token(spec, "-s");
        String port = token(spec, "--dport");
        if (port.isEmpty()) {
            port = token(spec, "--dports");
        }
        String action = token(spec, "-j");
        String comment = quoted(spec, "--comment");
        boolean managed = MANAGED_COMMENT.equals(comment);
        return new FirewallModels.Rule(num, proto, source, port, action, comment, managed, spec);
    }

    /** {@code -p tcp} 这种成对参数取值；没有就返回空串。 */
    private static String token(String spec, String flag) {
        String[] parts = spec.split("\\s+");
        for (int i = 0; i + 1 < parts.length; i++) {
            if (flag.equals(parts[i])) {
                return parts[i + 1];
            }
        }
        return "";
    }

    /** 注释可能带引号，去掉再比。 */
    private static String quoted(String spec, String flag) {
        return token(spec, flag).replace("\"", "").replace("'", "");
    }

    private static String section(String raw, String start, String end) {
        int from = raw.indexOf(start);
        if (from < 0) {
            return "";
        }
        from += start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        if (to < 0) {
            to = raw.length();
        }
        return raw.substring(from, to);
    }

    private static String norm(String v) {
        return v == null ? "" : v.trim().toLowerCase();
    }

    private String run(Host h, String command, String kind, String operator) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = ssh.exec(h, password, command, SSH_TIMEOUT_SECONDS);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null : (r == null ? "连接主机失败"
                : (r.errorMessage() == null || r.errorMessage().isBlank()
                    ? "退出码 " + r.exitCode() : r.errorMessage()));
            try {
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_HOSTINFO,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变执行结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            if (!ok) {
                throw new BizException(500, r.errorMessage() == null || r.errorMessage().isBlank()
                    ? "命令执行失败（退出码 " + r.exitCode() + "）" : r.errorMessage());
            }
            return r.stdout() == null ? "" : r.stdout();
        }
    }
}
