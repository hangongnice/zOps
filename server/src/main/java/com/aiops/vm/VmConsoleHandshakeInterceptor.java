package com.aiops.vm;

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

/**
 * VNC 控制台握手鉴权：消费一次性票据，再校验主机归属与虚拟机状态。
 *
 * <p>路径形如 {@code /ws/vms/console/{hostId}/{vmName}}，票据里的 sessionId 必须是同一个
 * hostId——换票时校验过权限，握手里再对一次，防止拿 A 主机的票连 B 主机。
 */
@Component
public class VmConsoleHandshakeInterceptor implements HandshakeInterceptor {

    private final AuthInterceptor auth;
    private final HostService hostService;
    private final VmService vmService;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    /** 可选装配：单测里没有配置服务时按企业版（严格）处理。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService systemConfig;

    public VmConsoleHandshakeInterceptor(AuthInterceptor auth, HostService hostService,
                                         VmService vmService,
                                         com.aiops.repo.UserRepositories.UserRepo userRepo) {
        this.auth = auth;
        this.hostService = hostService;
        this.vmService = vmService;
        this.userRepo = userRepo;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String path = request.getURI().getPath();
        String[] parts = path.split("/");
        // ["", "ws", "vms", "console", "{hostId}", "{vmName}"]
        if (parts.length < 6) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        Long hostId;
        String vmName;
        try {
            hostId = Long.parseLong(parts[4]);
            vmName = URLDecoder.decode(parts[5], StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }

        String ticket = queryParam(request.getURI().getRawQuery(), "ticket");
        AuthInterceptor.TicketEntry entry = auth.redeem(ticket, System.currentTimeMillis(),
            AuthInterceptor.TicketPurpose.VM_CONSOLE);
        if (entry == null || !hostId.equals(entry.sessionId())) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        try {
            var user = userRepo.findByUsername(entry.username()).orElse(null);
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            // 平台管理员不再被整体挡住：能否开控制台由下面的主机归属与授权判定决定。
            Host host = hostService.require(hostId);
            hostService.assertCanUse(host, entry.username());
            if (!VmParsers.isValidName(vmName)) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }
            // 端口还在不在（虚拟机会被关机、VNC 会消失），握手时再确认一次
            int port = vmService.consolePort(hostId, vmName, entry.username());

            attributes.put("username", entry.username());
            attributes.put("hostId", hostId);
            attributes.put("vmName", vmName);
            attributes.put("vncPort", port);
            return true;
        } catch (RuntimeException e) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }

    /** 个人版不区分管理员与运维，同一个账号既管平台也开控制台。 */
    private boolean personalMode() {
        return systemConfig != null && systemConfig.personalMode();
    }

    private static String queryParam(String query, String name) {
        if (query == null) {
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
