package com.aiops.ops.terminal;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class TerminalWsConfig implements WebSocketConfigurer {

    private final TerminalWebSocketHandler handler;
    private final TerminalHandshakeInterceptor interceptor;

    public TerminalWsConfig(TerminalWebSocketHandler handler,
                            TerminalHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/terminal")
            .addInterceptors(interceptor)
            // Web 保持同源，Android WebView 使用 Capacitor 的本地来源。
            .setAllowedOrigins("https://localhost");
    }
}
