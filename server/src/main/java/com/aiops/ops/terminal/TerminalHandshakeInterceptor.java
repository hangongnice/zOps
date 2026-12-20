package com.aiops.ops.terminal;

import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.security.AuthInterceptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 握手鉴权：消费一次性 ticket，并再次校验主机归属。 */
@Component
public class TerminalHandshakeInterceptor implements HandshakeInterceptor {

    private final AuthInterceptor auth;
    private final HostService hostService;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    private final com.aiops.deploy.DeployGrantService deployGrants;
    private final com.aiops.config.SystemConfigService config;

    public TerminalHandshakeInterceptor(AuthInterceptor auth, HostService hostService,
                                        com.aiops.repo.UserRepositories.UserRepo userRepo,
                                        com.aiops.deploy.DeployGrantService deployGrants,
                                        com.aiops.config.SystemConfigService config) {
        this.auth = auth;
        this.hostService = hostService;
        this.userRepo = userRepo;
        this.deployGrants = deployGrants;
        this.config = config;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String ticket = queryParam(request.getURI().getRawQuery(), "ticket");
        AuthInterceptor.TicketEntry entry = auth.redeem(ticket, System.currentTimeMillis(),
            AuthInterceptor.TicketPurpose.SSH_TERMINAL);
        if (entry == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        try {
            // WebSocket 不经过常规 API 拦截，在此重新核对账号状态和目标主机权限。
            // 角色本身不禁止交互终端；后续按当前资产写权限判断。
            var user = userRepo.findByUsername(entry.username()).orElse(null);
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            // 平台管理员不再被整体挡住：能否开终端由主机归属与团队资产授权
            // （下面的 canMakeChanges 逐台判定）决定，角色本身不是通行证。
            Host host = hostService.require(entry.sessionId());
            // 授权必须仍然有效且覆盖这台主机（按资产授权的 scope 在这里同样生效）：
            // 换票后、握手前被收回 / 过期 / 收窄范围，都不能建立 shell。
            if (!deployGrants.canMakeChanges(user, host.getId())) {
                response.setStatusCode(HttpStatus.FORBIDDEN);
                return false;
            }
            hostService.assertCanUse(host, entry.username());
            var previous = com.aiops.llm.LlmUserContext.current();
            com.aiops.llm.LlmUserContext.set(user.getId(), false);
            try {
                var mode = config.permissionMode();
                if (mode == com.aiops.config.PermissionMode.PLAN || mode == com.aiops.config.PermissionMode.DONT_ASK) {
                    response.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
            } finally { com.aiops.llm.LlmUserContext.restore(previous); }
            if (config.fortressSessionLimits()) {
                int[] hours = config.fortressAllowedHours();
                int hour = java.time.LocalTime.now().getHour();
                if (hour < hours[0] || hour >= hours[1]) {
                    response.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
            }
            attributes.put("username", entry.username());
            attributes.put("userId", user.getId());
            attributes.put("hostId", host.getId());
            if (entry.loginSession() != null) attributes.put(AuthInterceptor.ATTR_LOGIN_SESSION, entry.loginSession());
            attributes.put("clientIp", clientIp(request));
            // 交互模式（真 PTY）由前端显式选择，且仅允许主机管理者（个人主机创建人 / 团队共享主机 ADMIN）开启；
            // 团队普通成员（OPERATOR）请求真 PTY 时强制降级为受控命令终端（guarded），确保每条命令均经过安全护栏与审计。
            String requestedMode = queryParam(request.getURI().getRawQuery(), "mode");
            boolean canInteractive = canManageHost(host, entry.username());
            boolean interactive = "interactive".equals(requestedMode) && canInteractive;
            attributes.put("mode", interactive ? "interactive" : "guarded");
            if ("interactive".equals(requestedMode) && !canInteractive) {
                attributes.put("modeDowngraded", Boolean.TRUE);
            }
            String cols = queryParam(request.getURI().getRawQuery(), "cols");
            String rows = queryParam(request.getURI().getRawQuery(), "rows");
            attributes.put("cols", parseInt(cols, 80));
            attributes.put("rows", parseInt(rows, 24));
            return true;
        } catch (RuntimeException e) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (com.aiops.common.BizException e) {
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }

    /**
     * 记录来源 IP，仅供审计展示。
     *
     * <p>线上 app 容器前面是 nginx，直连地址永远是容器网段，
     * 所以优先取反向代理写入的 X-Forwarded-For。这个值只用于显示、不参与鉴权，
     * 即使被伪造也只会让审计里的 IP 难看，不构成提权。
     */
    private static String clientIp(ServerHttpRequest request) {
        org.springframework.http.HttpHeaders headers = request.getHeaders();
        String forwarded = headers == null ? null : headers.getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String real = headers == null ? null : headers.getFirst("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real.trim();
        }
        if (request.getRemoteAddress() != null
            && request.getRemoteAddress().getAddress() != null) {
            return request.getRemoteAddress().getAddress().getHostAddress();
        }
        return null;
    }

    /** 尺寸参数来自查询串，解析不了就用默认值，不因为一个坏值拒绝握手。 */
    static int dimension(int value) {
        return Math.clamp(value, 1, 1000);
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return raw == null || raw.isBlank() ? fallback : dimension(Integer.parseInt(raw.trim()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String queryParam(String query, String name) {        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue;
            }
            if (name.equals(part.substring(0, eq))) {
                return URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
