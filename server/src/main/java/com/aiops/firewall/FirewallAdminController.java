package com.aiops.firewall;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 主机防火墙管理。
 *
 * <p>路径挂在 HostInfoController 的 {@code /firewall} 下面会撞路由，
 * 所以这里只映射子路径 {@code /firewall/rules} 与 {@code /firewall/icmp}。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/firewall")
public class FirewallAdminController {

    private final FirewallAdminService service;
    private final UserRepositories.UserRepo userRepo;

    public FirewallAdminController(FirewallAdminService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public record RuleRequest(String action, String protocol, Integer port, String source) {
    }
    public record Removal(String revision, String spec) {}

    public record ForwardRequest(String protocol, Integer srcPort, String destIp, Integer destPort) {
    }

    @GetMapping("/rules")
    public ApiResponse<FirewallModels.State> rules(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.state(hostId, operator(req).getUsername()));
    }

    @PostMapping("/rules")
    public ApiResponse<FirewallModels.State> add(@PathVariable Long hostId,
                                                 @RequestBody RuleRequest body,
                                                 HttpServletRequest req) {
        return ApiResponse.ok(service.addRule(hostId, operator(req).getUsername(),
            body.action(), body.protocol(), body.port(), body.source()));
    }

    @DeleteMapping("/rules/{num}")
    public ApiResponse<FirewallModels.State> remove(@PathVariable Long hostId,
                                                    @PathVariable int num,
                                                    @RequestBody Removal expected,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.deleteRule(hostId, operator(req).getUsername(), num, expected.revision(), expected.spec()));
    }

    @PostMapping("/forwards")
    public ApiResponse<FirewallModels.State> addForward(@PathVariable Long hostId,
                                                        @RequestBody ForwardRequest body,
                                                        HttpServletRequest req) {
        return ApiResponse.ok(service.addForward(hostId, operator(req).getUsername(),
            body.protocol(), body.srcPort(), body.destIp(), body.destPort()));
    }

    @DeleteMapping("/forwards")
    public ApiResponse<FirewallModels.State> removeForward(@PathVariable Long hostId,
                                                           @RequestParam int srcPort,
                                                           @RequestParam(defaultValue = "tcp") String protocol,
                                                           @RequestBody Removal expected,
                                                           HttpServletRequest req) {
        return ApiResponse.ok(service.deleteForward(hostId, operator(req).getUsername(),
            srcPort, protocol, expected.revision(), expected.spec()));
    }

    @PutMapping("/icmp")    public ApiResponse<FirewallModels.State> icmp(@PathVariable Long hostId,
                                                  @RequestParam boolean enabled,
                                                  HttpServletRequest req) {
        return ApiResponse.ok(service.setIcmp(hostId, operator(req).getUsername(), enabled));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
