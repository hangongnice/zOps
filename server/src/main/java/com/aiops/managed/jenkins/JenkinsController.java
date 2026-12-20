package com.aiops.managed.jenkins;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/hosts/{hostId}/jenkins")
public class JenkinsController {
    private final JenkinsService service;
    private final UserRepositories.UserRepo users;

    public JenkinsController(JenkinsService service, UserRepositories.UserRepo users) {
        this.service = service;
        this.users = users;
    }

    @PostMapping("/{operation:jobs|trigger|queue|build}")
    public ApiResponse<?> invoke(
            @PathVariable long hostId,
            @PathVariable String operation,
            @RequestBody JenkinsService.Request input,
            HttpServletRequest request,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var actor = AuthInterceptor.currentUser(request, users);
        if (actor == null) throw new BizException(401, "请先登录");
        return ApiResponse.ok(service.invoke(hostId, actor.getUsername(), operation, input));
    }
}
