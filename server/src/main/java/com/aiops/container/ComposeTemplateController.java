package com.aiops.container;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.common.LibraryAccess;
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

import java.util.List;

/** 容器编排模板：存取 compose 片段。 */
@RestController
@RequestMapping("/api/compose-templates")
public class ComposeTemplateController {

    private final ComposeTemplateService service;
    private final LibraryAccess access;
    private final UserRepositories.UserRepo userRepo;

    public ComposeTemplateController(ComposeTemplateService service,
                                     UserRepositories.UserRepo userRepo, LibraryAccess access) {
        this.access = access;
        this.service = service;
        this.userRepo = userRepo;
    }

    public record TemplateView(Long id, String name, String description, String content,
                               String createdBy, String createdAt, String updatedAt, Long teamId, boolean canEdit, boolean canShare) {
    }

    @GetMapping
    public ApiResponse<List<TemplateView>> list(HttpServletRequest req) {
        var viewer = access.viewer(operator(req).getUsername());
        return ApiResponse.ok(service.list(viewer).stream().map(t -> toView(t, viewer)).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<TemplateView> get(@PathVariable Long id, HttpServletRequest req) {
        var viewer = access.viewer(operator(req).getUsername());
        return ApiResponse.ok(toView(service.require(id, viewer), viewer));
    }

    public record SaveRequest(String name, String description, String content, String visibility, Long teamId) {
    }

    @PostMapping
    public ApiResponse<TemplateView> create(@RequestBody SaveRequest body, HttpServletRequest req) {
        SysUser u = operator(req);
        return ApiResponse.ok(toView(service.create(
            body == null ? null : body.name(),
            body == null ? null : body.description(),
            body == null ? null : body.content(),
            u.getUsername(), body == null ? null : LibraryAccess.target(body.visibility(), body.teamId())), access.viewer(u.getUsername())));
    }

    @PutMapping("/{id}")
    public ApiResponse<TemplateView> update(@PathVariable Long id,
                                            @RequestBody SaveRequest body,
                                            HttpServletRequest req) {
        SysUser u = operator(req);
        return ApiResponse.ok(toView(service.update(id,
            body == null ? null : body.name(),
            body == null ? null : body.description(),
            body == null ? null : body.content(),
            u.getUsername(), body == null ? null : LibraryAccess.target(body.visibility(), body.teamId()),
            body != null && (body.visibility() != null || body.teamId() != null)), access.viewer(u.getUsername())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        service.delete(id, u.getUsername());
        return ApiResponse.ok("deleted");
    }

    private static TemplateView toView(ComposeTemplate t, LibraryAccess.Viewer viewer) {
        return new TemplateView(t.getId(), t.getName(), t.getDescription(), t.getContent(),
            t.getCreatedBy(),
            t.getCreatedAt() == null ? null : t.getCreatedAt().toString(),
            t.getUpdatedAt() == null ? null : t.getUpdatedAt().toString(), t.getTeamId(),
            viewer.canEdit(t.getOwnerId(), t.getTeamId()), viewer.userId().equals(t.getOwnerId()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
