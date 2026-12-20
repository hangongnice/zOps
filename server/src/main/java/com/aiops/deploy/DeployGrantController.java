package com.aiops.deploy;

import lombok.Getter;
import lombok.Setter;

import com.aiops.audit.CommandAudit;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 部署权限：普通用户申请、查状态；管理员审批、直接授予、收回。 */
@RestController
@RequestMapping("/api/deploy")
public class DeployGrantController {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private final DeployGrantService grants;
    private final UserRepositories.UserRepo userRepo;
    private final AuditQueryService audit;
    private final com.aiops.notice.NoticeService notices;

    private com.aiops.host.HostService hostService;
    private com.aiops.config.SystemConfigService config;

    public DeployGrantController(DeployGrantService grants,
                                 UserRepositories.UserRepo userRepo,
                                 AuditQueryService audit,
                                 com.aiops.notice.NoticeService notices) {
        this.grants = grants;
        this.userRepo = userRepo;
        this.audit = audit;
        this.notices = notices;
    }

    /** 可选注入：单测装配时不带这两个服务。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostService(com.aiops.host.HostService hostService) {
        this.hostService = hostService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConfig(com.aiops.config.SystemConfigService config) {
        this.config = config;
    }

    // ==================== 普通用户 ====================

    /**
     * 平台级部署审批已取消：写权限改由「主机归属 + 所属团队当前角色」逐台判定。
     *
     * <p>这个接口只为兼容旧前端保留字段形状（hasGrant 恒 true、approvalRequired 恒 false）；
     * 新前端不再据它拦操作，真正能不能写由各写入口自己校验。
     */
    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> status(HttpServletRequest http) {
        requireUser(http);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hasGrant", true);
        m.put("approvalRequired", false);
        m.put("pending", false);
        m.put("latest", null);
        m.put("assetScopeEnabled", config != null && config.fortressAssetScope());
        m.put("deprecated", true);
        return ApiResponse.ok(m);
    }

    /** 已停用：不再接受平台级部署申请。历史记录保留供审计，不删除。 */
    @PostMapping("/grants")
    public ApiResponse<Map<String, Object>> request(@RequestBody RequestBodyPayload req,
                                                    HttpServletRequest http) {
        requireUser(http);
        throw new BizException(410, "平台部署审批已取消，请使用你获准的资产，或在所属团队内发起审批");
    }

    @GetMapping("/grants/mine")
    public ApiResponse<List<Map<String, Object>>> mine(HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(grants.mine(u.getId()).stream().map(this::view).toList());
    }

    // ==================== 管理员 ====================

    @GetMapping("/admin/grants")
    public ApiResponse<List<Map<String, Object>>> adminList(
        @RequestParam(required = false, defaultValue = "PENDING") String status,
        HttpServletRequest http) {
        requireAdmin(http);
        return ApiResponse.ok(grants.listByStatus(status).stream().map(this::view).toList());
    }

    /** 已停用：不能再批准新的平台级部署授权，旧的全局/永久授权就此冻结。 */
    @PostMapping("/admin/grants/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(@PathVariable Long id,
                                                    @RequestBody ApprovePayload req,
                                                    HttpServletRequest http) {
        requireAdmin(http);
        throw new BizException(410, "平台部署审批已取消，历史记录仅供审计查询");
    }

    @PostMapping("/admin/grants/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(@PathVariable Long id,
                                                   @RequestBody ApprovePayload req,
                                                   HttpServletRequest http) {
        SysUser admin = requireAdmin(http);
        DeployGrant g = grants.reject(id, admin.getUsername(), req == null ? null : req.getNote());
        record(http, "[部署权限] 拒绝申请 #" + id, false);
        notices.pushText(g.getUserId(), "部署权限申请被拒绝",
            req == null ? null : req.getNote(),
            com.aiops.notice.AppNotice.TYPE_DEPLOY_GRANT);
        return ApiResponse.ok(view(g));
    }

