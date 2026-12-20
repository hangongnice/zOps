package com.aiops.config;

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

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 运行模式：个人版 / 企业版。
 *
 * <p>个人版只允许所有者使用；团队版保留所有权，再按团队分配成员权限。
 */
@RestController
@RequestMapping("/api/system/mode")
public class DeploymentModeController {

    private final SystemConfigService config;
    private final UserRepositories.UserRepo userRepo;
    private final PlatformAccountService accounts;

    public DeploymentModeController(SystemConfigService config, UserRepositories.UserRepo userRepo, PlatformAccountService accounts) {
        this.config = config;
        this.userRepo = userRepo;
        this.accounts = accounts;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> get(HttpServletRequest req) {
        SysUser u = currentUser(req);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", config.deploymentMode());
        // 个人版没有角色：一律报普通用户，前端据此隐藏角色标识与管理入口
        m.put("admin", accounts.effectiveAdmin(u));
        m.put("owner", false);
        return ApiResponse.ok(m);
    }

    public record ModeRequest(String mode) {
    }

    /** 只有最高权限账号能定这个基调；定完就是全平台生效。 */
    @PostMapping
    public ApiResponse<Map<String, Object>> save(@RequestBody ModeRequest body, HttpServletRequest req) {
        SysUser u = currentUser(req);
        String mode = body == null || body.mode() == null
            ? "" : body.mode().trim().toLowerCase(Locale.ROOT);
        if (!"personal".equals(mode) && !"enterprise".equals(mode)) {
            throw new BizException(400, "运行模式只能是 personal 或 enterprise");
        }
        accounts.changeMode(u, mode);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode);
        // 切换后按新模式下该账号的真实身份返回，不能固定写 true
        SysUser fresh = userRepo.findByUsername(u.getUsername()).orElse(u);
        m.put("admin", accounts.effectiveAdmin(fresh));
        m.put("owner", false);
        return ApiResponse.ok(m);
    }

    private SysUser currentUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
