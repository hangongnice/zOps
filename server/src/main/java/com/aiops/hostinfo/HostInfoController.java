package com.aiops.hostinfo;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 主机信息接口；结束进程通过托管写通道单独鉴权与审计。 */
@RestController
@RequestMapping("/api/hosts/{hostId}")
public class HostInfoController {

    private final HostInfoService service;
    private final UserRepositories.UserRepo userRepo;

    public HostInfoController(HostInfoService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping("/processes")
    public ApiResponse<HostInfoModels.ProcessList> processes(@PathVariable Long hostId,
                                                             @RequestParam(defaultValue = "cpu") String sort,
                                                             HttpServletRequest req) {
        return ApiResponse.ok(service.processes(hostId, operator(req).getUsername(), sort));
    }

    @GetMapping("/database-services")
    public ApiResponse<HostInfoService.DatabaseServices> databaseServices(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.databaseServices(hostId, operator(req).getUsername()));
    }

    @GetMapping("/status-details")
    public ApiResponse<HostInfoModels.StatusDetails> statusDetails(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.statusDetails(hostId, operator(req).getUsername()));
    }

    @GetMapping("/disks")
    public ApiResponse<HostInfoModels.DiskList> disks(@PathVariable Long hostId,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.disks(hostId, operator(req).getUsername()));
    }

    @GetMapping("/firewall")
    public ApiResponse<HostInfoModels.FirewallInfo> firewall(@PathVariable Long hostId,
                                                             HttpServletRequest req) {
        return ApiResponse.ok(service.firewall(hostId, operator(req).getUsername()));
    }

    @PostMapping("/processes/{pid}/kill")
    public ApiResponse<Void> kill(@PathVariable Long hostId,
                                  @PathVariable int pid,
                                  @RequestParam(defaultValue = "false") boolean force,
                                  @RequestParam(required = false) String bootId,
                                  @RequestParam(required = false) String startTicks,
                                  HttpServletRequest req) {
        service.killProcess(hostId, operator(req).getUsername(), pid, force, bootId, startTicks);
        return ApiResponse.ok(null);
    }

    @GetMapping("/ssh")
    public ApiResponse<HostInfoModels.SshInfo> ssh(@PathVariable Long hostId,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.ssh(hostId, operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
