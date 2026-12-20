package com.aiops.container;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 容器与镜像的接口。
 *
 * <p>读接口（列表/概览/日志/仓库/设置/诊断）走只读通道；
 * 写接口都集中在最下面一段（创建、拉取、删除镜像、清理、重命名），
 * 执行通道是 {@code ManagedExecutor}，每条都落审计。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}")
public class ContainerController {

    private final ContainerService service;
    private final UserRepositories.UserRepo userRepo;
    private final ContainerConfigService configs;

    public ContainerController(ContainerService service, UserRepositories.UserRepo userRepo, ContainerConfigService configs) {
        this.service = service;
        this.userRepo = userRepo;
        this.configs = configs;
    }

    /** 容器 + 镜像 + docker 版本，一次取回，供页面首屏渲染。 */
    @GetMapping("/containers")
    public ApiResponse<ContainerModels.Overview> overview(@PathVariable Long hostId,
                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.overview(hostId, operator(req).getUsername()));
    }

    /** 容器最近日志；tail 默认 200 行，服务端夹到 20–2000。 */
    @GetMapping("/containers/{containerId}/logs")
    public ApiResponse<LogView> logs(@PathVariable Long hostId,
                                     @PathVariable String containerId,
                                     @RequestParam(defaultValue = "200") int tail,
                                     HttpServletRequest req) {
        String text = service.logs(hostId, containerId, tail, operator(req).getUsername());
        return ApiResponse.ok(new LogView(containerId, text));
    }

    /** 诊断用的原始输出：页面读不到容器时，用它看远端到底回了什么。 */
    @PostMapping("/containers/{containerId}/{action}")
    public ApiResponse<String> control(@PathVariable Long hostId,
                                       @PathVariable String containerId,
                                       @PathVariable String action,
                                       HttpServletRequest req) {
        return ApiResponse.ok(service.control(hostId, containerId, action,
            operator(req).getUsername()));
    }

    @DeleteMapping("/containers/{containerId}")
    public ApiResponse<String> remove(@PathVariable Long hostId,
                                      @PathVariable String containerId,
                                      @RequestParam(defaultValue = "true") boolean force,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.remove(hostId, containerId, force,
            operator(req).getUsername()));
    }

    @GetMapping("/containers/raw")
    public ApiResponse<RawView> raw(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(new RawView(service.rawOutput(hostId, operator(req).getUsername())));
    }

    /** 诊断：SSH 会话里的 docker 身份、上下文与守护进程统计。 */
    @GetMapping("/containers/diagnostics")
    public ApiResponse<RawView> diagnostics(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(new RawView(service.diagnostics(hostId, operator(req).getUsername())));
    }

    /** 镜像仓库：加速器地址与已登录仓库，不含凭据。 */
    @GetMapping("/containers/registry")
    public ApiResponse<ContainerModels.Registry> registry(@PathVariable Long hostId,
                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.registry(hostId, operator(req).getUsername()));
    }

    /** 守护进程配置：存储目录、日志驱动、加速器、磁盘占用与 daemon.json 原文（只读）。 */
    @GetMapping("/containers/setting")
    public ApiResponse<ContainerModels.DaemonSetting> setting(@PathVariable Long hostId,
                                                              HttpServletRequest req) {
        return ApiResponse.ok(service.setting(hostId, operator(req).getUsername()));
    }

    // ================= 写接口（走 ManagedExecutor，全部落审计） =================

    @GetMapping("/containers/setting/config")
    public ApiResponse<java.util.Map<String, Object>> config(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(configs.read(hostId, operator(req).getUsername()));
    }

    @PostMapping("/containers/setting/config")
    public ApiResponse<java.util.Map<String, Object>> saveConfig(@PathVariable Long hostId,
        @RequestBody ContainerConfigService.ConfigForm body, HttpServletRequest req) {
        return ApiResponse.ok(configs.save(hostId, operator(req).getUsername(), body));
    }

    @PostMapping("/containers/setting/config/restart")
    public ApiResponse<java.util.Map<String, Object>> restartConfig(@PathVariable Long hostId,
        @RequestBody ContainerConfigService.ConfigForm body, HttpServletRequest req) {
        return ApiResponse.ok(configs.restart(hostId, operator(req).getUsername(), body));
    }

    /**
     * 创建容器：{@code docker run -d}。
     *
     * <p>请求体里的每个字段都过白名单校验，见 {@link ContainerService.CreateForm}。
     * 表单里的 {@code command} 等价于「在容器内执行任意命令」，界面上有明确提示。
     */
    @PostMapping("/containers")
    public ApiResponse<ContainerModels.CreatedContainer> create(
        @PathVariable Long hostId,
        @RequestBody ContainerService.CreateForm form,
        HttpServletRequest req) {
        return ApiResponse.ok(service.createContainer(hostId, operator(req).getUsername(), form));
    }

    /** 拉取镜像：{@code docker pull}。image 不带标签，tag 为空表示 latest。 */
    @PostMapping("/images/pull")
    public ApiResponse<String> pull(@PathVariable Long hostId,
                                    @RequestBody PullRequest body,
                                    HttpServletRequest req) {
        return ApiResponse.ok(service.pullImage(hostId, operator(req).getUsername(),
            body == null ? null : body.image(), body == null ? null : body.tag()));
    }

    /** 删除镜像：{@code docker rmi}。imageId 可以是镜像 ID 或 仓库:标签。 */
    @DeleteMapping("/images")
    public ApiResponse<String> removeImage(@PathVariable Long hostId,
                                           @RequestParam String imageId,
                                           @RequestParam(defaultValue = "false") boolean force,
                                           HttpServletRequest req) {
        return ApiResponse.ok(service.removeImage(hostId, operator(req).getUsername(),
            imageId, force));
    }

    /** 清理悬空镜像：{@code docker image prune -f}。 */
    @PostMapping("/images/prune")
    public ApiResponse<String> pruneImages(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.pruneImages(hostId, operator(req).getUsername()));
    }

    /** 重命名容器：{@code docker rename}。 */
    @PostMapping("/containers/{containerId}/rename")
    public ApiResponse<String> rename(@PathVariable Long hostId,
                                      @PathVariable String containerId,
                                      @RequestBody RenameRequest body,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.renameContainer(hostId, operator(req).getUsername(),
            containerId, body == null ? null : body.name()));
    }

    public record PullRequest(String image, String tag) {
    }

    public record RenameRequest(String name) {
    }

    public record RawView(String text) {
    }

    public record LogView(String containerId, String text) {
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
