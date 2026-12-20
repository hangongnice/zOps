package com.aiops.managed.disk;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 磁盘分区表编辑与挂载。
 *
 * <p>与 {@code HostInfoController#disks} 的分工：那边是 {@code df} + {@code lsblk} 的只读视图，
 * 这边做分区与挂载。<b>不提供格式化</b> —— 那是唯一一个点一下就没有退路、且平台
 * 无法替用户判断数据价值的动作。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/disk-managed")
public class DiskManagedController {

    private final DiskManagedService service;
    private final UserRepositories.UserRepo userRepo;

    public DiskManagedController(DiskManagedService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<DiskManagedService.DiskState> state(@PathVariable Long hostId,
                                                           HttpServletRequest req) {
        return ApiResponse.ok(service.state(hostId, operator(req).getUsername()));
    }

    /**
     * 在空盘上建分区。已经有分区表的盘会被拒绝（409）。
     *
     * @param sizeMb 0 或省略表示占满整盘
     */
    @PostMapping("/partitions")
    public ApiResponse<DiskManagedService.DiskState> createPartition(
        @PathVariable Long hostId,
        @RequestBody CreatePartitionBody body,
        HttpServletRequest req) {
        return ApiResponse.ok(service.createPartition(hostId, operator(req).getUsername(),
            body.device(), body.sizeMb()));
    }

    @PostMapping("/mounts")
    public ApiResponse<DiskManagedService.DiskState> mount(
        @PathVariable Long hostId,
        @RequestBody MountBody body,
        HttpServletRequest req) {
        return ApiResponse.ok(service.mount(hostId, operator(req).getUsername(),
            body.device(), body.mountPoint(), body.autoMount()));
    }

    @DeleteMapping("/mounts")
    public ApiResponse<DiskManagedService.DiskState> unmount(
        @PathVariable Long hostId,
        @RequestParam String mountPoint,
        HttpServletRequest req) {
        return ApiResponse.ok(service.unmount(hostId, operator(req).getUsername(), mountPoint));
    }

    public record CreatePartitionBody(String device, Long sizeMb) {
    }

    public record MountBody(String device, String mountPoint, boolean autoMount) {
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
