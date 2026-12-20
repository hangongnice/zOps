package com.aiops.vm;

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

import java.util.List;

/**
 * 虚拟机镜像库：列表、登记、上传准备、远程下载、删除。
 *
 * <p>路径挂在 {@code /api/hosts/{hostId}/vms/isos} 下，和虚拟机的其它接口同一层；
 * 上传的字节走 {@code /api/upload/*} 那套分片通道，本控制器只负责记录。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/vms/isos")
public class VmIsoController {

    private final VmIsoService service;
    private final UserRepositories.UserRepo userRepo;

    public VmIsoController(VmIsoService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<List<VmIsoService.VmIsoView>> list(@PathVariable Long hostId,
                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.list(hostId, operator(req).getUsername()));
    }

    /** 三种来源合成一个入口：{@code source} 决定走哪条分支。 */
    public record CreateRequest(String source, String name, String type, String path,
                                String url, String description) {
    }

    @PostMapping
    public ApiResponse<VmIsoService.VmIsoView> create(@PathVariable Long hostId,
                                                      @RequestBody CreateRequest body,
                                                      HttpServletRequest req) {
        if (body == null) {
            throw new BizException(400, "缺少创建参数");
        }
        SysUser u = operator(req);
        String source = body.source() == null ? VmIso.SOURCE_SERVER : body.source().trim();
        return switch (source) {
            case VmIso.SOURCE_SERVER -> ApiResponse.ok(service.registerExisting(hostId,
                body.name(), body.type(), body.path(), body.description(), u.getUsername()));
            // 上传：先建记录，字节由前端分片传过去后再调 finish
            case VmIso.SOURCE_UPLOAD -> ApiResponse.ok(service.prepareUpload(hostId,
                body.name(), body.type(), body.path(), body.description(), u.getUsername()));
            case VmIso.SOURCE_DOWNLOAD -> ApiResponse.ok(service.downloadFromUrl(hostId,
                body.name(), body.type(), body.url(), body.path(), body.description(),
                u.getUsername()));
            default -> throw new BizException(400, "镜像来源只能是 server / upload / download");
        };
    }

    /** 上传完成回填：文件已落到目标机，把记录转成就绪。 */
    @PostMapping("/{id}/finish")
    public ApiResponse<VmIsoService.VmIsoView> finish(@PathVariable Long hostId,
                                                      @PathVariable Long id,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.finishUpload(hostId, id, operator(req).getUsername()));
    }

    /** 上传中断：把记录标成失败，失败原因留在列表里。 */
    public record FailRequest(String reason) {
    }

    @PostMapping("/{id}/fail")
    public ApiResponse<String> fail(@PathVariable Long hostId, @PathVariable Long id,
                                    @RequestBody(required = false) FailRequest body,
                                    HttpServletRequest req) {
        service.markFailed(hostId, id, body == null || body.reason() == null ? "上传中断" : body.reason(),
            operator(req).getUsername());
        return ApiResponse.ok("failed");
    }

    public record UpdateRequest(String name, String type, String description) {
    }

    @PostMapping("/{id}")
    public ApiResponse<VmIsoService.VmIsoView> update(@PathVariable Long hostId,
                                                      @PathVariable Long id,
                                                      @RequestBody UpdateRequest body,
                                                      HttpServletRequest req) {
        if (body == null) {
            throw new BizException(400, "缺少修改内容");
        }
        return ApiResponse.ok(service.update(hostId, id, body.name(), body.type(), body.description(),
            operator(req).getUsername()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long hostId, @PathVariable Long id,
                                      @RequestParam(defaultValue = "false") boolean deleteFile,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.delete(hostId, id, deleteFile, operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
