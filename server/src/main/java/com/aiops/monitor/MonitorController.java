package com.aiops.monitor;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 监控总览接口：所有可见主机的状态与最新指标。 */
@RestController
@RequestMapping("/api/monitor")
public class MonitorController {

    private final MonitorService service;
    private final UserRepositories.UserRepo userRepo;

    public MonitorController(MonitorService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping("/trend")
    public ApiResponse<MonitorService.Trend> trend(HttpServletRequest req,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "1") int hours) {
        SysUser user = AuthInterceptor.currentUser(req, userRepo);
        if (user == null) throw new BizException(401, "登录状态已失效，请重新登录");
        return ApiResponse.ok(service.trend(user.getUsername(), hours));
    }

    @GetMapping("/live")
    public ApiResponse<MonitorService.LiveSnapshot> live(HttpServletRequest req,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") long after) {
        SysUser user = AuthInterceptor.currentUser(req, userRepo);
        if (user == null) throw new BizException(401, "登录状态已失效，请重新登录");
        return ApiResponse.ok(service.live(user.getUsername(), after));
    }

    @GetMapping("/summary")
    public ApiResponse<MonitorService.MonitorSummary> summary(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return ApiResponse.ok(service.summary(u.getUsername()));
    }
}
