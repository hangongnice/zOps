package com.aiops.toolbox;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 工具箱服务：检测固定四项服务，并经受控写通道安装、启动、停止或重启。
 */
@Service
public class ToolService {

    private static final int SSH_TIMEOUT_SECONDS = 25;

    static final String CHECK_COMMAND =
        "command -v systemctl >/dev/null 2>&1 || { echo '目标机缺少 systemctl'; exit 1; }; "
            + "check() { p=$(command -v \"$2\" 2>/dev/null); "
            + "s=$(systemctl is-active \"$1\" 2>/dev/null || true); "
            + "echo \"$1|${p:-none}|$s\"; }; "
            + "check supervisor supervisord; "
            + "check clamav-daemon clamd; "
            + "check pure-ftpd pure-ftpd; "
            + "check vsftpd vsftpd; "
            + "check fail2ban fail2ban-client";

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    private final ManagedExecutor managed;

    public ToolService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                       AuditQueryService audit, ManagedExecutor managed) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.managed = managed;
    }

    public String operate(Long hostId, String unit, String action, String operator) {
        String service = ManagedArgs.oneOf(unit, "服务", "supervisor", "clamav-daemon", "pure-ftpd", "vsftpd", "fail2ban");
        String operation = ManagedArgs.oneOf(action, "操作", "install", "start", "stop", "restart");
        String command;
        String label;
        if ("install".equals(operation)) {
            String packages = switch (service) {
                case "clamav-daemon" -> "clamav clamav-daemon";
                default -> service;
            };
            label = "安装";
            command = "command -v apt-get >/dev/null 2>&1 || { echo '安装仅支持 Debian/Ubuntu 的 apt-get'; exit 1; }; "
                + "export DEBIAN_FRONTEND=noninteractive; apt-get update 2>&1 && apt-get install -y -- "
                + packages + " 2>&1";
        } else {
            label = switch (operation) {
                case "start" -> "启动";
                case "stop" -> "停止";
                default -> "重启";
            };
            command = "systemctl " + operation + " -- " + service + " 2>&1";
            if (!"stop".equals(operation)) {
                command = "if " + command + " && systemctl is-active --quiet -- " + service
                    + "; then echo '服务已运行'; else systemctl --no-pager --full status -- "
                    + service + " 2>&1; exit 1; fi";
            }
        }
        return managed.write(hostId, operator, label + labelOf(service), CommandAudit.SOURCE_TOOLBOX,
            command, "install".equals(operation) ? 300 : SSH_TIMEOUT_SECONDS);
    }

    public List<Item> check(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        SshExecutor.SshExecResult r = exec(h, CHECK_COMMAND, "工具箱服务检测", operator);
        if (!r.isSuccess()) {
            String detail = r.errorMessage();
            if (detail == null || detail.isBlank()) detail = r.stderr();
            if (detail == null || detail.isBlank()) detail = r.stdout();
            throw new BizException(502, "服务检测失败：" + (detail == null ? "未返回结果" : detail.trim()));
        }
        String raw = r.stdout() == null ? "" : r.stdout();

        List<Item> items = new ArrayList<>();
        for (String line : raw.split("\n")) {
            String[] p = line.trim().split("\\|", -1);
            if (p.length < 3 || p[0].isBlank()) {
                continue;
            }
            String unit = p[0].trim();
            boolean installed = !p[1].isBlank() && !"none".equals(p[1].trim());
            String state = p[2].trim();
            items.add(new Item(unit, labelOf(unit), installed, "active".equals(state),
                hintOf(unit, installed)));
        }
        // 检测不到不能伪装成四项均未安装。
        if (items.isEmpty()) {
            throw new BizException(502, "未读取到服务状态，请检查目标机的 systemd 和命令权限");
        }
        return items;
    }

    private static String labelOf(String unit) {
        return switch (unit) {
            case "supervisor" -> "进程守护（Supervisor）";
            case "clamav-daemon" -> "病毒扫描（ClamAV）";
            case "vsftpd" -> "FTP 服务（vsftpd）";
            case "pure-ftpd" -> "FTP 服务（Pure-FTPd）";
            case "fail2ban" -> "入侵防护（Fail2Ban）";
            default -> unit;
        };
    }

    private static String hintOf(String unit, boolean installed) {
        if (installed) {
            return "";
        }
        return switch (unit) {
            case "supervisor" -> "未安装：apt install supervisor";
            case "clamav-daemon" -> "未安装：apt install clamav clamav-daemon";
            case "vsftpd" -> "未安装：apt install vsftpd";
            case "pure-ftpd" -> "未安装：apt install pure-ftpd";
            case "fail2ban" -> "未安装：apt install fail2ban";
            default -> "未安装";
        };
    }

    /** 一项服务：installed 看二进制是否存在，running 看 systemd 状态。 */
    public record Item(String unit, String label, boolean installed, boolean running,
                       String hint) {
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
                // 审计失败不改变检测结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
