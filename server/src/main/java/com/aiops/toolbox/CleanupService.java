package com.aiops.toolbox;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 磁盘清理：先扫描固定几个目录的占用，再按白名单清理。
 *
 * <p>只开放两条真正安全的清理动作（journal 日志按时间裁剪、apt 缓存）。
 * 不动 /tmp、不动 docker 悬空对象——那两类会删到正在运行的东西。
 */
@Service
public class CleanupService {

    private static final int SSH_TIMEOUT_SECONDS = 60;

    static final String SCAN_COMMAND =
        "echo @@LOG; du -sh /var/log 2>/dev/null | cut -f1; "
            + "echo @@APT; du -sh /var/cache/apt 2>/dev/null | cut -f1; "
            + "echo @@TMP; du -sh /tmp 2>/dev/null | cut -f1; "
            + "echo @@JOURNAL; journalctl --disk-usage 2>/dev/null | sed 's/.*take up \\([^ ]*\\).*/\\1/'; "
            + "echo @@DOCKER; docker system df --format '{{.Type}}:{{.Size}}' 2>/dev/null | head -3; "
            + "echo @@END";

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    private final ManagedExecutor managed;

    public CleanupService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                          AuditQueryService audit, ManagedExecutor managed) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.managed = managed;
    }

    /** 各项占用；拿不到时 size 为空串。 */
    public List<Item> scan(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, SCAN_COMMAND, "磁盘扫描", operator);
        String raw = r.stdout() == null ? "" : r.stdout();

        List<Item> items = new ArrayList<>();
        items.add(new Item("journal", "系统日志（journal）",
            DeviceParsers.between(raw, "@@JOURNAL", "@@DOCKER").trim(), true));
        items.add(new Item("apt", "软件包缓存（apt）",
            DeviceParsers.between(raw, "@@APT", "@@TMP").trim(), true));
        items.add(new Item("log", "日志目录（/var/log）",
            DeviceParsers.between(raw, "@@LOG", "@@APT").trim(), false));
        items.add(new Item("tmp", "临时文件（/tmp）",
            DeviceParsers.between(raw, "@@TMP", "@@JOURNAL").trim(), false));
        items.add(new Item("docker", "Docker 占用",
            DeviceParsers.between(raw, "@@DOCKER", "@@END").trim().replace("\n", " · "), false));
        return items;
    }

    public String clean(Long hostId, String target, String operator) {
        String cmd = switch (target == null ? "" : target.trim()) {
            case "journal" -> "journalctl --vacuum-time=7d 2>&1";
            case "apt" -> "apt-get clean 2>&1 && echo 'apt 缓存已清空'";
            default -> throw new BizException(400, "只支持清理 journal 与 apt 缓存");
        };
        return managed.write(hostId, operator, "磁盘清理 " + target, CommandAudit.SOURCE_TOOLBOX,
            cmd, SSH_TIMEOUT_SECONDS);
    }

    /** 一项占用：name 是内部标识，label 用于展示，cleanable 决定是否显示清理按钮。 */
    public record Item(String name, String label, String size, boolean cleanable) {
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
                // 审计失败不改变操作结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
