package com.aiops.managed.website;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网站（nginx）管理。
 *
 * <p>与 SSH 托管配置同一个设计：写入口独立成一个控制器，让「哪些接口会改目标机」
 * 在路由表上一眼可辨。所有写操作都只碰 {@code /etc/nginx/conf.d/aiops-*.conf}。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/websites")
public class WebsiteController {

    private final WebsiteService service;
    private final UserRepositories.UserRepo userRepo;

    public WebsiteController(WebsiteService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<WebsiteModels.State> list(@PathVariable Long hostId,
                                                 HttpServletRequest req) {
        return ApiResponse.ok(service.state(hostId, operator(req).getUsername()));
    }

    @PostMapping
    public ApiResponse<WebsiteModels.State> create(@PathVariable Long hostId,
                                                   @RequestBody WebsiteModels.Form body,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.create(hostId, operator(req).getUsername(), body));
    }

    @GetMapping("/{name}")
    public ApiResponse<WebsiteModels.Detail> detail(@PathVariable Long hostId,
                                                    @PathVariable String name,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.detail(hostId, operator(req).getUsername(), name));
    }

    @PutMapping("/{name}")
    public ApiResponse<WebsiteModels.State> update(@PathVariable Long hostId,
                                                   @PathVariable String name,
                                                   @RequestBody WebsiteModels.Form body,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.update(hostId, operator(req).getUsername(), name, body));
    }

    @DeleteMapping("/{name}")
    public ApiResponse<WebsiteModels.State> delete(@PathVariable Long hostId,
                                                   @PathVariable String name,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.delete(hostId, operator(req).getUsername(), name));
    }

    @PostMapping("/{name}/enable")
    public ApiResponse<WebsiteModels.State> enable(@PathVariable Long hostId,
                                                   @PathVariable String name,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.setEnabled(hostId, operator(req).getUsername(), name, true));
    }

    @PostMapping("/{name}/disable")
    public ApiResponse<WebsiteModels.State> disable(@PathVariable Long hostId,
                                                    @PathVariable String name,
                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.setEnabled(hostId, operator(req).getUsername(), name, false));
    }

    @GetMapping("/{name}/logs")
    public ApiResponse<WebsiteModels.Logs> logs(@PathVariable Long hostId,
                                                @PathVariable String name,
                                                @RequestParam(defaultValue = "100") Integer lines,
                                                HttpServletRequest req) {
        return ApiResponse.ok(service.logs(hostId, operator(req).getUsername(), name, lines));
    }

    @PostMapping("/{name}/certificate")
    public ApiResponse<WebsiteModels.State> certificate(@PathVariable Long hostId,
                                                        @PathVariable String name,
                                                        HttpServletRequest req) {
        return ApiResponse.ok(service.certificate(hostId, operator(req).getUsername(), name));
    }

    @GetMapping("/{name}/certificate")
    public ApiResponse<WebsiteCertificate.Info> certificateInfo(@PathVariable Long hostId, @PathVariable String name,
                                                               HttpServletRequest req) {
        return ApiResponse.ok(service.certificateInfo(hostId, operator(req).getUsername(), name));
    }

    @PutMapping("/{name}/certificate")
    public ApiResponse<WebsiteModels.State> importCertificate(@PathVariable Long hostId, @PathVariable String name,
        @RequestBody WebsiteCertificate.Import body, HttpServletRequest req) {
        return ApiResponse.ok(service.importCertificate(hostId, operator(req).getUsername(), name, body));
    }

    /** 重载 nginx：单独一个动作，建站/改站都不自动 reload。 */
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
