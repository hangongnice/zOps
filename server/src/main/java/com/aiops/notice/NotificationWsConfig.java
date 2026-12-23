package com.aiops.notice;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 通知 WebSocket 注册（企业版）。鉴权由一次性 ticket 保证。
 */
@Configuration
public class NotificationWsConfig implements WebSocketConfigurer {

    private final NotificationWebSocketHandler handler;
    private final NotificationHandshakeInterceptor interceptor;

    public NotificationWsConfig(NotificationWebSocketHandler handler,
                                NotificationHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/notifications")
                .addInterceptors(interceptor)
                // Web 保持同源，Android WebView 使用 Capacitor 的本地来源。
                .setAllowedOrigins("https://localhost");
    }
}
