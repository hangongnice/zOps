package com.aiops.managed.appstore;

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
 * 应用商店（容器化部署）。
 *
 * <p>与网站、文件共享同一个设计：写入口独立成一个控制器，
 * 让「哪些接口会改目标机」在路由表上一眼可辨。
 *
 * <p>这里**没有**任意命令、任意镜像的入口：装什么由 {@link AppCatalog} 决定，
 * 用户只能选端口和填目录里声明过的环境变量。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/apps")
public class AppStoreController {

    private final AppStoreService service;
    private final UserRepositories.UserRepo userRepo;

    public AppStoreController(AppStoreService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    /** 内置应用清单 + 各自在这台主机上的安装状态。 */
    @GetMapping
    public ApiResponse<AppStoreModels.State> list(@PathVariable Long hostId,
                                                  HttpServletRequest req) {
        return ApiResponse.ok(service.state(hostId, operator(req).getUsername()));
    }

    /** 部署一个应用。 */
    @PostMapping("/{appKey}/install")
    public ApiResponse<AppStoreModels.Installed> install(@PathVariable Long hostId,
                                                         @PathVariable String appKey,
                                                         @RequestBody AppStoreModels.InstallForm body,
                                                         HttpServletRequest req) {
        return ApiResponse.ok(service.install(hostId, operator(req).getUsername(), appKey, body));
    }

    /** 启动 / 停止 / 重启。 */
    @PostMapping("/{appKey}/{action}")
    public ApiResponse<String> control(@PathVariable Long hostId,
                                       @PathVariable String appKey,
                                       @PathVariable String action,
                                       HttpServletRequest req) {
        return ApiResponse.ok(service.control(hostId, operator(req).getUsername(), appKey, action));
    }

    /** 部署进度：日志尾部 + 是否结束 + 是否成功。前端在安装抽屉里轮询。 */
    @GetMapping("/{appKey}/install-progress")
    public ApiResponse<AppStoreModels.InstallProgress> installProgress(
        @PathVariable Long hostId,
        @PathVariable String appKey,
        @RequestParam(required = false) String runId,
        HttpServletRequest req) {
        return ApiResponse.ok(
            service.progress(hostId, operator(req).getUsername(), appKey, runId));
    }

    /** 卸载。purgeVolume=true 时连数据卷一起删。 */
    @DeleteMapping("/{appKey}")
    public ApiResponse<String> uninstall(@PathVariable Long hostId,
                                         @PathVariable String appKey,
                                         @RequestParam(defaultValue = "false") boolean purgeVolume,
                                         HttpServletRequest req) {
        return ApiResponse.ok(
            service.uninstall(hostId, operator(req).getUsername(), appKey, purgeVolume));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
