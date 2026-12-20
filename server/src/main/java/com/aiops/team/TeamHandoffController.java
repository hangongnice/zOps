package com.aiops.team;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/team-handoffs")
public class TeamHandoffController {
    private final TeamHandoffService service;
    private final UserRepositories.UserRepo users;

    public TeamHandoffController(TeamHandoffService service, UserRepositories.UserRepo users) {
        this.service = service; this.users = users;
    }

    public record CreateRequest(@NotNull Long sessionId, @NotNull Long reportId, @NotNull Long recipientId,
                                @NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 128) String> evidenceCallIds,
                                @NotBlank @Size(max = 1000) String nextStep) {}

    @GetMapping("/options")
    public ApiResponse<TeamHandoffService.Options> options(@RequestParam Long sessionId, @RequestParam Long reportId,
                                                           HttpServletRequest req) {
        return ApiResponse.ok(service.options(sessionId, reportId, user(req)));
    }
    @PostMapping
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody CreateRequest body, HttpServletRequest req) {
        return ApiResponse.ok(service.create(body.sessionId(), body.reportId(), body.recipientId(),
            body.evidenceCallIds(), body.nextStep(), user(req)));
    }
    @GetMapping("/team/{teamId}")
    public ApiResponse<List<Map<String, Object>>> list(@PathVariable Long teamId, HttpServletRequest req) {
        return ApiResponse.ok(service.list(teamId, user(req)));
    }
    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> get(@PathVariable Long id, HttpServletRequest req) {
        return ApiResponse.ok(service.get(id, user(req)));
    }
    @PostMapping("/{id}/accept")
    public ApiResponse<Map<String, Object>> accept(@PathVariable Long id, HttpServletRequest req) {
        return ApiResponse.ok(service.accept(id, user(req)));
    }
    @PostMapping("/{id}/review")
    public ApiResponse<Map<String, Object>> review(@PathVariable Long id, HttpServletRequest req) {
        return ApiResponse.ok(service.review(id, user(req)));
    }
    private SysUser user(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, users);
        if (u == null) throw new BizException(401, "登录状态已失效，请重新登录");
        return u;
    }
}
