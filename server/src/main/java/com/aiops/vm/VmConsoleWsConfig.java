package com.aiops.vm;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** 虚拟机控制台的 WebSocket 入口；鉴权在握手拦截器里完成。 */
@Configuration
@EnableWebSocket
public class VmConsoleWsConfig implements WebSocketConfigurer {

    private final VmConsoleHandler handler;
    private final VmConsoleHandshakeInterceptor interceptor;

    public VmConsoleWsConfig(VmConsoleHandler handler,
                             VmConsoleHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/vms/console/*/*")
            .addInterceptors(interceptor)
            .setAllowedOriginPatterns("*");
    }
}
