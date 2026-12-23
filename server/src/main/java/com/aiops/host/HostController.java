package com.aiops.host;

import lombok.Getter;
import lombok.Setter;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshConnectResult;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
/** 主机的增删改查、连通性检测、手工执行命令、以及该主机的审计列表。 */
@RestController
@RequestMapping("/api/hosts")
public class HostController {
    private static final Logger log = LoggerFactory.getLogger(HostController.class);
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final AuditQueryService auditQuery;
    private final UserRepositories.UserRepo userRepo;
    private final SystemConfigService configService;
    private final DeployGrantService deployGrants;
    private final HostProbeService probeService;
    public HostController(HostService hostService, SshExecutor ssh,
                          CommandGuard guard, AuditQueryService audit,
                          AuditQueryService auditQuery,
                          UserRepositories.UserRepo userRepo,
                          SystemConfigService configService,
                          DeployGrantService deployGrants,
                          HostProbeService probeService) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.auditQuery = auditQuery;
        this.userRepo = userRepo;
        this.configService = configService;
        this.deployGrants = deployGrants;
        this.probeService = probeService;
    }

    @PostMapping
    public ApiResponse<HostService.HostView> create(@Valid @RequestBody HostService.HostRequest req,
                                                    HttpServletRequest httpReq) {
        return ApiResponse.ok(hostService.create(req, operator(httpReq).getUsername()));
    }

    @GetMapping
    public ApiResponse<List<HostService.HostView>> list(HttpServletRequest httpReq) {
        return ApiResponse.ok(hostService.listVisibleViews(operator(httpReq).getUsername()));
    }

    @GetMapping("/{id}")
    public ApiResponse<HostService.HostView> get(@PathVariable Long id,
                                                  HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        // 只读成员也能看详情，但不能执行；执行类接口仍走 assertCanUse。
        return ApiResponse.ok(hostService.getForViewer(id, u.getUsername()));
    }

    @PutMapping("/{id}")
    public ApiResponse<HostService.HostView> update(@PathVariable Long id,
                                                    @Valid @RequestBody HostService.HostRequest req,
                                                    HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        return ApiResponse.ok(hostService.update(id, req, u.getUsername()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        hostService.delete(id, u.getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/probe")
    public ApiResponse<Map<String, Object>> probe(@PathVariable Long id,
                                                  HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        hostService.assertCanUse(hostService.require(id), u.getUsername());
        return ApiResponse.ok(probeService.probeOne(id, u.getUsername()));
    }

    /**
     * 只读取主机指纹，不发送口令。
     *
     * <p>首次登记主机必须先确认指纹，否则 {@code openSession} 会拒绝建连（不发密码），
     * 用户既测不了连接也拿不到指纹。这个接口把「握手时拿到的主机公钥」返回给前端，
     * 由用户自己从可信渠道（云控制台、服务器上的 ssh-keygen -lf）核对后保存。
     */
    @PostMapping("/{id}/fingerprint")
    public ApiResponse<Map<String, Object>> fingerprint(@PathVariable Long id,
                                                        HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        Host h = hostService.require(id);
        // 同上：不能借这个接口去探测别人的主机
        hostService.assertCanManageHost(h, u.getUsername());
        SshConnectResult r = ssh.probeFingerprint(h);
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("ok", r.isConnected());
        m.put("hostKeyType", nullSafe(r.hostKeyType()));
        m.put("hostKeyFp", nullSafe(r.hostKeyFp()));
        m.put("serverVersion", nullSafe(r.serverVersion()));
        m.put("durationMs", r.durationMs());
        m.put("errorMessage", nullSafe(r.errorMessage()));
        // 已保存的指纹（可能是别的），前端据此提示「和已保存的不一致」
        m.put("savedFp", nullSafe(h.getHostKeyFp()));
        m.put("matchesSaved", h.getHostKeyFp() == null
            ? null : h.getHostKeyFp().equals(r.hostKeyFp()));
        return ApiResponse.ok(m);
    }

    /**
     * 保存用户核对过的主机指纹。
     *
     * <p>要求前端把「实际探测到的指纹」一起传上来，与即将保存的值逐字比对：
     * 防止中间有人在请求里改了值，导致保存的其实不是用户确认过的那一份。
     * 这是 TOFU（首次信任）流程里唯一的人为确认点，必须做实。
     */
    @PostMapping("/{id}/fingerprint/confirm")
    public ApiResponse<Map<String, Object>> saveFingerprint(@PathVariable Long id,
                                                            @RequestBody FingerprintRequest body,
                                                            HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        Host h = hostService.require(id);
        hostService.assertCanManageHost(h, u.getUsername());
        if (body == null || body.hostKeyFp() == null || body.hostKeyFp().isBlank()) {
            throw new BizException(400, "请填写要保存的主机指纹");
        }
        String confirmed = body.hostKeyFp().trim();
        if (body.observedFp() != null && !body.observedFp().isBlank()
            && !body.observedFp().trim().equals(confirmed)) {
            throw new BizException(400, "保存的指纹和刚刚探测到的不一致，请重新探测后再确认");
        }
        hostService.confirmFingerprint(id, u.getUsername(),
            body.expectedHost() == null ? h.getHost() : body.expectedHost(),
            body.expectedPort() == null ? h.getPort() : body.expectedPort(), body.hostKeyType(), confirmed);
        audit.recordForHost(h, u.getUsername(), "[主机指纹] " + h.getName() + " " + confirmed,
            CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
        return ApiResponse.ok(Map.of("hostKeyFp", confirmed));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<Map<String, Object>> test(@PathVariable Long id,
                                                 HttpServletRequest httpReq) {
        SysUser u = operator(httpReq);
        Host h = hostService.require(id);
        // 与执行/改/删同一把尺子：不能借测试接口探测别人的主机。
        hostService.assertCanUse(h, u.getUsername());
        h.requireFingerprint();
        String password = hostService.decryptPassword(h);

        // 凭据解不开也要给「连接失败 + 原因」卡片，而不是一个 500。
        // 500「服务端出错了，请稍后重试」对使用者没有任何信息量。
        if (password == null) {
            hostService.recordSshVerification(h, false);
            return ApiResponse.ok(Map.of(
                "connected", false,
                "hostKeyType", nullSafe(h.getHostKeyType()),
                "hostKeyFp", nullSafe(h.getHostKeyFp()),
                "serverVersion", "",
                "osDesc", nullSafe(h.getOsDesc()),
                "durationMs", 0,
                "errorMessage", HostService.CREDENTIAL_BROKEN_HINT,
                "pinningActive", h.getHostKeyFp() != null
            ));
        }

        SshConnectResult r = ssh.testConnect(h, password);
        hostService.recordSshVerification(h, r.isConnected());

        if (r.isConnected()) {
            // Never overwrite the confirmed fingerprint with data from a test connection.
            hostService.recordConnectInfo(id, r.hostKeyType(), null, r.osDesc());
            // 手动测试成功就是一次成功的可达性探测：不写状态的话会一直显示「离线」，
            // 要等下一轮定时探测（默认 2 分钟）才变绿，用户会以为测试没生效。
            hostService.recordProbe(id, true, null);
        } else if (r.errorMessage() != null && !r.errorMessage().isBlank()) {
            // 失败也回写：凭据失效、指纹不符这类问题现在就能在列表上看到，
            // 不必等定时探测。网络抖动导致的失败同样会被下一轮探测纠正。
            hostService.recordProbe(id, false, r.errorMessage());
        }

        return ApiResponse.ok(Map.of(
            "connected", r.isConnected(),
            "hostKeyType", nullSafe(r.hostKeyType()),
            "hostKeyFp", nullSafe(r.hostKeyFp()),
            "serverVersion", nullSafe(r.serverVersion()),
            "osDesc", nullSafe(r.osDesc()),
            "durationMs", r.durationMs(),
            "errorMessage", nullSafe(r.errorMessage()),
            "pinningActive", h.getHostKeyFp() != null
        ));
    }

    /** 保存主机指纹的请求体。 */
    public record FingerprintRequest(
            /** 用户确认要保存的指纹（SHA256:...） */
            String hostKeyFp,
            /** 刚才探测接口返回的那个值；用来防止请求被中途改写 */
            String observedFp,
            String hostKeyType, String expectedHost, Integer expectedPort
    ) {
        @Override public String toString() { return "FingerprintRequest"; }
    }

    public static class ExecRequest {
        @Getter @Setter
        @NotBlank(message = "命令不能为空")
        @Size(max = 2000, message = "命令最长 2000 字符")
        private String command;

        @Getter @Setter
        private Boolean force;

        public ExecRequest() {
        }

        public ExecRequest(String command, Boolean force) {
            this.command = command;
            this.force = force;
        }
    }

    @PostMapping("/{id}/exec")
    public ApiResponse<Map<String, Object>> exec(@PathVariable Long id,
                                                 @Valid @RequestBody ExecRequest req,
                                                 HttpServletRequest httpReq) {
        return new HostExecutionService(hostService, ssh, guard, audit, configService, deployGrants)
            .execute(id, req.getCommand(), req.getForce(), operator(httpReq));
    }

    /** 取当前登录用户；登录态失效直接 401。 */
    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public static class RejectRequest {
        @Getter @Setter
        @NotBlank(message = "命令不能为空")
        @Size(max = 2000, message = "命令最长 2000 字符")
        private String command;

        @Getter @Setter
        @Size(max = 500, message = "理由最长 500 字符")
        private String reason;

        public RejectRequest() {
        }

        public RejectRequest(String command, String reason) {
            this.command = command;
            this.reason = reason;
        }
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(@PathVariable Long id,
                                                   @Valid @RequestBody RejectRequest req,
                                                   HttpServletRequest httpReq) {
        String operator = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        // 写审计条目同样需要主机归属校验，与 exec 使用同一套规则。
        Host host = hostService.require(id);
        hostService.assertCanUse(host, operator);

        String reason = (req.getReason() == null || req.getReason().isBlank())
            ? "未说明理由"
            : req.getReason().trim();

        audit.recordForHost(host, operator, req.getCommand(), CommandAudit.SOURCE_MANUAL,
            false, CommandAudit.REASON_OPERATOR_REJECTED_PREFIX + reason, null, null, null, 0);

        log.info("操作者 {} 拒绝了一条主机命令", operator);

        return ApiResponse.ok(Map.of("recorded", true, "reason", reason));
    }

    /**
     * 某台主机上的命令记录。
     *
     * <p>必须经过 {@code AuditQueryService} 的作用域过滤：若直接按 hostId 查询，
     * 任意登录用户改个 hostId 就能读到他人在该主机上执行过的命令原文
     * （含 stdout/stderr）。此处与列表 / 统计 / 详情共用同一套作用域注入。
     */
    @GetMapping("/{id}/audits")
    public ApiResponse<List<Map<String, Object>>> audits(@PathVariable Long id,
                                                        @RequestParam(defaultValue = "0") int page,
                                                        @RequestParam(defaultValue = "20") int size,
                                                        HttpServletRequest httpReq) {
        SysUser u = AuthInterceptor.currentUser(httpReq, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        String username = u.getUsername();

        AuditQueryService.Filters filters = new AuditQueryService.Filters(
            null, null, id, null, null, null, null);
        // 个人版没有管理员：审计只能看自己的，不能因为库里留着 ADMIN 就看全量
        boolean platformView = !configService.personalMode() && u.isAdmin();
        AuditQueryService.AuditPage result =
            auditQuery.query(username, platformView, filters, page, size);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (CommandAudit a : result.getItems()) {
            rows.add(auditRow(a));
        }

        return ApiResponse.ok(rows);
    }

    static Map<String, Object> auditRow(CommandAudit a) {
        return Map.of(
            "id", a.getId(),
            "operator", a.getOperator(),
            "command", a.getCommand(),
            "source", a.getSource(),
            "allowed", a.getAllowed() == 1,
            "rejectReason", nullSafe(a.getRejectReason()),
            "exitCode", a.getExitCode() == null ? -1 : a.getExitCode(),
            "durationMs", a.getDurationMs() == null ? 0 : a.getDurationMs(),
            "createdAt", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString()
        );
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
