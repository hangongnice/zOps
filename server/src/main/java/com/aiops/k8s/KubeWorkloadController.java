package com.aiops.k8s;

import com.aiops.common.*;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/k8s/clusters/{cid}/workloads")
public class KubeWorkloadController {
    private final KubeWorkloads service;
    private final UserRepositories.UserRepo users;

    public KubeWorkloadController(KubeWorkloads service, UserRepositories.UserRepo users) {
        this.service = service;
        this.users = users;
    }

    private SysUser actor(HttpServletRequest req) {
        var u = AuthInterceptor.currentUser(req, users);
        if (u == null) throw new BizException(401, "请先登录");
        return u;
    }

    @GetMapping
    public ApiResponse<?> list(
            @PathVariable long cid, @RequestParam String namespace, HttpServletRequest req) {
        return ApiResponse.ok(service.list(cid, namespace, actor(req)));
    }

    @GetMapping("/policy")
    public ApiResponse<?> policy(
            @PathVariable long cid, @RequestParam String namespace, HttpServletRequest req) {
        return ApiResponse.ok(service.policy(cid, namespace, actor(req)));
    }

    @PostMapping
    public ApiResponse<?> submit(
            @PathVariable long cid,
            @RequestBody KubeWorkloads.Request input,
            HttpServletRequest req) {
        return ApiResponse.ok(service.submit(cid, input, actor(req)));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<?> approve(
            @PathVariable long cid, @PathVariable long id, HttpServletRequest req) {
        return ApiResponse.ok(service.approve(cid, id, actor(req)));
    }

    @PostMapping("/{id}/verify")
    public ApiResponse<?> verify(
            @PathVariable long cid, @PathVariable long id, HttpServletRequest req) {
        return ApiResponse.ok(service.verify(cid, id, actor(req)));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<?> cancel(
            @PathVariable long cid, @PathVariable long id, HttpServletRequest req) {
        return ApiResponse.ok(service.cancel(cid, id, actor(req)));
    }
}
