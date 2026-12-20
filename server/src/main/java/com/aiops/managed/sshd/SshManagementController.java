package com.aiops.managed.sshd;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/hosts/{hostId}/ssh-management")
public class SshManagementController {
    private final SshManagementService service;
    private final UserRepositories.UserRepo users;

    public SshManagementController(SshManagementService service, UserRepositories.UserRepo users) {
        this.service = service;
        this.users = users;
    }

    @GetMapping("/{action:state|config|keys|authorized-keys|sessions}")
    public ApiResponse<Map<String, Object>> read(@PathVariable Long hostId, @PathVariable String action,
                                                HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return ApiResponse.ok(service.read(hostId, operator(request), action));
    }

    @PostMapping("/{action:service|setting|save-config|create-key|delete-key|private-key|save-authorized-keys|disconnect}")
    public ApiResponse<Map<String, Object>> write(@PathVariable Long hostId, @PathVariable String action,
                                                 @RequestBody Map<String, Object> payload,
                                                 HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return ApiResponse.ok(service.write(hostId, operator(request), action, payload));
    }

    private String operator(HttpServletRequest request) {
        var user = AuthInterceptor.currentUser(request, users);
        if (user == null) throw new BizException(401, "登录状态已失效，请重新登录");
        return user.getUsername();
    }
}
