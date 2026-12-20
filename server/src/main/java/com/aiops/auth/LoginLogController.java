package com.aiops.auth;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 登录日志：管理员看全部，普通用户只看自己的。
 *
 * <p>这个接口喂两处界面：「访问日志」（面板自身的登录记录）与「登录日志」
 * （按人看到的登录历史）。字段刻意给全（IP / UA / 设备名 / 状态 / 时间），
 * 前端不再需要二次拼装。
 */
@RestController
@RequestMapping("/api/login-logs")
public class LoginLogController {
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


    private final LoginLogService service;
    private final UserRepositories.UserRepo userRepo;

    public LoginLogController(LoginLogService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public record View(Long id, String username, String ip, String userAgent, String uaName,
                       String address, boolean success, String reason, String createdAt) {
    }

    /**
     * 分页查询。
     *
     * @param status all / success / failed
     * @param from    ISO-8601 起始时间（含）
     * @param to      ISO-8601 结束时间（含）
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> page(@RequestParam(defaultValue = "all") String status,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to,
                                                 @RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "20") int size,
                                                 HttpServletRequest req) {
        SysUser u = requireUser(req);
        // 普通用户只能看自己：不加这个约束，分页就会把别人的记录页码算进来
        String only = effectiveAdmin(u) ? null : u.getUsername();
        Page<LoginLog> result = service.search(only, status, keyword,
            parseInstant(from), parseInstant(to), page, size);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (LoginLog x : result.getContent()) {
            rows.add(row(x));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", result.getTotalElements());
        m.put("page", result.getNumber());
        m.put("size", result.getSize());
        m.put("items", rows);
        return ApiResponse.ok(m);
    }

    /** 兼容旧调用方：不分页的最近 200 条。 */
    @GetMapping("/recent")
    public ApiResponse<List<View>> recent(HttpServletRequest req) {
        SysUser u = requireUser(req);
        List<LoginLog> all = service.recent();
        return ApiResponse.ok(all.stream()
            .filter(x -> effectiveAdmin(u) || x.getUsername().equals(u.getUsername()))
            .map(LoginLogController::toView)
            .toList());
    }

    private static Map<String, Object> row(LoginLog x) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", x.getId());
        m.put("username", x.getUsername());
        m.put("ip", x.getIp());
        m.put("userAgent", x.getUserAgent());
        m.put("uaName", x.getUaName());
        m.put("address", x.getAddress());
        m.put("success", x.getSuccess() != null && x.getSuccess() == 1);
        m.put("reason", x.getReason());
        m.put("createdAt", x.getCreatedAt() == null ? null : x.getCreatedAt().toString());
        return m;
    }

    private static View toView(LoginLog x) {
        return new View(x.getId(), x.getUsername(), x.getIp(), x.getUserAgent(), x.getUaName(),
            x.getAddress(),
            x.getSuccess() != null && x.getSuccess() == 1, x.getReason(),
            x.getCreatedAt() == null ? null : x.getCreatedAt().toString());
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private static Instant parseInstant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(400, "时间格式不对，应为 ISO-8601，例如 2026-10-15T00:00:00Z");
        }
    }
}
