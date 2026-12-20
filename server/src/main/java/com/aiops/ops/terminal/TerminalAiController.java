package com.aiops.ops.terminal;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 终端 AI 助手的设置：开关、触发前缀、风险命令清单。 */
@RestController
@RequestMapping("/api/terminal/ai")
public class TerminalAiController {

    private final TerminalAiService service;
    private final UserRepositories.UserRepo userRepo;
    private final SharedSettingsPolicy sharedSettings;

    public TerminalAiController(TerminalAiService service, UserRepositories.UserRepo userRepo,
                                SharedSettingsPolicy sharedSettings) {
        this.service = service;
        this.userRepo = userRepo;
        this.sharedSettings = sharedSettings;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> get(HttpServletRequest req) {
        SysUser user = currentUser(req);
        return ApiResponse.ok(view(service.load(), sharedSettings.canWrite(user)));
    }

    public record SaveRequest(Boolean enabled, String prefix, List<String> riskCommands) {
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> save(@RequestBody SaveRequest body, HttpServletRequest req) {
        SysUser user = currentUser(req);
        if (body == null) {
            throw new BizException(400, "设置内容不能为空");
        }
        var saved = new java.util.concurrent.atomic.AtomicReference<TerminalAiService.Settings>();
        sharedSettings.write(user, () -> saved.set(service.save(body.enabled, body.prefix, body.riskCommands)));
        return ApiResponse.ok(view(saved.get(), sharedSettings.canWrite(user)));
    }

    private Map<String, Object> view(TerminalAiService.Settings s, boolean canEdit) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", s.enabled());
        m.put("prefix", s.prefix());
        m.put("riskCommands", s.riskCommands());
        m.put("defaultRiskCommands", TerminalAiService.DEFAULT_RISK);
        m.put("prefixes", TerminalAiService.PREFIXES);
        m.put("canEdit", canEdit);
        return m;
    }

    private SysUser currentUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
