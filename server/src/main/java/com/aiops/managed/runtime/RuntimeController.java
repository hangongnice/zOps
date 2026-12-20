package com.aiops.managed.runtime;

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

import java.util.List;

/**
 * 运行环境：探测、安装、环境实例与依赖。
 *
 * <p>挂在 {@code /api/hosts/{hostId}/runtimes} 下，和 SSH 托管、磁盘一样是「针对某台主机
 * 的动作」。<b>装上/删掉的是目标机上的软件</b>，所以写入口全部落审计
 * （{@link com.aiops.managed.ManagedExecutor} 内部完成，来源 {@code RUNTIME}）。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/runtimes")
public class RuntimeController {

    private final RuntimeService service;
    private final UserRepositories.UserRepo userRepo;

    public RuntimeController(RuntimeService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    /** 探测六种环境的安装情况，以及主机上的包管理器。 */
    @GetMapping
    public ApiResponse<RuntimeService.RuntimeState> probe(@PathVariable Long hostId,
                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.probe(hostId, operator(req).getUsername()));
    }

    /**
     * 安装指定版本。版本号只接受平台列出的那几个，任意版本一律 400。
     *
     * <p>这是长任务：包管理器跑满 5 分钟会超时并报错，不会假装成功。
     */
    @PostMapping("/{type}/install")
    public ApiResponse<RuntimeService.RuntimeState> install(@PathVariable Long hostId,
                                                            @PathVariable String type,
                                                            @RequestBody(required = false) InstallForm body,
                                                            HttpServletRequest req) {
        return ApiResponse.ok(service.install(hostId, operator(req).getUsername(), type,
            body == null ? null : body.version()));
    }

    public record InstallForm(String version) {
    }

    /** 主机上登记的实例清单（只读库，不连 SSH）。 */
    @GetMapping("/instances")
    public ApiResponse<List<RuntimeService.InstanceView>> instances(@PathVariable Long hostId,
                                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.instances(hostId, operator(req).getUsername()));
    }

    @PostMapping("/instances")
    public ApiResponse<RuntimeService.InstanceView> createInstance(
        @PathVariable Long hostId,
        @RequestBody(required = false) RuntimeService.CreateForm body,
        HttpServletRequest req) {
        return ApiResponse.ok(service.createInstance(hostId, operator(req).getUsername(), body));
    }

    /** 删除实例：只删带平台标记的目录，登记行一起删掉。 */
    @DeleteMapping("/instances/{id}")
    public ApiResponse<Void> deleteInstance(@PathVariable Long hostId, @PathVariable Long id,
                                            HttpServletRequest req) {
        service.deleteInstance(hostId, operator(req).getUsername(), id);
        return ApiResponse.ok(null);
    }

    /** 往实例里装一个依赖（npm / pip / go / composer，按实例类型分发）。 */
    @PostMapping("/instances/{id}/deps")
    public ApiResponse<RuntimeService.InstanceView> installDeps(
        @PathVariable Long hostId, @PathVariable Long id,
        @RequestBody(required = false) DepsForm body, HttpServletRequest req) {
        return ApiResponse.ok(service.installDeps(hostId, operator(req).getUsername(), id,
            body == null ? null : body.packageName()));
    }

    public record DepsForm(String packageName) {
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