    @PostMapping("/admin/grants/{id}/revoke")
    public ApiResponse<Map<String, Object>> revoke(@PathVariable Long id, HttpServletRequest http) {
        SysUser admin = requireAdmin(http);
        DeployGrant g = grants.revoke(id, admin.getUsername());
        record(http, "[部署权限] 收回授权 #" + id + "（用户 " + g.getUserId() + "）", true);
        notices.pushText(g.getUserId(), "部署权限已收回",
            "如需继续部署，请重新提交申请。",
            com.aiops.notice.AppNotice.TYPE_DEPLOY_GRANT);
        return ApiResponse.ok(view(g));
    }

    /** 已停用：不再直接授予永久部署权限。 */
    @PostMapping("/admin/users/{userId}/grant")
    public ApiResponse<Map<String, Object>> grantDirectly(@PathVariable Long userId,
                                                          @RequestBody ApprovePayload req,
                                                          HttpServletRequest http) {
        requireAdmin(http);
        throw new BizException(410, "平台部署审批已取消，历史记录仅供审计查询");
    }

    /** 待审批数量：侧栏「部署权限」入口的红点。 */
    @GetMapping("/admin/pending-count")
    public ApiResponse<Map<String, Object>> pendingCount(HttpServletRequest http) {
        requireAdmin(http);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", grants.pending().size());
        return ApiResponse.ok(m);
    }

    /** 当前持有有效部署授权的用户 id 列表，供管理台批量显示状态。 */
    @GetMapping("/admin/valid-users")
    public ApiResponse<List<Long>> validUsers(HttpServletRequest http) {
        requireAdmin(http);
        return ApiResponse.ok(grants.validUserIds());
    }

    /** 按用户收回全部有效授权（管理台「收回」按钮）。 */
    @PostMapping("/admin/users/{userId}/revoke")
    public ApiResponse<Map<String, Object>> revokeByUser(@PathVariable Long userId,
                                                         HttpServletRequest http) {
        SysUser admin = requireAdmin(http);
        int n = grants.revokeAllForUser(userId, admin.getUsername());
        record(http, "[部署权限] 收回用户 " + userId + " 的授权（" + n + " 条）", true);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("revoked", n);
        return ApiResponse.ok(m);
    }

    // ==================== 内部 ====================

    /** hours <= 0 表示永久。 */
    private Instant expiry(Integer hours) {
        return hours == null || hours <= 0
            ? null
            : Instant.now().plus(hours, ChronoUnit.HOURS);
    }

    private Map<String, Object> view(DeployGrant g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.getId());
        m.put("userId", g.getUserId());
        m.put("status", g.getStatus());
        m.put("purpose", g.getPurpose());
        m.put("requestedStart", g.getRequestedStart());
        m.put("requestedHours", g.getRequestedHours());
        m.put("planText", g.getPlanText());
        m.put("requestedAt", g.getRequestedAt());
        m.put("reviewedBy", g.getReviewedBy());
        m.put("reviewedAt", g.getReviewedAt());
        m.put("reviewNote", g.getReviewNote());
        m.put("expiresAt", g.getExpiresAt());
        m.put("scope", g.getScope());
        m.put("hostIds", new java.util.ArrayList<>(g.hostIdSet()));
        m.put("valid", g.isValidAt(Instant.now()));
        return m;
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private SysUser requireAdmin(HttpServletRequest req) {
        SysUser u = requireUser(req);
        if (!effectiveAdmin(u)) {
            throw new BizException(403, "只有管理员可以审批部署权限");
        }
        return u;
    }

    private void record(HttpServletRequest req, String action, boolean allowed) {
        try {
            SysUser u = requireUser(req);
            audit.record(null, u.getUsername(), action, CommandAudit.SOURCE_SYSTEM,
                allowed, null, null, null, null, 0);
        } catch (RuntimeException e) {
            // 审计失败不能影响已经成功的授权动作
        }
    }

    public static class RequestBodyPayload {
        @Getter @Setter
        private String purpose;
        @Getter @Setter
        private String planText;
        /** ISO-8601 时间；空表示尽快。 */
        @Getter @Setter
        private String requestedStart;
        /** 期望小时数；空或 0 表示由管理员决定。 */
        @Getter @Setter
        private Integer requestedHours;

        /** 授权范围：空 = 全部主机；非空 = 仅这些主机。 */
        @Getter @Setter
        private java.util.List<Long> hostIds;
    }

    public static class ApprovePayload {
        @Getter @Setter
        private Integer hours;
        @Getter @Setter
        private String note;
    }
}
