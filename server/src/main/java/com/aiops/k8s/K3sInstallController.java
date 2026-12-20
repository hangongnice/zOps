package com.aiops.k8s;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import static com.aiops.k8s.K3sInstallation.*;

@RestController
@RequestMapping("/api/k8s/install")
class K3sInstallController {
    private final K3sInstallation service;
    private final UserRepo users;
    private final K3sDetection detection;
    private final K3sNetworkDiscovery networks;
    K3sInstallController(K3sInstallation service, UserRepo users, K3sDetection detection, K3sNetworkDiscovery networks) {
        this.service = service;
        this.users = users;
        this.detection = detection;
        this.networks = networks;
    }
    private SysUser actor(HttpServletRequest req) {
        var u = AuthInterceptor.currentUser(req, users);
        if (u == null) throw new BizException(401, "请重新登录");
        return u;
    }
    @GetMapping("/options") ApiResponse<Options> options(HttpServletRequest req) {
        actor(req);
        return ApiResponse.ok(service.options());
    }
    @GetMapping("/hosts/{hostId}/detection") ApiResponse<K3sDetection.Detection> detection(@PathVariable long hostId, HttpServletRequest req) {
        return ApiResponse.ok(detection.detect(hostId, actor(req).getUsername()));
    }
    @GetMapping("/hosts/{hostId}/network")
    ApiResponse<K3sNetworkDiscovery.Inventory> network(@PathVariable long hostId, HttpServletRequest req) {
        return ApiResponse.ok(networks.discover(hostId, actor(req).getUsername()));
    }
    @PostMapping("/precheck") ApiResponse<Check> precheck(@RequestBody Plan plan, HttpServletRequest req) {
        return ApiResponse.ok(service.precheck(plan, actor(req)));
    }
    @GetMapping("/jobs") ApiResponse<List<JobView>> list(HttpServletRequest req) {
        return ApiResponse.ok(service.list(actor(req)));
    }
    @PostMapping("/jobs") ApiResponse<JobView> create(@RequestBody Plan plan, HttpServletRequest req) {
        return ApiResponse.ok(service.create(plan, actor(req)));
    }
    @GetMapping("/jobs/{id}") ApiResponse<JobView> get(@PathVariable String id, HttpServletRequest req) {
        return ApiResponse.ok(service.get(id, actor(req)));
    }
    @PostMapping("/jobs/{id}/network-check")
    ApiResponse<List<Finding>> verifyNetwork(@PathVariable String id, HttpServletRequest req) {
        return ApiResponse.ok(service.verifyTransport(id,actor(req)));
    }
    @PostMapping("/jobs/{id}/retry/{hostId}") ApiResponse<JobView> retry(@PathVariable String id, @PathVariable long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.retry(id, hostId, actor(req)));
    }
    @PostMapping("/jobs/{id}/join/precheck") ApiResponse<NodeView> checkJoin(@PathVariable String id, @RequestBody NodeInput n, HttpServletRequest req) {
        return ApiResponse.ok(service.checkJoin(id, n, actor(req)));
    }
    @PostMapping("/jobs/{id}/join") ApiResponse<JobView> join(@PathVariable String id, @RequestBody NodeInput n, HttpServletRequest req) {
        return ApiResponse.ok(service.join(id, n, actor(req)));
    }
    @PostMapping("/jobs/{id}/cancel") ApiResponse<JobView> cancel(@PathVariable String id, HttpServletRequest req) {
        return ApiResponse.ok(service.cancel(id, actor(req)));
    }
}
