package com.aiops.audit;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
/** 审计记录的查询接口。 */
@RestController
@RequestMapping("/api/audits")
public class AuditController {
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

    private final AuditQueryService queryService;
    private final UserRepositories.UserRepo userRepo;
    private final TeamService teamService;
    public AuditController(AuditQueryService queryService, UserRepositories.UserRepo userRepo,
                           TeamService teamService) {
        this.queryService = queryService;
        this.userRepo = userRepo;
        this.teamService = teamService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(
        @RequestParam(defaultValue = "all") String result,
        @RequestParam(defaultValue = "all") String source,
        @RequestParam(required = false) Long hostId,
        @RequestParam(required = false) Long teamId,
        @RequestParam(required = false) String operator,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) String from,
        @RequestParam(required = false) String to,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        HttpServletRequest req) {
        AuditQueryService.Filters filters = new AuditQueryService.Filters(
            result, source, hostId, operator, keyword, parseInstant(from), parseInstant(to));

        // 企业版：按团队筛选。管理员可看任意团队；普通用户只能看自己加入的团队。
        if (teamId != null) {
            SysUser u = AuthInterceptor.currentUser(req, userRepo);
            boolean allowed = u != null && (effectiveAdmin(u)
                || teamService.getUserRoleInTeam(teamId, u.getId()).isPresent());
            if (!allowed) {
                throw new BizException(403, "无权查看该团队的审计记录");
            }
            filters.setTeamId(teamId);
        }

        AuditQueryService.AuditPage p =
            queryService.query(username(req), isAdmin(req), filters, page, size);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", p.getTotal());
        m.put("page", p.getPage());
        m.put("size", p.getSize());
        List<CommandAudit> items = p.getItems();
        List<Map<String, Object>> itemRows = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            itemRows.add(row(items.get(i)));
        }
        m.put("items", itemRows);
        return ApiResponse.ok(m);
    }

    @GetMapping("/stats")
    public ApiResponse<AuditQueryService.Stats> stats(HttpServletRequest req) {
        return ApiResponse.ok(queryService.stats(username(req), isAdmin(req)));
    }

    @GetMapping("/sources")
    public ApiResponse<List<Map<String, Object>>> sources() {
        return ApiResponse.ok(AuditSourceDict.all());
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable Long id, HttpServletRequest req) {
        CommandAudit a = queryService.requireOne(username(req), isAdmin(req), id);
        Map<String, Object> m = new LinkedHashMap<>(row(a));
        m.put("stdout", nullSafe(a.getStdout()));
        m.put("stderr", nullSafe(a.getStderr()));
        return ApiResponse.ok(m);
    }

    private static String username(HttpServletRequest req) {
        return (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
    }

    private boolean isAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        return effectiveAdmin(u);
    }

    static Map<String, Object> row(CommandAudit a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("hostId", a.getHostId());
        m.put("teamId", a.getTeamId());
        m.put("operator", a.getOperator());
        m.put("command", a.getCommand());
        m.put("source", a.getSource());
        // 中文名由后端下发，前端不再各自维护一份映射表
        m.put("sourceLabel", AuditSourceDict.label(a.getSource()));
        m.put("allowed", a.getAllowed() == 1);
        m.put("rejectReason", nullSafe(a.getRejectReason()));
        m.put("exitCode", a.getExitCode() == null ? -1 : a.getExitCode());
        m.put("durationMs", a.getDurationMs() == null ? 0 : a.getDurationMs());
        m.put("createdAt", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString());
        return m;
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

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
