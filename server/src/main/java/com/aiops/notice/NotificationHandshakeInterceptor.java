package com.aiops.notice;

import com.aiops.repo.UserRepositories;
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
 * 通知 WebSocket 握手鉴权：消费一次性 ticket，并确认账号仍然可用。
 */
@Component
public class NotificationHandshakeInterceptor implements HandshakeInterceptor {

    private final AuthInterceptor auth;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService config;

    public NotificationHandshakeInterceptor(AuthInterceptor auth,
                                            UserRepositories.UserRepo userRepo) {
        this.auth = auth;
        this.userRepo = userRepo;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        try {
            String ticket = queryParam(request.getURI().getRawQuery(), "ticket");
            AuthInterceptor.TicketEntry entry = auth.redeem(ticket, System.currentTimeMillis(),
                    AuthInterceptor.TicketPurpose.NOTIFICATION);
            if (entry == null) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            var user = userRepo.findByUsername(entry.username()).orElse(null);
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }
            attributes.put("userId", user.getId());
            attributes.put("username", user.getUsername());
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

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (name.equals(part.substring(0, eq))) {
                return URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
