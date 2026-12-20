package com.aiops.toolbox;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedArgs;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 工具箱「设备」页：主机基础配置的读取与修改。
 *
 * <p>写操作会改目标机的系统配置，因此每个入参都先过白名单校验，
 * 并且全部写审计。系统改密还要求主机管理权限，并同步保存的 SSH 凭据。
 */
@Service
public class DeviceService {

    private static final int SSH_TIMEOUT_SECONDS = 25;
    static final String TIME_SERVER = "pool.ntp.org";
    private static final String SYNC_TIME_SCRIPT = scriptCommand("sync_time.py");
    static final String SYNC_TIME_COMMAND = SYNC_TIME_SCRIPT + " '" + TIME_SERVER + "' 2>&1";
    static final String SWAP_COMMAND = scriptCommand("device_swap.py");

    private static String scriptCommand(String name) {
        try (var in = DeviceService.class.getResourceAsStream("/remote/" + name)) {
            if (in == null) throw new IllegalStateException("缺少主机配置脚本：" + name);
            String encoded = Base64.getEncoder().encodeToString(in.readAllBytes());
            return "command -v python3 >/dev/null 2>&1 || { echo '目标机需要安装 Python 3'; exit 1; }; "
                + "python3 -c 'import base64;exec(base64.b64decode(\"" + encoded + "\"))'";
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法读取主机配置脚本", e);
        }
    }

    /** 一条命令取齐七项配置：建连成本远高于命令本身。 */
    static final String INFO_COMMAND =
        "echo @@DNS; grep -E '^nameserver' /etc/resolv.conf 2>/dev/null | awk '{print $2}'; "
            + "echo @@HOSTS; cat /etc/hosts 2>/dev/null; "
            + "echo @@HOSTNAME; hostname 2>/dev/null; "
            + "echo @@SWAP; awk '$1 == \"SwapTotal:\" {printf \"%.0f\\n\", $2 * 1024}' /proc/meminfo 2>/dev/null; "
            // 这里展示平台单次校时实际使用的源，不冒充目标机的自动校时配置。
            + "echo @@NTP; echo " + TIME_SERVER + "; "
            + "echo @@TZ; timedatectl show -p Timezone --value 2>/dev/null; "
            + "echo @@TIME; date '+%Y-%m-%d %H:%M:%S' 2>/dev/null; "
            + "echo @@END";

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    private final ManagedExecutor managed;
    private final SystemConfigService settings;

