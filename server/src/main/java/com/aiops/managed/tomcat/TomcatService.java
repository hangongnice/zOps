package com.aiops.managed.tomcat;

import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import com.aiops.user.SysUser;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

@Service
public class TomcatService {
    private final ManagedExecutor exec;
    private final DeployGrantService grants;
    private final ObjectMapper json;

    public TomcatService(ManagedExecutor exec, DeployGrantService grants, ObjectMapper json) {
        this.exec = exec;
        this.grants = grants;
        this.json = json;
    }

    public record Action(String unit, String identity, String action, boolean confirmed) {}

    static void validate(Action request) {
        if (request == null
                || !request.confirmed()
                || request.unit() == null
                || !request.unit().matches("tomcat[A-Za-z0-9_.@-]*\\.service")
                || request.unit().length() > 180
                || request.identity() == null
                || !request.identity().matches("[a-f0-9]{64}")
                || !Set.of("start", "stop", "restart")
                        .contains(request.action() == null ? "" : request.action()))
            throw new BizException(400, "请确认受支持实例及启动、停止或重启操作");
    }

    String script(Map<String, String> input) {
        try {
            String source =
                    new ClassPathResource("managed/tomcat_probe.py")
                            .getContentAsString(StandardCharsets.UTF_8);
            String payload =
                    Base64.getEncoder()
                            .encodeToString(
                                    json.writeValueAsString(input)
                                            .getBytes(StandardCharsets.UTF_8));
            return "python3 - "
                    + ManagedArgs.quote(payload)
                    + " <<'OPSMIND_TOMCAT'\n"
                    + source
                    + "\nOPSMIND_TOMCAT";
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Tomcat 探测脚本不可用", e);
        }
    }

    private Map<String, Object> result(String raw, Long hostId, SysUser actor) {
        JsonNode data;
        try {
            data = json.readTree(raw);
        } catch (RuntimeException e) {
            throw new BizException(502, "无法读取 Tomcat 探测结果，请检查 Linux systemd、Python 3 与 SSH 权限");
        }
        if (data == null || data.has("error") || !data.path("instances").isArray())
            throw new BizException(
                    502,
                    data != null && data.has("error")
                            ? data.path("error").asString()
                            : "Tomcat 探测结果无效");
        return Map.of(
                "instances",
                data.path("instances"),
                "detail",
                data.path("detail").asString(),
                "canOperate",
                exec.isEnabled() && grants.canMakeChanges(actor, hostId));
    }

    public Map<String, Object> probe(Long hostId, SysUser actor) {
        var host = exec.require(hostId, actor.getUsername());
        return result(
                exec.read(host, actor.getUsername(), "检测外置 Tomcat", "RUNTIME", script(Map.of())),
                hostId,
                actor);
    }

    public Map<String, Object> action(Long hostId, SysUser actor, Action input) {
        validate(input);
        exec.assertWritable(hostId, actor.getUsername());
        String output =
                exec.write(
                        hostId,
                        actor.getUsername(),
                        "Tomcat " + input.action() + " " + input.unit(),
                        ManagedSource.RUNTIME,
                        script(
                                Map.of(
                                        "unit",
                                        input.unit(),
                                        "identity",
                                        input.identity(),
                                        "action",
                                        input.action())),
                        60);
        return result(output, hostId, actor);
    }
}
