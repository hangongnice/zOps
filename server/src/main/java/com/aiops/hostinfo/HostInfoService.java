package com.aiops.hostinfo;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 主机信息采集与受控进程管理。
 *
 * <p>执行的是平台写死的只读命令（{@code ps}、{@code df}、{@code lsblk}、
 * {@code cat /proc/*}），不受外部输入影响，因此和指标采集一样不经过命令护栏。
 * 结束进程独立经过 ManagedExecutor 的部署权限、参数校验与审计。
 */
@Service
public class HostInfoService {

    private static final int SSH_TIMEOUT_SECONDS = 25;
    private static final int MAX_PROCESSES = 80;

    static final String PROCESS_COMMAND =
        "echo @@PS; ps -eo pid=,ppid=,user=,pcpu=,pmem=,rss=,stat=,etimes=,comm=,args= "
            + "--sort=-pcpu 2>&1 | head -n " + MAX_PROCESSES + "; "
            + "echo @@LOAD; cat /proc/loadavg 2>&1; "
            + "echo @@UP; cat /proc/uptime 2>&1";

    static final String DISK_COMMAND =
        // -T 多输出一列文件系统类型（ext4/xfs/btrfs/zfs...），磁盘页要显示它。
        // 老版本 coreutils 不支持 -T 时整条会失败，所以后面再兜一条不带 -T 的，
        // 由解析层按列数判断拿到的是哪一种。
        "export LC_ALL=C; echo @@DF; rows=$(df -PTh 2>/dev/null) || rows=$(df -Ph 2>/dev/null) || rows=@@NO_DF; "
            + "printf '%s\\n' \"$rows\"; "
            + "echo @@LSBLK; lsblk -J -o NAME,SIZE,TYPE,MODEL,FSTYPE,MOUNTPOINTS 2>/dev/null "
            + "|| lsblk -J -o NAME,SIZE,TYPE,MODEL,FSTYPE,MOUNTPOINT 2>/dev/null "
            + "|| lsblk -dno NAME,SIZE,TYPE,MODEL 2>/dev/null || { echo @@NO_LSBLK; exit 1; }; "
            + "test \"$rows\" != @@NO_DF";

    /** 三段都试一遍：不同发行版装的防火墙不一样，谁有输出用谁。 */
    static final String FIREWALL_COMMAND =
        "echo @@UFW; ufw status verbose 2>&1; "
            + "echo @@IPT; iptables -S 2>&1 | head -n 60; "
            + "echo @@NFT; nft list ruleset 2>&1 | head -n 60";

    static final String SSH_COMMAND =
        "echo @@ACT; systemctl is-active ssh 2>&1; "
            + "echo @@ENA; systemctl is-enabled ssh 2>&1; "
            + "echo @@CFG; sshd -T 2>&1 | grep -E "
            + "'^(port|permitrootlogin|passwordauthentication|pubkeyauthentication|"
            + "maxauthtries|logingracetime|allowtcpforwarding|x11forwarding|permitemptypasswords) ' 2>&1; "
            + "echo @@USERS; awk -F: '$7!~/nologin$/ && $7!~/false$/ {print $1}' "
            + "/etc/passwd 2>&1 | head -n 30";

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.managed.ManagedExecutor managed;

    private static String remoteScript(String name) {
        try (var in = HostInfoService.class.getResourceAsStream("/remote/" + name)) {
            if (in == null) throw new IllegalStateException("缺少远程脚本 " + name);
            String encoded = java.util.Base64.getEncoder().encodeToString(in.readAllBytes());
            return "python3 -c 'import base64;exec(base64.b64decode(\"" + encoded + "\"))'";
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法读取远程脚本 " + name, e);
        }
    }
    private static final String PROCESS_LIST_SCRIPT = remoteScript("process_list.py");
    private static final String DATABASE_SERVICES_SCRIPT = remoteScript("database_services.py");

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record DatabaseService(
        String engine,
        String vendor,
        String name,
        String source,
        Integer port,
        Integer internalPort,
        boolean local,
        String bindIp,
        String status,
        String statusDetail,
        String version,
        String containerId,
        String containerName,
        String image,
        String unit,
        String configPath,
        String dataDir,
        Integer pid
    ) {}
    public record DatabaseServices(List<DatabaseService> services, List<String> warnings) {}

    public DatabaseServices databaseServices(Long hostId, String operator) {
        Host host = require(hostId, operator);
        String raw = runStrict(host, DATABASE_SERVICES_SCRIPT, "识别运行中的数据库", operator);
        try {
            var result = new tools.jackson.databind.ObjectMapper().readValue(raw, DatabaseServices.class);
            if (result.services() == null || result.warnings() == null) throw new IllegalArgumentException();
            return result;
        } catch (RuntimeException e) {
            throw new BizException(502, "数据库服务信息不完整，请重新检测");
        }
    }
    private static final String PROCESS_SIGNAL_SCRIPT = remoteScript("process_signal.py");
    private static final String STATUS_COMMAND = statusCommand();
    private static String statusCommand() {
        try (var in = HostInfoService.class.getResourceAsStream("/remote/status_details.py")) {
            if (in == null) throw new IllegalStateException("缺少主机状态采样脚本");
            String encoded = java.util.Base64.getEncoder().encodeToString(in.readAllBytes());
            return "python3 -c 'import base64;exec(base64.b64decode(\"" + encoded + "\"))'";
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法读取主机状态采样脚本", e);
        }
    }

    public HostInfoModels.StatusDetails statusDetails(Long hostId, String operator) {
        Host host = require(hostId, operator);
        String raw = runStrict(host, STATUS_COMMAND, "主机状态明细", operator);
        try {
            var details = new tools.jackson.databind.ObjectMapper().readValue(raw, HostInfoModels.StatusDetails.class);
            if (details.cpu() == null || details.memory() == null || details.disk() == null
                || details.memory().total() <= 0) throw new IllegalArgumentException();
            return details;
        } catch (RuntimeException e) {
            throw new BizException(502, "未能读取完整的主机状态，请稍后重试");
        }
    }

    public HostInfoService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                           AuditQueryService audit) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
    }

    public HostInfoModels.ProcessList processes(Long hostId, String operator) {
        return processes(hostId, operator, "cpu");
    }

    public HostInfoModels.ProcessList processes(Long hostId, String operator, String sort) {
        if (!List.of("cpu", "mem").contains(sort)) throw new BizException(400, "进程排序方式无效");
        Host h = require(hostId, operator);
        String fallback = "mem".equals(sort) ? PROCESS_COMMAND.replace("--sort=-pcpu", "--sort=-pmem") : PROCESS_COMMAND;
        String command = "if command -v python3 >/dev/null 2>&1; then " + PROCESS_LIST_SCRIPT + " " + sort
            + " || { " + fallback + "; }; else " + fallback + "; fi";
        String raw = run(h, command, "主机进程列表", operator);
        String ps = HostInfoParsers.section(raw,
            HostInfoParsers.MARK_PS, HostInfoParsers.MARK_LOAD, HostInfoParsers.MARK_UP);
        String load = HostInfoParsers.section(raw,
            HostInfoParsers.MARK_LOAD, HostInfoParsers.MARK_UP);
        String up = HostInfoParsers.section(raw, HostInfoParsers.MARK_UP, "@@IDENT");
        var identities = new java.util.HashMap<Integer, String[]>();
        int identityStart = raw.lastIndexOf("@@IDENT");
        String identitySection = identityStart < 0 ? "" : raw.substring(identityStart + "@@IDENT".length());
        for (String line : identitySection.split("\\R")) {
            String[] parts = line.strip().split("\\s+");
            if (parts.length == 3 && parts[0].matches("[0-9]+")
                && parts[1].matches("[a-fA-F0-9-]{36}") && parts[2].matches("[0-9]+")) {
                try { identities.put(Integer.parseInt(parts[0]), parts); }
                catch (NumberFormatException ignored) { }
            }
        }

        var items = HostInfoParsers.processes(ps).stream()
            // 进程 args 可能带 --password / token；展示前复用既有脱敏规则。
            .map(i -> new HostInfoModels.ProcessItem(i.pid(), i.ppid(), i.user(), i.cpuPct(),
                i.memPct(), i.rssKb(), i.state(), i.elapsedSeconds(),
                AuditQueryService.redactOnly(i.command()),
                identities.containsKey(i.pid()) ? identities.get(i.pid())[1] : null,
                identities.containsKey(i.pid()) ? identities.get(i.pid())[2] : null))
            .toList();
        if (items.isEmpty() && up.isBlank()) {
            throw new BizException(502, "没有读到进程列表，目标主机可能拒绝执行 ps");
        }
        return new HostInfoModels.ProcessList(h.getId(), h.getName(),
            HostInfoParsers.loadAverage(load), HostInfoParsers.uptimeSeconds(up),
            items.size(), items);
    }

    public HostInfoModels.DiskList disks(Long hostId, String operator) {
        Host h = require(hostId, operator);
        String raw = run(h, DISK_COMMAND, "主机磁盘信息", operator);
        String df = HostInfoParsers.section(raw,
            HostInfoParsers.MARK_DF, HostInfoParsers.MARK_LSBLK);
        String lsblk = HostInfoParsers.section(raw, HostInfoParsers.MARK_LSBLK);

        var parts = HostInfoParsers.partitions(df);
        var devices = HostInfoParsers.devices(lsblk);
        if (parts.isEmpty() && devices.isEmpty()) {
            throw new BizException(502, "没有读到磁盘信息，目标主机可能拒绝执行 df / lsblk");
        }
        List<String> warnings = new ArrayList<>();
        if (df.isBlank() || df.lines().anyMatch("@@NO_DF"::equals)) {
            warnings.add("未能读取 df，挂载点的容量和使用率未知。");
        }
        if (devices.isEmpty()) {
            warnings.add("未读到块设备布局，无法判断分区层级和未挂载设备。");
        } else if (devices.getFirst().children() == null) {
            warnings.add("主机仅返回顶层块设备，未读取分区层级和挂载状态。");
        }
        return new HostInfoModels.DiskList(h.getId(), h.getName(), parts, devices, warnings);
    }

    /**
     * 防火墙现状：只读。
     *
     * <p>不同发行版装的东西不一样（ufw / nftables / iptables），三段命令都跑一遍，
     * 谁有输出就展示谁。规则文本原样返回，不在服务端做语义解析——解析错了比
     * 不解析更危险，管理员看到的应该是原始规则。
     */
    public HostInfoModels.FirewallInfo firewall(Long hostId, String operator) {
        Host h = require(hostId, operator);
        String raw = run(h, FIREWALL_COMMAND, "主机防火墙规则", operator);
        String ufw = HostInfoParsers.section(raw, "@@UFW", "@@IPT", "@@NFT");
        String ipt = HostInfoParsers.section(raw, "@@IPT", "@@NFT");
        String nft = HostInfoParsers.section(raw, "@@NFT");

        String engine = HostInfoParsers.firewallEngine(ufw, ipt, nft);
        String chosen = switch (engine) {
            case "ufw" -> ufw;
            case "nft" -> nft;
            case "iptables" -> ipt;
            default -> "";
        };
        String text = String.join("\n", HostInfoParsers.textLines(chosen));
        return new HostInfoModels.FirewallInfo(h.getId(), h.getName(), engine,
            !"none".equals(engine), text);
    }

    /** SSH 服务现状：只读，不给改配置的入口。 */
    public HostInfoModels.SshInfo ssh(Long hostId, String operator) {
        Host h = require(hostId, operator);
        String raw = run(h, SSH_COMMAND, "主机 SSH 配置", operator);
        String active = HostInfoParsers.section(raw, "@@ACT", "@@ENA", "@@CFG", "@@USERS").strip();
        String enabled = HostInfoParsers.section(raw, "@@ENA", "@@CFG", "@@USERS").strip();
        String cfg = HostInfoParsers.section(raw, "@@CFG", "@@USERS");
        String users = HostInfoParsers.section(raw, "@@USERS");

        return new HostInfoModels.SshInfo(h.getId(), h.getName(), active, enabled,
            HostInfoParsers.keyValues(cfg), HostInfoParsers.textLines(users));
    }

    /**
     * 结束一个进程。默认 SIGTERM，需要时才用 SIGKILL。
     *
     * <p>pid 是平台拼进命令的唯一数字，先做范围校验；1 号进程永远拒绝。
     * 这是少数会改变被管机器状态的操作，失败要把原因原样带回去。
     */
    public void killProcess(Long hostId, String operator, int pid, boolean force) {
        killProcess(hostId, operator, pid, force, null, null);
    }

    public void killProcess(Long hostId, String operator, int pid, boolean force, String bootId, String startTicks) {
        if (pid <= 1 || pid > 4194304) throw new BizException(400, "进程号不合法");
        if (bootId == null || startTicks == null || !bootId.matches("[a-fA-F0-9-]{36}")
            || !startTicks.matches("[0-9]{1,20}")) {
            throw new BizException(409, "缺少进程身份，请刷新页面并重新确认");
        }
        if (managed == null) throw new BizException(403, "进程变更通道不可用");
        String command = "if ! command -v python3 >/dev/null 2>&1; then echo OPSMIND_PROCESS_UNSUPPORTED; exit 1; fi; "
            + PROCESS_SIGNAL_SCRIPT + " " + pid + " " + bootId + " " + startTicks + " " + (force ? "1" : "0");
        try {
            managed.write(hostId, operator, (force ? "强制结束进程 PID=" : "结束进程 PID=") + pid,
                CommandAudit.SOURCE_HOSTINFO, command, SSH_TIMEOUT_SECONDS);
        } catch (BizException e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (message.contains("OPSMIND_PROCESS_CONFLICT"))
                throw new BizException(409, "进程已退出或身份已变化，请刷新列表重新确认");
            if (message.contains("OPSMIND_PROCESS_UNSUPPORTED") || message.contains("python3: not found"))
                throw new BizException(409, "主机无法安全确认进程身份，暂不能结束进程");
            if (message.contains("超时"))
                throw new BizException(e.getCode(), "结束请求超时，结果未知，请刷新并重新核对进程状态");
            throw e;
        }
    }

    /** 与 run 相同，但退出码非 0 直接抛错。 */
    private String runStrict(Host h, String command, String kind, String operator) {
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
            if (!ok) {
                String detail = r == null ? "连接主机失败"
                    : (r.stdout() == null ? "" : r.stdout().trim());
                throw new BizException(502, detail.isBlank() ? reason : detail);
            }
            return r.stdout() == null ? "" : r.stdout();
        }
    }

    private Host require(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        return h;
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
                // 只记操作者、主机、类别、状态与耗时；输出/规则/进程参数不写审计。
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_HOSTINFO,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变读取结果。
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            // 即使整体退出码非 0，输出里也可能有可用内容（如没装 ufw 的报错）；
            // 交给各解析方法判断，避免把“没装工具”说成“连不上主机”。
            return r.stdout() == null ? "" : r.stdout();
        }
    }
}
