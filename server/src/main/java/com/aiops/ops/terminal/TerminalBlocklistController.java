package com.aiops.ops.terminal;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 终端风险命令拦截清单。 */
@RestController
@RequestMapping("/api/terminal/blocked-commands")
public class TerminalBlocklistController {

    private final TerminalBlocklistService service;
    private final UserRepositories.UserRepo userRepo;
    private final com.aiops.user.SharedSettingsPolicy sharedSettings;

    public TerminalBlocklistController(TerminalBlocklistService service,
                                       UserRepositories.UserRepo userRepo,
                                       com.aiops.user.SharedSettingsPolicy sharedSettings) {
        this.service = service;
        this.userRepo = userRepo;
        this.sharedSettings = sharedSettings;
    }

    @GetMapping
    public ApiResponse<List<String>> list(HttpServletRequest req) {
        operator(req);
        return ApiResponse.ok(service.list());
    }

    public record Settings(List<String> items, boolean canEdit) { }

    @GetMapping("/settings")
    public ApiResponse<Settings> settings(HttpServletRequest req) {
        SysUser user = operator(req);
        return ApiResponse.ok(new Settings(service.list(), sharedSettings.canWrite(user)));
    }

    public record SaveRequest(List<String> items) {
    }

    @PostMapping
    public ApiResponse<List<String>> save(@RequestBody SaveRequest body, HttpServletRequest req) {
        var result = new java.util.concurrent.atomic.AtomicReference<List<String>>();
        sharedSettings.write(operator(req), () -> result.set(service.save(body == null ? null : body.items())));
        return ApiResponse.ok(result.get());
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
