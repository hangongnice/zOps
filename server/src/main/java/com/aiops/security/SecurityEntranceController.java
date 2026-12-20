package com.aiops.security;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 面板安全入口设置。
 *
 * <p>读取接口只回「是否启用 + 路径本身」，不回任何密钥；日志与错误遥测也不记录路径。
 * 权限：个人版任一启用账号可管本机面板；团队版只由平台管理员管。
 */
@RestController
@RequestMapping("/api/settings/entrance")
public class SecurityEntranceController {

    private final SecurityEntranceService entrances;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.audit.AuditQueryService audit;

    public SecurityEntranceController(SecurityEntranceService entrances,
                                      UserRepositories.UserRepo userRepo) {
        this.entrances = entrances;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> get(HttpServletRequest req) {
        SysUser u = requireUser(req);
        entrances.requireCanManage(u);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", entrances.enabled());
        m.put("path", entrances.entrancePath());
        return ApiResponse.ok(m);
    }

    public record EntranceRequest(String path) {
    }

    /** 设置或修改入口。 */
    @PostMapping
    public ApiResponse<Map<String, Object>> save(@RequestBody EntranceRequest body,
                                                 HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
        SysUser u = requireUser(req);
        if (body == null || body.path() == null || body.path().isBlank()) {
            throw new BizException(400, "请输入入口路径；关闭入口请使用清除操作");
        }
        String saved = entrances.set(u, body.path());
        if (!saved.isEmpty()) {
            entrances.markGranted(req, saved);
            SecurityEntranceService.flushGrant(req, res);
        }
        // 审计只记「启用/关闭」，不记路径：路径本身是访问凭据的一部分，不能进审计与日志
        recordEntry(u.getUsername(), saved.isEmpty() ? "[安全入口] 关闭入口" : "[安全入口] 启用或修改入口");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", !saved.isEmpty());
        m.put("path", saved.isEmpty() ? "" : "/" + saved);
        return ApiResponse.ok(m);
    }

    /** 关闭入口（回到「直接可访问登录页」）。 */
    @DeleteMapping
    public ApiResponse<Map<String, Object>> clear(HttpServletRequest req) {
        SysUser u = requireUser(req);
        entrances.set(u, "");
        recordEntry(u.getUsername(), "[安全入口] 关闭入口");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", false);
        m.put("path", "");
        return ApiResponse.ok(m);
    }

    private void recordEntry(String operator, String action) {
        try {
            if (audit != null) {
                audit.record(null, operator, action, com.aiops.audit.CommandAudit.SOURCE_SYSTEM,
                    true, null, null, null, null, 0);
            }
        } catch (RuntimeException e) {
            // 审计失败不影响已保存的入口设置
        }
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
