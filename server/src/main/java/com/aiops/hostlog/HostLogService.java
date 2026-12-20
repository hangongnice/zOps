package com.aiops.hostlog;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * 被管主机的系统日志读取。
 *
 * <p>命令全部由平台写死，日志类型只接受固定枚举，不接受任何路径输入——
 * 否则等于给了一个「读目标机任意文件」的口子。
 */
@Service
public class HostLogService {

    private static final int SSH_TIMEOUT_SECONDS = 25;
    private static final int MIN_LINES = 50;
    private static final int MAX_LINES = 1000;

    static int normalizedLines(int lines) {
        return Math.clamp(lines, MIN_LINES, MAX_LINES);
    }

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    public HostLogService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                          AuditQueryService audit) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
    }

    /**
     * @param type syslog（系统日志）/ auth（认证与 SSH 登录）/ ssh（sshd 服务日志）
     */
    public String tail(Long hostId, String type, int lines, String operator) {
        String kind = type == null ? "syslog" : type.trim().toLowerCase(Locale.ROOT);
        int n = normalizedLines(lines);
        String command = switch (kind) {
            case "syslog" -> journalThenFile(n, "/var/log/syslog", "/var/log/messages");
            case "auth", "ssh" -> authCommand(n, "ssh".equals(kind));
            default -> throw new BizException(400, "只支持 syslog / auth / ssh");
        };

        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, command, "主机日志", operator);
        return r.stdout() == null ? "" : r.stdout();
    }

    /** 优先 journalctl，取不到再退回文本日志文件。 */
    private static String journalThenFile(int lines, String... files) {
        StringBuilder sb = new StringBuilder();
        sb.append("journalctl -n ").append(lines)
            .append(" --no-pager -o short-iso 2>/dev/null");
        for (String f : files) {
            sb.append(" || tail -n ").append(lines).append(" ").append(f).append(" 2>/dev/null");
        }
        return sb.toString();
    }

    /**
     * 认证日志：Debian/Ubuntu 是 auth.log，RHEL 系是 secure，
     * 容器里常常没有日志文件，最后退回 journalctl 的单位过滤。
     */
    private static String authCommand(int lines, boolean sshOnly) {
        String unit = sshOnly ? "ssh" : "ssh";
        return "tail -n " + lines + " /var/log/auth.log 2>/dev/null"
            + " || tail -n " + lines + " /var/log/secure 2>/dev/null"
            + " || journalctl -u " + unit + " -n " + lines + " --no-pager -o short-iso 2>/dev/null"
            + " || journalctl -u sshd -n " + lines + " --no-pager -o short-iso 2>/dev/null";
    }

    private SshExecutor.SshExecResult exec(Host h, String command, String kind, String operator) {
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
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_TOOLBOX,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变读取结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
