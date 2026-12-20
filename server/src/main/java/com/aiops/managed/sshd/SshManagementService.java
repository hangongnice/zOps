package com.aiops.managed.sshd;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

/** SSH 面板的固定操作，复用资产权限、写入总闸门和审计，不接受命令或任意文件路径。 */
@Service
public class SshManagementService {
    private static final Set<String> READS = Set.of("state", "config", "keys", "authorized-keys", "sessions");
    private static final Set<String> WRITES = Set.of("service", "setting", "save-config", "create-key",
        "delete-key", "private-key", "save-authorized-keys", "disconnect");
    private static final String SCRIPT = script();
    private final ManagedExecutor exec;
    private final ObjectMapper mapper = new ObjectMapper();

    public SshManagementService(ManagedExecutor exec) {
        this.exec = exec;
    }

    public Map<String, Object> read(Long hostId, String operator, String action) {
        if (!READS.contains(action)) throw new BizException(400, "不支持的 SSH 读取操作");
        return execute(hostId, operator, action, Map.of(), false);
    }

    public Map<String, Object> write(Long hostId, String operator, String action, Map<String, Object> payload) {
        if (!WRITES.contains(action)) throw new BizException(400, "不支持的 SSH 写入操作");
        // SSH 服务、配置、authorized_keys 变更与私钥导出均会直接影响主机登录控制权：
        // 除写权限外，团队共享主机仅允许团队管理员操作，防止普通组员植入公钥或导出私钥接管主机。
        exec.assertWritable(hostId, operator);
        exec.assertManageable(hostId, operator);
        validate(action, payload);
        Set<String> allowed = switch (action) {
            case "service" -> Set.of("operation");
            case "setting" -> Set.of("key", "value");
            case "save-config", "save-authorized-keys" -> Set.of("content", "revision");
            case "create-key" -> Set.of("name", "algorithm", "passphrase");
            case "disconnect" -> Set.of("pid", "identity");
            default -> Set.of("name");
        };
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        payload.forEach((key, value) -> { if (allowed.contains(key) && value != null) fields.put(key, value); });
        return execute(hostId, operator, action, fields, true);
    }

    static void validate(String action, Map<String, Object> payload) {
        if (payload == null) throw new BizException(400, "缺少 SSH 操作参数");
        switch (action) {
            case "service" -> ManagedArgs.oneOf(text(payload, "operation"), "SSH 服务操作",
                "start", "stop", "restart", "enable", "disable", "reload");
            case "setting" -> {
                String key = ManagedArgs.oneOf(text(payload, "key"), "SSH 配置项", "port", "listenaddress",
                    "permitrootlogin", "passwordauthentication", "pubkeyauthentication", "usedns");
                String value = text(payload, "value");
                switch (key) {
                    case "port" -> {
                        if (!value.matches("[0-9]{1,5}")) throw new BizException(400, "SSH 端口必须是整数");
                        ManagedArgs.port(Integer.parseInt(value), "SSH 端口");
                    }
                    case "listenaddress" -> {
                        String[] addresses = value.split(",", -1);
                        if (addresses.length > 8) throw new BizException(400, "监听地址最多 8 个");
                        for (String address : addresses) {
                            try { java.net.InetAddress.ofLiteral(address.trim()); }
                            catch (IllegalArgumentException e) { throw new BizException(400, "监听地址必须是 IPv4 或 IPv6 地址"); }
                        }
                    }
                    case "permitrootlogin" -> ManagedArgs.oneOf(value, "root 登录", "yes", "no",
                        "prohibit-password", "forced-commands-only");
                    default -> ManagedArgs.oneOf(value, "认证配置", "yes", "no");
                }
            }
            case "save-config", "save-authorized-keys" -> {
                String content = text(payload, "content");
                if (content.getBytes(StandardCharsets.UTF_8).length > 65536 || content.indexOf('\0') >= 0)
                    throw new BizException(400, "配置内容无效或超过 64 KB");
                if (!text(payload, "revision").matches("[a-f0-9]{64}"))
                    throw new BizException(400, "缺少有效的配置版本，请重新读取");
            }
            case "create-key" -> {
                ManagedArgs.name(text(payload, "name"), "密钥名称");
                ManagedArgs.oneOf(text(payload, "algorithm"), "密钥算法", "ed25519", "rsa");
                if (text(payload, "passphrase").length() > 256 || text(payload, "passphrase").indexOf('\0') >= 0)
                    throw new BizException(400, "密钥密码无效或超过 256 字符");
            }
            case "delete-key", "private-key" -> ManagedArgs.name(text(payload, "name"), "密钥名称");
            case "disconnect" -> {
                Object pid = payload.get("pid");
                if (!(pid instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() <= 1
                    || n.intValue() > 4194304 || !text(payload, "identity").matches("[0-9]{1,20}"))
                    throw new BizException(400, "SSH 会话标识无效");
            }
            default -> throw new BizException(400, "不支持的 SSH 操作");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Long hostId, String operator, String action,
                                      Map<String, Object> payload, boolean write) {
        byte[] request = mapper.writeValueAsBytes(Map.of("action", action, "payload", payload));
        String command = "python3 -c " + ManagedArgs.quote("import base64;exec(base64.b64decode('" + SCRIPT + "'))");
        String raw;
        try {
            if (request.length > 64 * 1024) throw new BizException(400, "配置内容过长，请缩短后重试");
            if (write) {
                raw = exec.writeSensitiveInput(hostId, operator, "SSH 管理：" + action,
                        ManagedSource.SSHD, command, 60, request);
            } else {
                raw = exec.read(exec.require(hostId, operator), operator, "SSH 管理：" + action,
                        ManagedSource.SSHD, command + " " + ManagedArgs.quote(Base64.getEncoder().encodeToString(request)));
            }
        } finally {
            java.util.Arrays.fill(request, (byte) 0);
        }
        Map<String, Object> result;
        try { result = mapper.readValue(raw, Map.class); }
        catch (RuntimeException e) { throw new BizException(502, "未能读取 SSH 管理结果，请检查目标机的 Python 3 与 OpenSSH"); }
        if (result.containsKey("error")) throw new BizException(502, String.valueOf(result.get("error")));
        return result;
    }

    private static String text(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) return "";
        if (!(value instanceof String text)) throw new BizException(400, "SSH 参数类型无效：" + key);
        return text;
    }

    private static String script() {
        try (var input = SshManagementService.class.getResourceAsStream("/remote/ssh_management.py")) {
            if (input == null) throw new IllegalStateException("缺少 SSH 管理脚本");
            return Base64.getEncoder().encodeToString(input.readAllBytes());
        } catch (java.io.IOException e) { throw new IllegalStateException("无法读取 SSH 管理脚本", e); }
    }
}
