package com.aiops.notice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 通知 WebSocket 处理器的连接管理与推送测试。 */
@ExtendWith(MockitoExtension.class)
class NotificationWebSocketHandlerTest {

    @Mock WebSocketSession session;

    @Test
    void connectedUserReceivesNotificationSignal() throws Exception {
        NotificationWebSocketHandler handler = new NotificationWebSocketHandler();
        when(session.getAttributes()).thenReturn(Map.of("userId", 7L));
        when(session.isOpen()).thenReturn(true);

        handler.afterConnectionEstablished(session);
        handler.notifyUser(7L);

        verify(session).sendMessage(argThat((TextMessage m) ->
                m.getPayload().contains("notification")));
    }

    @Test
    void disconnectedUserReceivesNothing() throws Exception {
        NotificationWebSocketHandler handler = new NotificationWebSocketHandler();
        when(session.getAttributes()).thenReturn(Map.of("userId", 8L));

        handler.afterConnectionEstablished(session);
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        handler.notifyUser(8L);

        verify(session, never()).sendMessage(argThat((TextMessage m) ->
                m.getPayload().contains("notification")));
    }

    @Test
    void sessionWithoutUserIsClosed() throws Exception {
        NotificationWebSocketHandler handler = new NotificationWebSocketHandler();
        when(session.getAttributes()).thenReturn(Map.of());

        handler.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.NOT_ACCEPTABLE);
    }
}
