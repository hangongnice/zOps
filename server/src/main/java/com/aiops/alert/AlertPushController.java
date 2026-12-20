package com.aiops.alert;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/alerts/push-settings")
public class AlertPushController {
    private final AlertPushService service;
    private final UserRepositories.UserRepo users;
    public AlertPushController(AlertPushService service, UserRepositories.UserRepo users) { this.service=service; this.users=users; }
    private Long owner(HttpServletRequest request) {
        var u=AuthInterceptor.currentUser(request,users);
        if(u==null || !Integer.valueOf(1).equals(u.getStatus())) throw new BizException(403,"账号不可用");
        return u.getId();
    }
    @GetMapping public ApiResponse<AlertPushService.Settings> get(HttpServletRequest request) {
        return ApiResponse.ok(service.settings(owner(request)));
    }
    @PutMapping public ApiResponse<AlertPushService.Settings> save(HttpServletRequest request,@RequestBody AlertPushService.Form form) {
        return ApiResponse.ok(service.save(owner(request),form));
    }
}
