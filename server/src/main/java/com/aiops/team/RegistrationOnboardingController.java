package com.aiops.team;

import com.aiops.common.ApiResponse;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
public class RegistrationOnboardingController {
    private final RegistrationOnboardingService service;
    private final UserRepositories.UserRepo users;
    public RegistrationOnboardingController(RegistrationOnboardingService service, UserRepositories.UserRepo users) {
        this.service = service; this.users = users;
    }
    @GetMapping("/api/registration/onboarding")
    public ApiResponse<RegistrationOnboardingService.State> state(HttpServletRequest req) {
        return ApiResponse.ok(service.state(AuthInterceptor.currentUser(req, users)));
    }
    public record ApplyRequest(Long teamId) { }
    @PostMapping("/api/registration/onboarding/requests")
    public ApiResponse<Void> apply(@RequestBody ApplyRequest body, HttpServletRequest req) {
        service.apply(body.teamId(), AuthInterceptor.currentUser(req, users)); return ApiResponse.ok(null);
    }
    @GetMapping("/api/teams/{teamId}/join-requests")
    public ApiResponse<List<RegistrationOnboardingService.RequestView>> pending(@PathVariable("teamId") Long teamId, HttpServletRequest req) {
        return ApiResponse.ok(service.pending(teamId, AuthInterceptor.currentUser(req, users)));
    }
    public record ReviewRequest(Boolean approve) { }
    @PostMapping("/api/teams/{teamId}/join-requests/{requestId}/review")
    public ApiResponse<Void> review(@PathVariable("teamId") Long teamId, @PathVariable("requestId") Long requestId,
        @RequestBody ReviewRequest body, HttpServletRequest req) {
        if (body.approve() == null) throw new com.aiops.common.BizException(400, "请选择通过或拒绝");
        service.review(teamId, requestId, body.approve(), AuthInterceptor.currentUser(req, users)); return ApiResponse.ok(null);
    }
}
