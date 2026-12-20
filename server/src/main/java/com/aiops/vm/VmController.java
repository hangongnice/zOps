package com.aiops.vm;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 虚拟机管理接口：列表、详情、启停、删除、改名。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/vms")
public class VmController {

    private final VmService service;
    private final UserRepositories.UserRepo userRepo;
    private final AuthInterceptor auth;

    public VmController(VmService service, UserRepositories.UserRepo userRepo,
                        AuthInterceptor auth) {
        this.service = service;
        this.userRepo = userRepo;
        this.auth = auth;
    }

    /** 虚拟化环境 + 该主机上的全部虚拟机。 */
    @GetMapping
    public ApiResponse<VmModels.Overview> overview(@PathVariable Long hostId,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.overview(hostId, operator(req).getUsername()));
    }

    @GetMapping("/{name}")
    public ApiResponse<VmModels.VmDetail> detail(@PathVariable Long hostId,
                                                 @PathVariable String name,
                                                 HttpServletRequest req) {
        return ApiResponse.ok(service.detail(hostId, name, operator(req).getUsername()));
    }

    /** 新建虚拟机：建磁盘 + 定义域，不自动开机。 */
    @PostMapping
    public ApiResponse<String> create(@PathVariable Long hostId,
                                      @RequestBody VmService.CreateVmRequest body,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.create(hostId, body, operator(req).getUsername()));
    }

    /** 网络、存储池与卷：虚拟机的资源页签一次取回。 */
    @GetMapping("/resources")
    public ApiResponse<VmModels.VmResources> resources(@PathVariable Long hostId,
                                                       HttpServletRequest req) {
        return ApiResponse.ok(service.resources(hostId, operator(req).getUsername()));
    }

    @PostMapping("/resources/networks")
    public ApiResponse<String> createNetwork(@PathVariable Long hostId,
        @RequestBody VmService.CreateNetworkRequest body, HttpServletRequest req) {
        return ApiResponse.ok(service.createNetwork(hostId, body, operator(req).getUsername()));
    }

    @PostMapping("/resources/storages")
    public ApiResponse<String> createPool(@PathVariable Long hostId,
        @RequestBody VmService.CreatePoolRequest body, HttpServletRequest req) {
        return ApiResponse.ok(service.createPool(hostId, body, operator(req).getUsername()));
    }

    public record NetworkAutostart(boolean enabled) {}

    @PostMapping("/resources/networks/{name}/autostart")
    public ApiResponse<String> networkAutostart(@PathVariable Long hostId, @PathVariable String name,
        @RequestBody NetworkAutostart body, HttpServletRequest req) {
        return ApiResponse.ok(service.setNetworkAutostart(hostId, name, body.enabled(), operator(req).getUsername()));
    }

    public record NetworkDescription(String description) {}

    @PostMapping("/resources/networks/{name}/description")
    public ApiResponse<String> networkDescription(@PathVariable Long hostId, @PathVariable String name,
        @RequestBody NetworkDescription body, HttpServletRequest req) {
        return ApiResponse.ok(service.updateNetworkDescription(hostId, name, body.description(), operator(req).getUsername()));
    }

    @DeleteMapping("/resources/networks/{name}")
    public ApiResponse<String> deleteNetwork(@PathVariable Long hostId, @PathVariable String name,
        HttpServletRequest req) {
        return ApiResponse.ok(service.deleteNetwork(hostId, name, operator(req).getUsername()));
    }

    public record ConsoleTicket(String ticket, int port) {
    }

    /**
     * 换一张一次性票据用于建立 VNC 控制台。
     *
     * <p>顺带校验虚拟机确实开着图形控制台：拿不到 VNC 端口就没必要发票据。
     */
    @PostMapping("/{name}/console-ticket")
    public ApiResponse<ConsoleTicket> consoleTicket(@PathVariable Long hostId,
                                                    @PathVariable String name,
                                                    HttpServletRequest req) {
        SysUser user = operator(req);
        int port = service.consolePort(hostId, name, user.getUsername());
        String ticket = auth.issue(user.getUsername(), hostId, System.currentTimeMillis(),
            AuthInterceptor.TicketPurpose.VM_CONSOLE);
        return ApiResponse.ok(new ConsoleTicket(ticket, port));
    }

    /** start / shutdown / reboot / destroy / suspend / resume。 */
    @PostMapping("/{name}/{action}")
    public ApiResponse<String> operate(@PathVariable Long hostId,
                                       @PathVariable String name,
                                       @PathVariable String action,
                                       HttpServletRequest req) {
        return ApiResponse.ok(
            service.operate(hostId, name, action, operator(req).getUsername()));
    }

    @DeleteMapping("/{name}")
    public ApiResponse<String> remove(@PathVariable Long hostId,
                                      @PathVariable String name,
                                      @RequestParam(defaultValue = "false") boolean removeStorage,
                                      HttpServletRequest req) {
        return ApiResponse.ok(
            service.remove(hostId, name, removeStorage, operator(req).getUsername()));
    }

    public record ConfigRequest(int vcpus, int memoryMb) {
    }

    /** 调整 CPU 与内存：写进持久配置，关机状态下修改、下次开机生效。 */
    @PostMapping("/{name}/config")
    public ApiResponse<String> updateConfig(@PathVariable Long hostId,
                                            @PathVariable String name,
                                            @RequestBody ConfigRequest body,
                                            HttpServletRequest req) {
        return ApiResponse.ok(service.updateConfig(hostId, name,
            body == null ? 1 : body.vcpus(),
            body == null ? 1024 : body.memoryMb(),
            operator(req).getUsername()));
    }

    public record ResizeRequest(int diskGb) {
    }

    @PostMapping("/{name}/disks/{target}/resize")
    public ApiResponse<String> resizeDisk(@PathVariable Long hostId,
                                          @PathVariable String name,
                                          @PathVariable String target,
                                          @RequestBody ResizeRequest body,
                                          HttpServletRequest req) {
        return ApiResponse.ok(service.resizeDisk(hostId, name, target,
            body == null ? 1 : body.diskGb(), operator(req).getUsername()));
    }

    /** 删除存储池里的卷（通常是 ISO）。 */
    @DeleteMapping("/volumes")
    public ApiResponse<String> deleteVolume(@PathVariable Long hostId,
                                            @RequestParam String pool,
                                            @RequestParam String volume,
                                            HttpServletRequest req) {
        return ApiResponse.ok(service.deleteVolume(hostId, pool, volume,
            operator(req).getUsername()));
    }

    @GetMapping("/{name}/snapshots")    public ApiResponse<java.util.List<VmModels.VmSnapshot>> snapshots(@PathVariable Long hostId,
                                                                      @PathVariable String name,
                                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.snapshots(hostId, name, operator(req).getUsername()));
    }

    public record SnapshotRequest(String name, String description) {
    }

    @PostMapping("/{name}/snapshots")
    public ApiResponse<String> createSnapshot(@PathVariable Long hostId,
                                              @PathVariable String name,
                                              @RequestBody SnapshotRequest body,
                                              HttpServletRequest req) {
        return ApiResponse.ok(service.createSnapshot(hostId, name,
            body == null ? null : body.name(),
            body == null ? null : body.description(),
            operator(req).getUsername()));
    }

    @PostMapping("/{name}/snapshots/{snap}/revert")
    public ApiResponse<String> revertSnapshot(@PathVariable Long hostId,
                                              @PathVariable String name,
                                              @PathVariable String snap,
                                              HttpServletRequest req) {
        return ApiResponse.ok(service.revertSnapshot(hostId, name, snap,
            operator(req).getUsername()));
    }

    @DeleteMapping("/{name}/snapshots/{snap}")
    public ApiResponse<String> deleteSnapshot(@PathVariable Long hostId,
                                              @PathVariable String name,
                                              @PathVariable String snap,
                                              HttpServletRequest req) {
        return ApiResponse.ok(service.deleteSnapshot(hostId, name, snap,
            operator(req).getUsername()));
    }

    public record RenameRequest(String newName) {
    }

    @PostMapping("/{name}/rename")
    public ApiResponse<String> rename(@PathVariable Long hostId,
                                      @PathVariable String name,
                                      @RequestBody RenameRequest body,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.rename(hostId, name,
            body == null ? null : body.newName(), operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
