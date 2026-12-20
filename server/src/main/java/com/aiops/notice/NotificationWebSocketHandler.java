package com.aiops.notice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 通知 WebSocket 处理器（企业版）。
 *
 * <p>服务端只推送「有新通知」这一条信号，具体内容由前端收到后重新拉取列表。
 * 这样推送负载很小，也不会因为序列化问题把通知内容发错人。
 */
@Component
public class NotificationWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationWebSocketHandler.class);

    private final Map<Long, Set<WebSocketSession>> sessions = new ConcurrentHashMap<>();

    @org.springframework.context.event.EventListener
    public void onModeChanged(com.aiops.config.PlatformAccountService.ModeChanged event) {
        sessions.values().forEach(group -> group.forEach(session -> {
            try { session.close(CloseStatus.POLICY_VIOLATION); } catch (Exception ignored) { }
        }));
        sessions.clear();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId == null) {
            try {
                session.close(CloseStatus.NOT_ACCEPTABLE);
            } catch (Exception ignored) {
                // 关闭失败无需处理
            }
            return;
        }
        sessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId == null) {
            return;
        }
        Set<WebSocketSession> set = sessions.get(userId);
        if (set != null) {
            set.remove(session);
            if (set.isEmpty()) {
                sessions.remove(userId);
            }
        }
    }

    /** 通知某个用户：有新消息。 */
    public void notifyUser(Long userId) {
        if (userId == null) {
            return;
        }
        Set<WebSocketSession> set = sessions.get(userId);
        if (set == null || set.isEmpty()) {
            return;
        }
        TextMessage message = new TextMessage("{\"type\":\"notification\"}");
        for (WebSocketSession session : set) {
            try {
                synchronized (session) {
                    if (session.isOpen()) {
                        session.sendMessage(message);
                    }
                }
            } catch (Exception e) {
                log.debug("通知推送失败（用户 {}）：{}", userId, e.getMessage());
            }
        }
    }
}
