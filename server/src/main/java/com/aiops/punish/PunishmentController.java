package com.aiops.punish;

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
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 封禁与处罚：管理员对高危操作账号执行禁用或降权。 */
@RestController
@RequestMapping("/api/punishments")
public class PunishmentController {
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


    private final PunishmentService service;
    private final UserRepositories.UserRepo userRepo;

    public PunishmentController(PunishmentService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public record PunishRequest(Long userId, String kind, tools.jackson.databind.JsonNode hours,
                                tools.jackson.databind.JsonNode permanent, String reason) {
        // 先看 JSON 的原始类型，避免小数被反序列化成整数。
        boolean forever() {
            if (permanent == null || permanent.isNull()) return false;
            if (!permanent.isBoolean()) throw new BizException(400, "请明确选择是否永久限制");
            return permanent.asBoolean();
        }

        Long durationHours() {
            if (hours == null || hours.isNull()) return null;
            if (!hours.isIntegralNumber() || !hours.canConvertToLong())
                throw new BizException(400, "时长必须为正整数小时");
            return hours.asLong();
        }
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(HttpServletRequest req) {
        requireAdmin(req);
        List<UserPunishment> all = service.listActive();
        if (all.isEmpty()) return ApiResponse.ok(List.of());
        var ids = all.stream().map(UserPunishment::getUserId).distinct().toList();
        var users = userRepo.findLabelsByIdIn(ids).stream().collect(java.util.stream.Collectors.toMap(
            UserRepositories.UserRepo.UserLabel::getId, u -> u));
        List<Map<String, Object>> out = new java.util.ArrayList<>(all.size());
        for (UserPunishment p : all) {
            var u = users.get(p.getUserId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("userId", p.getUserId());
            m.put("username", u == null ? ("#" + p.getUserId()) : u.getUsername());
            m.put("nickname", u == null ? "" : u.getNickname());
            m.put("kind", p.getKind());
            m.put("reason", p.getReason());
            m.put("operator", p.getOperator());
            m.put("startAt", p.getStartAt());
            m.put("expireAt", p.getExpireAt());
            m.put("createdAt", p.getCreatedAt());
            out.add(m);
        }
        return ApiResponse.ok(out);
    }

    @PostMapping
    public ApiResponse<UserPunishment> punish(@RequestBody PunishRequest req,
                                              HttpServletRequest httpReq) {
        SysUser admin = requireAdmin(httpReq);
        if (req.userId() == null) {
            throw new BizException(400, "请选择要限制的账号");
        }
        return ApiResponse.ok(service.punish(req.userId(), req.kind(),
            req.durationHours(), req.forever(), req.reason(), admin.getUsername()));
    }

    @PostMapping("/{id}/revoke")
    public ApiResponse<Void> revoke(@PathVariable Long id, HttpServletRequest req) {
        SysUser admin = requireAdmin(req);
        service.revoke(id, admin.getUsername());
        return ApiResponse.ok(null);
    }

    private SysUser requireAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!effectiveAdmin(u)) {
            throw new BizException(403, "仅管理员可设置账号限制");
        }
        return u;
    }
}
