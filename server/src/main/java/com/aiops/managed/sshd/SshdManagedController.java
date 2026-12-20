package com.aiops.managed.sshd;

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
import org.springframework.web.bind.annotation.RestController;

/**
 * SSH 配置的托管写入。
 *
 * <p>与 {@code HostInfoController#ssh} 的分工：那边读 {@code sshd -T} 的全量配置（只读），
 * 这边只写一个带标记的 drop-in 片段。写入口独立成一个控制器，
 * 是为了让「哪些接口会改目标机」在路由表上一眼可辨。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/ssh-managed")
public class SshdManagedController {

    private final SshdConfigService service;
    private final UserRepositories.UserRepo userRepo;

    public SshdManagedController(SshdConfigService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<SshdConfigService.State> state(@PathVariable Long hostId,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.state(hostId, operator(req).getUsername()));
    }

    @PutMapping
    public ApiResponse<SshdConfigService.State> save(@PathVariable Long hostId,
                                                     @RequestBody SshdConfigService.Form form,
                                                     HttpServletRequest req) {
        return ApiResponse.ok(service.save(hostId, operator(req).getUsername(), form));
    }

    @DeleteMapping
    public ApiResponse<SshdConfigService.State> clear(@PathVariable Long hostId,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.clear(hostId, operator(req).getUsername()));
    }

    @PostMapping("/reload")
    public ApiResponse<Void> reload(@PathVariable Long hostId, HttpServletRequest req) {
        service.reload(hostId, operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
