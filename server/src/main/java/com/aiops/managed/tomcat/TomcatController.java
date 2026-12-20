package com.aiops.managed.tomcat;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/hosts/{hostId}/tomcat")
public class TomcatController {
    private final TomcatService service;
    private final UserRepositories.UserRepo users;

    public TomcatController(TomcatService service, UserRepositories.UserRepo users) {
        this.service = service;
        this.users = users;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> probe(
            @PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.probe(hostId, actor(req)));
    }

    @PostMapping("/actions")
    public ApiResponse<Map<String, Object>> action(
            @PathVariable Long hostId,
            @RequestBody TomcatService.Action input,
            HttpServletRequest req) {
        return ApiResponse.ok(service.action(hostId, actor(req), input));
    }

    private SysUser actor(HttpServletRequest req) {
        var user = AuthInterceptor.currentUser(req, users);
        if (user == null) throw new BizException(401, "登录状态已失效");
        return user;
    }
}
