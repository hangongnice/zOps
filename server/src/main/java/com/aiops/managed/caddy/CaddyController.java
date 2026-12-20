package com.aiops.managed.caddy;

import com.aiops.common.*;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/hosts/{hostId}/caddy")
public class CaddyController {
    private final CaddyService service;
    private final UserRepositories.UserRepo users;

    public CaddyController(CaddyService service, UserRepositories.UserRepo users) {
        this.service = service;
        this.users = users;
    }

    private String actor(HttpServletRequest request) {
        var user = AuthInterceptor.currentUser(request, users);
        if (user == null) throw new BizException(401, "请先登录");
        return user.getUsername();
    }

    @GetMapping
    public ApiResponse<?> state(@PathVariable long hostId, HttpServletRequest request) {
        return ApiResponse.ok(service.state(hostId, actor(request)));
    }

    @PostMapping
    public ApiResponse<?> create(
            @PathVariable long hostId,
            @RequestBody CaddyService.Form form,
            HttpServletRequest request) {
        return ApiResponse.ok(service.save(hostId, actor(request), null, form));
    }

    @PutMapping("/{name}")
    public ApiResponse<?> update(
            @PathVariable long hostId,
            @PathVariable String name,
            @RequestBody CaddyService.Form form,
            HttpServletRequest request) {
        return ApiResponse.ok(service.save(hostId, actor(request), name, form));
    }

    @DeleteMapping("/{name}")
    public ApiResponse<?> remove(
            @PathVariable long hostId,
            @PathVariable String name,
            @RequestBody CaddyService.DeleteForm form,
            HttpServletRequest request) {
        return ApiResponse.ok(service.remove(hostId, actor(request), name, form));
    }
}
