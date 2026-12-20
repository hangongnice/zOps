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

/** 工具箱服务的检测、安装和启停。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/tools")
public class ToolController {

    private final ToolService service;
    private final UserRepositories.UserRepo userRepo;

    public ToolController(ToolService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<List<ToolService.Item>> check(@PathVariable Long hostId,
                                                     HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return ApiResponse.ok(service.check(hostId, u.getUsername()));
    }

    @PostMapping("/{unit}/{action}")
    public ApiResponse<String> operate(@PathVariable Long hostId, @PathVariable String unit,
                                       @PathVariable String action, HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) throw new BizException(401, "登录状态已失效，请重新登录");
        return ApiResponse.ok(service.operate(hostId, unit, action, u.getUsername()));
    }
}
