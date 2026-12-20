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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 虚拟机模板：保存与查看 domain XML。 */
@RestController
@RequestMapping("/api/vm-templates")
public class VmTemplateController {

    private final VmTemplateService service;
    private final UserRepositories.UserRepo userRepo;
    private final com.aiops.user.IdentityPolicy identity;

    public VmTemplateController(VmTemplateService service, UserRepositories.UserRepo userRepo, com.aiops.user.IdentityPolicy identity) {
        this.identity = identity;
        this.service = service;
        this.userRepo = userRepo;
    }

    public record TemplateView(Long id, String name, String description, String xml,
                               String createdBy, String createdAt) {
    }

    @GetMapping
    public ApiResponse<List<TemplateView>> list(HttpServletRequest req) {
        operator(req);
        return ApiResponse.ok(service.list().stream().map(VmTemplateController::toView).toList());
    }

    public record SaveRequest(Long hostId, String vmName, String name, String description) {
    }

    @PostMapping
    public ApiResponse<TemplateView> save(@RequestBody SaveRequest body, HttpServletRequest req) {
        SysUser u = operator(req);
        if (body == null || body.hostId() == null) {
            throw new BizException(400, "请选择虚拟机所在的主机");
        }
        return ApiResponse.ok(toView(service.saveFromVm(body.hostId(), body.vmName(),
            body.name(), body.description(), u.getUsername())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        service.delete(id, u.getUsername(), identity.isPlatformAdmin(u));
        return ApiResponse.ok("deleted");
    }

    private static TemplateView toView(VmTemplate t) {
        return new TemplateView(t.getId(), t.getName(), t.getDescription(), t.getXml(),
            t.getCreatedBy(),
            t.getCreatedAt() == null ? null : t.getCreatedAt().toString());
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