    public DeviceService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                         AuditQueryService audit, ManagedExecutor managed, SystemConfigService settings) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.managed = managed;
        this.settings = settings;
    }

    public DeviceModels.DeviceInfo info(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, INFO_COMMAND, "主机配置", operator);
        var d = DeviceParsers.device(r.stdout() == null ? "" : r.stdout());
        return new DeviceModels.DeviceInfo(d.dns(), d.hostsFile(), d.hostname(), d.swapBytes(),
            ntpServer(hostId), d.timeZone(), d.localTime());
    }

    public String setHostname(Long hostId, String hostname, String operator) {
        if (!DeviceParsers.isValidHostname(hostname)) {
            throw new BizException(400, "主机名只能包含字母、数字、点与短横线");
        }
        return runWrite(hostId, "hostnamectl set-hostname " + hostname + " 2>&1",
            "修改主机名", operator);
    }

    public String setTimeZone(Long hostId, String timeZone, String operator) {
        if (!DeviceParsers.isValidTimeZone(timeZone)) {
            throw new BizException(400, "时区名不合法");
        }
        // 先确认时区文件确实存在，避免把乱七八糟的字符串写进系统
        return runWrite(hostId,
            "test -f /usr/share/zoneinfo/" + timeZone
                + " && timedatectl set-timezone " + timeZone + " 2>&1"
                + " || echo '时区不存在：/usr/share/zoneinfo/" + timeZone + "'",
            "修改时区", operator);
    }

    public String syncTime(Long hostId, String operator) {
        return managed.write(hostId, operator, "单次时间同步", CommandAudit.SOURCE_TOOLBOX,
            SYNC_TIME_SCRIPT + " " + ManagedArgs.quote(ntpServer(hostId)) + " 2>&1", SSH_TIMEOUT_SECONDS);
    }

    private String ntpServer(Long hostId) {
        String value = settings.get("toolbox.ntp." + hostId);
        return value == null || value.isBlank() ? TIME_SERVER : value;
    }

    /** 只保存本主机单次校时所用的源，不修改自动校时服务。 */
    public void setNtp(Long hostId, String server, String operator) {
        String value = server == null ? "" : server.trim();
        if (value.length() > 253 || !value.matches("(?i)^(?=.{1,253}$)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$")) {
            throw new BizException(400, "NTP 服务器须为域名或 IPv4 地址，不包含端口或路径");
        }
        for (String label : value.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                throw new BizException(400, "NTP 服务器地址不合法");
            }
        }
        if (value.matches("[0-9.]+") && !DeviceParsers.isIpLiteral(value)) {
            throw new BizException(400, "NTP 服务器的 IPv4 地址不合法");
        }
        managed.assertWritable(hostId, operator);
        Host host = hostService.require(hostId);
        settings.set("toolbox.ntp." + hostId, value);
        audit.recordForHost(host, operator, "修改 NTP 服务器", CommandAudit.SOURCE_TOOLBOX,
            true, null, 0, null, null, 0L);
    }

    public void changePassword(Long hostId, String username, String password, String operator) {
        if (username == null || !username.matches("^[a-z_][a-z0-9_-]{0,31}\\$?$")) {
            throw new BizException(400, "系统用户名不合法");
        }
        if (password == null || password.length() < 8 || password.length() > 128
            || password.indexOf('\n') >= 0 || password.indexOf('\r') >= 0 || password.indexOf('\0') >= 0) {
            throw new BizException(400, "密码须为 8~128 个字符，不能包含换行或空字符");
        }
        Host h = hostService.require(hostId);
        hostService.assertCanManageHost(h, operator);
        String payload = Base64.getEncoder().encodeToString((username + ":" + password + "\n")
            .getBytes(StandardCharsets.UTF_8));
        managed.writeSensitive(hostId, operator, "修改系统密码", CommandAudit.SOURCE_TOOLBOX,
            "decoded_password=$(printf '%s' '" + payload + "' | base64 -d) || exit 1; "
                + "printf '%s\\n' \"$decoded_password\" | chpasswd 2>&1", SSH_TIMEOUT_SECONDS);
        try {
            hostService.rememberChangedPassword(hostId, username, password, operator);
        } catch (RuntimeException error) {
            throw new BizException(502, "系统密码已修改，但平台登录凭据保存失败，请到主机管理更新该主机的密码");
        }
    }

    public DeviceModels.SwapInfo swapInfo(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        var result = exec(h, SWAP_COMMAND + " info 2>&1", "读取 Swap 配置", operator);
        if (!result.isSuccess()) throw new BizException(502, "读取 Swap 失败：" + shortText(result.stdout()));
        try {
            return new tools.jackson.databind.ObjectMapper().readValue(result.stdout(), DeviceModels.SwapInfo.class);
        } catch (RuntimeException error) {
            throw new BizException(502, "目标机返回的 Swap 数据不完整");
        }
    }

    public String setSwap(Long hostId, Integer sizeMb, String operator) {
        if (sizeMb == null || (sizeMb != 0 && (sizeMb < 64 || sizeMb > 32768))) {
            throw new BizException(400, "Swap 大小须为 64~32768 MB 的整数，填 0 关闭平台 Swap");
        }
        return managed.write(hostId, operator, "设置平台 Swap " + sizeMb + "MB", CommandAudit.SOURCE_TOOLBOX,
            SWAP_COMMAND + " set " + sizeMb + " 2>&1", 300);
    }

    /**
     * 覆盖 /etc/hosts。
     *
     * <p>内容经 base64 传入，避免换行与引号在 shell 里被二次解释；
     * 长度设上限，防止误把大文件粘进来。
     */
    public String writeHosts(Long hostId, String content, String operator) {
        if (content == null) {
            throw new BizException(400, "hosts 内容不能为空");
        }
        if (content.length() > 64 * 1024) {
            throw new BizException(400, "hosts 内容过长（上限 64KB）");
        }
        String b64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        return runWrite(hostId,
            replaceConfig("/etc/hosts", b64), "修改 hosts", operator);
    }

    /**
     * 覆盖 /etc/resolv.conf 的 nameserver。
     *
     * <p>只接受 IP 字面量，最多 3 个：这个文件决定主机怎么解析域名，
     * 写进一个坏值就再也连不上仓库和更新源。内容用 base64 传，避免 shell 二次解析。
     */
    public String setDns(Long hostId, String servers, String operator) {
        if (servers == null || servers.isBlank()) {
            throw new BizException(400, "至少填一个 DNS 地址");
        }
        java.util.List<String> list = new java.util.ArrayList<>();
        for (String raw : servers.split("[,\\s]+")) {
            String ip = raw.trim();
            if (ip.isEmpty()) continue;
            if (!DeviceParsers.isIpLiteral(ip)) {
                throw new BizException(400, "不是合法的 IP 地址：" + ip);
            }
            list.add(ip);
        }
        if (list.isEmpty()) {
            throw new BizException(400, "至少填一个 DNS 地址");
        }
        if (list.size() > 3) {
            throw new BizException(400, "最多 3 个 DNS 地址");
        }
        String content = "nameserver " + String.join("\nnameserver ", list) + "\n";
        String b64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        return runWrite(hostId,
            replaceConfig("/etc/resolv.conf", b64), "修改 DNS", operator);
    }

    private static String replaceConfig(String path, String data) {
        return "set -eu\nfile=" + ManagedArgs.quote(path) + "\n"
            + "exec 9</etc; flock -w 5 9\n"
            + "test -f \"$file\" && test ! -L \"$file\" || { echo '请通过系统管理工具修改此文件' >&2; exit 1; }\n"
            + "old=$(sha256sum \"$file\")\ntmp=$(mktemp /etc/.zops.XXXXXXXX)\n"
            + "trap 'rm -f -- \"$tmp\"' EXIT\ncp -p -- \"$file\" \"$tmp\"\n"
            + "printf '%s' " + ManagedArgs.quote(data) + " | base64 -d > \"$tmp\"\n"
            + "backup=$(mktemp /etc/.zops-backup.XXXXXXXX); cp -p -- \"$file\" \"$backup\"\n"
            + "test ! -L \"$file\" && test \"$old\" = \"$(sha256sum \"$file\")\" || exit 1\n"
            + "mv -T -- \"$tmp\" \"$file\" && echo ok";
    }

    private String runWrite(Long hostId, String command, String kind, String operator) {
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        SshExecutor.SshExecResult r = exec(h, command, kind, operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        String out = r.stdout() == null ? "" : r.stdout().trim();
        if (out.startsWith("时区不存在")) {
            throw new BizException(400, out);
        }
        return out;
    }

    private static String shortText(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) : t;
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
