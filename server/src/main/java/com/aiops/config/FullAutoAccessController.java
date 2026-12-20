package com.aiops.config;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 团队版「全自动完全放行」权限申请与平台管理员审批接口。 */
@RestController
@RequestMapping("/api/full-auto-access")
public class FullAutoAccessController {

    private final FullAutoAccessService service;
    private final UserRepositories.UserRepo userRepo;
    private final IdentityPolicy identity;

    public FullAutoAccessController(FullAutoAccessService service,
                                    UserRepositories.UserRepo userRepo,
                                    IdentityPolicy identity) {
        this.service = service;
        this.userRepo = userRepo;
        this.identity = identity;
    }

    public record SubmitPayload(String reason, Integer requestedHours) {}
    public record ReviewPayload(Integer hours, String note) {}

    @GetMapping("/my")
    public ApiResponse<Map<String, Object>> my(HttpServletRequest req) {
        SysUser user = requireUser(req);
        Map<String, Object> m = new LinkedHashMap<>(service.summaryFor(user));
        m.put("history", service.listMine(user.getId()).stream().map(service::toView).toList());
        return ApiResponse.ok(m);
    }

    @PostMapping("/requests")
    public ApiResponse<Map<String, Object>> submit(@RequestBody SubmitPayload body,
                                                   HttpServletRequest req) {
        SysUser user = requireUser(req);
        FullAutoAccessRequest created = service.submit(
            user,
            body == null ? null : body.reason(),
            body == null ? null : body.requestedHours());
        return ApiResponse.ok(service.toView(created));
    }

    @PostMapping("/requests/{id}/cancel")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable Long id,
                                                   HttpServletRequest req) {
        SysUser user = requireUser(req);
        return ApiResponse.ok(service.toView(service.cancel(id, user)));
    }

    @GetMapping("/admin/requests")
    public ApiResponse<Map<String, Object>> adminList(
            @RequestParam(required = false, defaultValue = "ALL") String status,
            HttpServletRequest req) {
        requirePlatformAdmin(req);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pendingCount", service.pendingCount());
        m.put("items", service.listAll(status).stream().map(service::toView).toList());
        return ApiResponse.ok(m);
    }

    @PostMapping("/admin/requests/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(@PathVariable Long id,
                                                    @RequestBody(required = false) ReviewPayload body,
                                                    HttpServletRequest req) {
        SysUser admin = requirePlatformAdmin(req);
        return ApiResponse.ok(service.toView(service.approve(
            id, admin, body == null ? null : body.hours(), body == null ? null : body.note())));
    }

    @PostMapping("/admin/requests/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(@PathVariable Long id,
                                                   @RequestBody(required = false) ReviewPayload body,
                                                   HttpServletRequest req) {
        SysUser admin = requirePlatformAdmin(req);
        return ApiResponse.ok(service.toView(service.reject(
            id, admin, body == null ? null : body.note())));
    }

    @PostMapping("/admin/requests/{id}/revoke")
    public ApiResponse<Map<String, Object>> revoke(@PathVariable Long id,
                                                   @RequestBody(required = false) ReviewPayload body,
                                                   HttpServletRequest req) {
        SysUser admin = requirePlatformAdmin(req);
        return ApiResponse.ok(service.toView(service.revoke(
            id, admin, body == null ? null : body.note())));
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private SysUser requirePlatformAdmin(HttpServletRequest req) {
        SysUser u = requireUser(req);
        if (!identity.isPlatformAdmin(u)) {
            throw new BizException(403, "只有团队版平台管理员可以审批全自动完全放行权限");
        }
        return u;
    }
}
