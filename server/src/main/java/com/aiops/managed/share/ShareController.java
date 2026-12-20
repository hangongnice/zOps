package com.aiops.managed.share;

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
import org.springframework.web.bind.annotation.RestController;

/**
 * 文件共享（SMB / WebDAV / FTP）。
 *
 * <p>和 {@code SshdManagedController} 一样，写入口单独成一个控制器，
 * 让「哪些接口会改目标机」在路由表上一眼可辨。所有命令走
 * {@link com.aiops.managed.ManagedExecutor}，参数逐个过
 * {@link com.aiops.managed.ManagedArgs}。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/shares")
public class ShareController {

    private final ShareService service;
    private final UserRepositories.UserRepo userRepo;

    public ShareController(ShareService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    /** 三类共享的安装/运行状态。 */
    @GetMapping
    public ApiResponse<ShareModels.Status> status(@PathVariable Long hostId,
                                                  HttpServletRequest req) {
        return ApiResponse.ok(service.status(hostId, operator(req).getUsername()));
    }

    @PostMapping("/{kind}/install")
    public ApiResponse<ShareModels.Status> install(@PathVariable Long hostId, @PathVariable String kind,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.install(hostId, operator(req).getUsername(), ShareKind.parse(kind)));
    }

    /** 某一类的共享项列表。 */
    @GetMapping("/{kind}/entries")
    public ApiResponse<ShareModels.Entries> entries(@PathVariable Long hostId,
                                                    @PathVariable String kind,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.entries(hostId, operator(req).getUsername(),
            ShareKind.parse(kind)));
    }

    /** 新建共享项。FTP 会明确拒绝（不支持从平台建账号）。 */
    @PostMapping("/{kind}/entries")
    public ApiResponse<ShareModels.Entries> create(@PathVariable Long hostId,
                                                   @PathVariable String kind,
                                                   @RequestBody ShareModels.Form form,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.createEntry(hostId, operator(req).getUsername(),
            ShareKind.parse(kind), form));
    }

    /** 删除平台建的共享项。主机原有的共享会被拒绝（403）。 */
    @DeleteMapping("/{kind}/entries/{name}")
    public ApiResponse<ShareModels.Entries> delete(@PathVariable Long hostId,
                                                   @PathVariable String kind,
                                                   @PathVariable String name,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.deleteEntry(hostId, operator(req).getUsername(),
            ShareKind.parse(kind), name));
    }

    /** 服务启停。action 只允许 start / stop / restart，WebDAV 走单项接口。 */
    @PostMapping("/{kind}/service/{action}")
    public ApiResponse<ShareModels.Entries> service(@PathVariable Long hostId,
                                                    @PathVariable String kind,
                                                    @PathVariable String action,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.service(hostId, operator(req).getUsername(),
            ShareKind.parse(kind), action));
    }

    /** WebDAV 单个单元的启停：每个共享一条独立 systemd 单元。 */
    @PostMapping("/{kind}/entries/{name}/service/{action}")
    public ApiResponse<ShareModels.Entries> serviceEntry(@PathVariable Long hostId,
                                                         @PathVariable String kind,
                                                         @PathVariable String name,
                                                         @PathVariable String action,
                                                         HttpServletRequest req) {
        ShareKind k = ShareKind.parse(kind);
        if (k != ShareKind.WEBDAV) {
            throw new BizException(400, "只有 WebDAV 的单个共享需要单独启停，其他类型请用服务级开关");
        }
        return ApiResponse.ok(service.serviceWebdav(hostId, operator(req).getUsername(),
            name, action));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
