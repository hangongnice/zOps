package com.aiops.toolbox;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 磁盘清理：扫描与按白名单清理。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/cleanup")
public class CleanupController {

    private final CleanupService service;
    private final UserRepositories.UserRepo userRepo;

    public CleanupController(CleanupService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<List<CleanupService.Item>> scan(@PathVariable Long hostId,
                                                       HttpServletRequest req) {
        return ApiResponse.ok(service.scan(hostId, operator(req).getUsername()));
    }

    @PostMapping("/{target}")
    public ApiResponse<String> clean(@PathVariable Long hostId,
                                     @PathVariable String target,
                                     HttpServletRequest req) {
        return ApiResponse.ok(service.clean(hostId, target, operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
