package com.aiops.managed.website;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/website-templates")
public class WebsiteTemplateController {
    private final WebsiteTemplateService service;
    private final UserRepositories.UserRepo users;
    public WebsiteTemplateController(WebsiteTemplateService service, UserRepositories.UserRepo users) {
        this.service = service; this.users = users;
    }
    @GetMapping
    public ApiResponse<List<WebsiteTemplateService.Template>> list(HttpServletRequest req) { return ApiResponse.ok(service.list(owner(req))); }
    @GetMapping("/{id}")
    public ApiResponse<WebsiteTemplateService.Template> get(@PathVariable long id, HttpServletRequest req) { return ApiResponse.ok(service.get(owner(req), id)); }
    @PostMapping
    public ApiResponse<Void> create(@RequestBody WebsiteTemplateService.Form form, HttpServletRequest req) {
        service.save(owner(req), null, form); return ApiResponse.ok(null);
    }
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @RequestBody WebsiteTemplateService.Form form, HttpServletRequest req) {
        service.save(owner(req), id, form); return ApiResponse.ok(null);
    }
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id, HttpServletRequest req) {
        service.delete(owner(req), id); return ApiResponse.ok(null);
    }
    private long owner(HttpServletRequest req) {
        var user = AuthInterceptor.currentUser(req, users);
        if (user == null) throw new BizException(401, "请先登录");
        return user.getId();
    }
}
