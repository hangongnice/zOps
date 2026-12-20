package com.aiops.gateway;

import com.aiops.common.*;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/message-gateway")
public class GatewayController {
    private final GatewayService service;
    private final UserRepositories.UserRepo users;
    private final GatewayHomePush homePush;
    public GatewayController(GatewayService service,UserRepositories.UserRepo users,GatewayHomePush homePush) {
        this.service=service; this.users=users; this.homePush=homePush;
    }
    private Long owner(HttpServletRequest request) {
        var u=AuthInterceptor.currentUser(request,users);
        if (u==null || !Integer.valueOf(1).equals(u.getStatus())) throw new BizException(403,"账号不可用");
        return u.getId();
    }
    @GetMapping public ApiResponse<List<GatewayService.View>> list(HttpServletRequest request) {
        return ApiResponse.ok(service.list(owner(request)));
    }
    @GetMapping("/deliveries") public ApiResponse<List<GatewayHomePush.Receipt>> deliveries(HttpServletRequest request) {
        return ApiResponse.ok(homePush.recent(owner(request)));
    }
    @PutMapping("/{provider}") public ApiResponse<GatewayService.View> save(HttpServletRequest request,@PathVariable String provider,
            @RequestBody GatewayService.Settings settings) { return ApiResponse.ok(service.save(owner(request),provider,settings)); }
    @DeleteMapping("/{provider}") public ApiResponse<Void> remove(HttpServletRequest request,@PathVariable String provider) {
        service.remove(owner(request),provider); return ApiResponse.ok(null);
    }
}
