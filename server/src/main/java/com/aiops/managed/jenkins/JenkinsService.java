package com.aiops.managed.jenkins;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class JenkinsService {
    public record Request(
            String fingerprint,
            String username,
            String apiToken,
            String job,
            String requestId,
            Long queueId,
            Long buildNumber,
            Integer port,
            String contextPath) {
        public Request(
                String fingerprint,
                String username,
                String apiToken,
                String job,
                String requestId,
                Long queueId,
                Long buildNumber) {
            this(fingerprint, username, apiToken, job, requestId, queueId, buildNumber, 8080, "/");
        }
    }

    private final ManagedExecutor managed;
    private final ObjectMapper json;
    private final String script;

    public JenkinsService(ManagedExecutor managed, ObjectMapper json) throws IOException {
        this.managed = managed;
        this.json = json;
        this.script =
                new ClassPathResource("remote/jenkins_manage.py")
                        .getContentAsString(StandardCharsets.UTF_8);
    }

    public JsonNode invoke(long hostId, String operator, String operation, Request input) {
        if (!Set.of("jobs", "trigger", "queue", "build").contains(operation))
            throw new BizException(400, "不支持的 Jenkins 操作");
        boolean write = "trigger".equals(operation);
        if (write) managed.assertManageable(hostId, operator);
        var host = managed.require(hostId, operator);
        if (input == null
                || host.getHostKeyFp() == null
                || host.getHostKeyFp().isBlank()
                || !host.getHostKeyFp().equals(input.fingerprint()))
            throw new BizException(409, "主机指纹已变化或尚未验证，请在主机管理中重新测试连接");
        if (input.username() == null
                || !input.username().matches("[A-Za-z0-9_.@-]{1,128}")
                || input.apiToken() == null
                || !input.apiToken().matches("[A-Za-z0-9]{16,256}"))
            throw new BizException(400, "请填写 Jenkins 用户名和用户安全设置中生成的 API Token");
        Map<String, Object> payload = new LinkedHashMap<>();
        int port = input.port() == null ? 8080 : input.port();
        if (port < 1 || port > 65535) throw new BizException(400, "Jenkins 本机端口应为1至65535");
        String context = context(input.contextPath());
        payload.put("port", port);
        payload.put("contextPath", context);
        payload.put("operation", operation);
        payload.put("operator", operator);
        payload.put("username", input.username());
        payload.put("apiToken", input.apiToken());
        if (!"jobs".equals(operation)) {
            validateJob(input.job());
            payload.put("job", input.job());
        }
        if ("trigger".equals(operation)) {
            if (input.requestId() == null || !input.requestId().matches("[a-fA-F0-9-]{36}"))
                throw new BizException(400, "缺少有效的防重请求编号");
            payload.put("requestId", input.requestId());
        }
        if ("queue".equals(operation)) payload.put("queueId", positive(input.queueId()));
        if ("build".equals(operation)) payload.put("buildNumber", positive(input.buildNumber()));
        String encoded = Base64.getEncoder().encodeToString(json.writeValueAsBytes(payload));
        byte[] bytes =
                ("python3 - <<'OPSMIND_JENKINS'\nREAD_ONLY="
                                + (!write ? "True" : "False")
                                + "\nPAYLOAD='"
                                + encoded
                                + "'\n"
                                + script
                                + "\nOPSMIND_JENKINS\n")
                        .getBytes(StandardCharsets.UTF_8);
        try {
            String response =
                    write
                            ? managed.runAdminScript(
                                    hostId,
                                    operator,
                                    input.fingerprint(),
                                    host.getTeamId(),
                                    "Jenkins 触发已有任务 " + input.job(),
                                    ManagedSource.JENKINS,
                                    bytes,
                                    45)
                            : managed.runReadScript(
                                    hostId,
                                    operator,
                                    input.fingerprint(),
                                    host.getTeamId(),
                                    "Jenkins 查询 " + operation,
                                    ManagedSource.JENKINS,
                                    bytes,
                                    45);
            var result = json.readTree(response);
            if (result == null || !result.isObject())
                throw new BizException(502, "Jenkins 未返回有效结果，请核对主机上的 Python3 和 Jenkins 服务");
            var out = (ObjectNode) result;
            try {
                managed.assertManageable(hostId, operator);
                out.put("canBuild", true);
                out.put("cannotBuildReason", "");
            } catch (BizException denied) {
                out.put("canBuild", false);
                out.put("cannotBuildReason", denied.getMessage());
            }
            return out;
        } catch (BizException e) {
            String raw = e.getMessage() == null ? "" : e.getMessage();
            String message =
                    raw.contains("JENKINS_AUTH")
                            ? "Jenkins 认证失败，请检查用户名和 API Token"
                            : raw.contains("JENKINS_FORBIDDEN")
                                    ? "Jenkins 未授予当前凭据查看或构建权限，请检查授权（API Token调用无需密码登录）"
                                    : raw.contains("JENKINS_NOT_BUILDABLE")
                                            ? "该任务不可构建或需要参数，本页面只支持已有无参数任务"
                                            : raw.contains("JENKINS_NOT_FOUND")
                                                    ? "Jenkins 任务或队列记录不存在；队列记录可能已过期，请在 Jenkins"
                                                            + " 核对构建历史"
                                                    : raw.contains("JENKINS_REQUEST_CONFLICT")
                                                            ? "该防重编号已绑定其他任务，已拒绝重复操作"
                                                            : "Jenkins"
                                                                  + " 请求未完成，请确认目标主机的本地服务端口、上下文路径、Python3"
                                                                  + " 和 SSH 权限；触发失败后请先核对"
                                                                  + " Jenkins，不要直接重复触发";
            throw new BizException(e.getCode(), message);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static String context(String input) {
        if (input == null || input.isBlank() || "/".equals(input)) return "";
        String value = input.endsWith("/") ? input.substring(0, input.length() - 1) : input;
        if (value.length() > 160
                || !value.matches("/[A-Za-z0-9_-]{1,40}(/[A-Za-z0-9_-]{1,40}){0,3}"))
            throw new BizException(400, "上下文路径应为 / 或 /jenkins 等固定路径，不允许URL、查询参数或路径跳转");
        return value;
    }

    static long positive(Long value) {
        if (value == null || value < 1 || value > Integer.MAX_VALUE)
            throw new BizException(400, "队列或构建编号不合法");
        return value;
    }

    static void validateJob(String job) {
        if (job == null
                || job.length() > 640
                || !job.matches("[A-Za-z0-9_. -]{1,80}(/[A-Za-z0-9_. -]{1,80}){0,7}")
                || Arrays.stream(job.split("/")).anyMatch(s -> s.equals(".") || s.equals("..")))
            throw new BizException(400, "任务名称不受支持，请选择已列出的任务");
    }
}
