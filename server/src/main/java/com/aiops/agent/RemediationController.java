package com.aiops.agent;

import com.aiops.common.*;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/agent/sessions")
public class RemediationController {
    private final AgentSessionService sessions;
    private final AgentRunService runs;
    private final RemediationService remediation;
    private final UserRepositories.UserRepo users;
    public RemediationController(AgentSessionService sessions, AgentRunService runs,
                                 RemediationService remediation, UserRepositories.UserRepo users) {
        this.sessions = sessions; this.runs = runs; this.remediation = remediation; this.users = users;
    }
    public record Request(boolean force) {}
    @PostMapping("/{sessionId}/reports/{reportId}/remediation")
    public ApiResponse<Map<String, Object>> execute(@PathVariable Long sessionId, @PathVariable Long reportId,
                                                    @RequestBody Request body, HttpServletRequest request) {
        String username = (String) request.getAttribute(AuthInterceptor.ATTR_USERNAME);
        var user = users.findByUsername(username).orElseThrow(() -> new BizException(401, "登录已失效"));
        AgentSession session = sessions.require(sessionId);
        if (!username.equals(session.getCreatedBy())) throw new BizException(403, "无权操作此会话");
        return runs.whileIdleForRepair(sessionId,
            () -> ApiResponse.ok(remediation.execute(sessions.require(sessionId), user, reportId, body.force())));
    }
}

