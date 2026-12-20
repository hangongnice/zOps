package com.aiops.container;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

@Service
public class ContainerConfigService {
    private static final String SCRIPT = script();
    private final ManagedExecutor executor;
    private final ObjectMapper mapper = new ObjectMapper();

    public ContainerConfigService(ManagedExecutor executor) {
        this.executor = executor;
    }

    public record ConfigForm(String content, String revision) {}

    public Map<String, Object> read(Long hostId, String operator) {
        return execute(hostId, operator, "read", Map.of(), false);
    }

    public Map<String, Object> save(Long hostId, String operator, ConfigForm form) {
        validateRevision(form);
        if (form.content() == null || form.content().getBytes(StandardCharsets.UTF_8).length > 65536) {
            throw new BizException(400, "Docker 配置必须是 JSON 对象，且不超过 64 KB");
        }
        try {
            if (!mapper.readTree(form.content()).isObject()) throw new IllegalArgumentException();
        } catch (RuntimeException e) {
            throw new BizException(400, "Docker 配置必须是有效的 JSON 对象");
        }
        return execute(hostId, operator, "save",
            Map.of("content", form.content(), "revision", form.revision()), true);
    }

    public Map<String, Object> restart(Long hostId, String operator, ConfigForm form) {
        validateRevision(form);
        return execute(hostId, operator, "restart", Map.of("revision", form.revision()), true);
    }

    private static void validateRevision(ConfigForm form) {
        if (form == null || form.revision() == null || !form.revision().matches("[a-f0-9]{64}")) {
            throw new BizException(400, "缺少有效的配置版本，请重新读取");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Long hostId, String operator, String action,
                                        Map<String, Object> payload, boolean write) {
        if (write) executor.assertManageable(hostId, operator);
        String encoded = Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(
            Map.of("action", action, "payload", payload)));
        String command = "python3 -c " + ManagedArgs.quote("import base64;exec(base64.b64decode('" + SCRIPT + "'))")
            + " " + ManagedArgs.quote(encoded);
        String raw = write
            ? executor.writeSensitive(hostId, operator, "Docker 配置：" + action,
                ManagedSource.CONTAINER_WRITE, command, action.equals("restart") ? 300 : 180)
            : executor.read(executor.require(hostId, operator), operator, "读取 Docker 配置文件",
                com.aiops.audit.CommandAudit.SOURCE_CONTAINER, command);
        Map<String, Object> result;
        try {
            result = mapper.readValue(raw, Map.class);
        } catch (RuntimeException e) {
            throw new BizException(502, "未能读取 Docker 配置结果，请检查目标主机的 Python 3");
        }
        if (result.containsKey("error")) throw new BizException(502, "Docker 配置操作失败：" + result.get("error"));
        return result;
    }

    private static String script() {
        try (var input = ContainerConfigService.class.getResourceAsStream("/remote/docker_config.py")) {
            if (input == null) throw new IllegalStateException("缺少 Docker 配置脚本");
            return Base64.getEncoder().encodeToString(input.readAllBytes());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法读取 Docker 配置脚本", e);
        }
    }
}
