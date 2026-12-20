package com.aiops.auth;

import com.aiops.common.ApiResponse;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/registration/invitations")
public class RegistrationInvitationController {
    private final RegistrationInvitationService service;
    private final UserRepositories.UserRepo users;
    public RegistrationInvitationController(RegistrationInvitationService service, UserRepositories.UserRepo users) {
        this.service = service; this.users = users;
    }
    @GetMapping
    public ApiResponse<List<RegistrationInvitationService.View>> list(HttpServletRequest req) {
        return ApiResponse.ok(service.list(AuthInterceptor.currentUser(req, users)));
    }
    @PostMapping
    public ApiResponse<RegistrationInvitationService.Issued> issue(HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
        res.setHeader("Cache-Control", "no-store");
        return ApiResponse.ok(service.issue(AuthInterceptor.currentUser(req, users)));
    }
    @PostMapping("/{id}/revoke")
    public ApiResponse<Void> revoke(@PathVariable("id") Long id, HttpServletRequest req) {
        service.revoke(id, AuthInterceptor.currentUser(req, users)); return ApiResponse.ok(null);
    }
}
