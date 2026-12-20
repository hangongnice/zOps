package com.aiops.notice;

import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 通知 WebSocket 握手鉴权测试。 */
@ExtendWith(MockitoExtension.class)
class NotificationHandshakeInterceptorTest {

    @Mock AuthInterceptor auth;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock WebSocketHandler wsHandler;

    private SysUser user(long id) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername("alice");
        u.setStatus(1);
        return u;
    }

    private record Exchange(ServerHttpRequest request, ServerHttpResponse response,
                            MockHttpServletResponse raw) {
        int status() {
            return raw.getStatus();
        }
    }

    private Exchange exchange(String ticket) {
        MockHttpServletRequest servletReq = new MockHttpServletRequest("GET", "/ws/notifications");
        servletReq.setQueryString("ticket=" + ticket);
        MockHttpServletResponse servletRes = new MockHttpServletResponse();
        return new Exchange(new ServletServerHttpRequest(servletReq),
                new ServletServerHttpResponse(servletRes), servletRes);
    }

    private AuthInterceptor.TicketEntry validTicket() {
        return new AuthInterceptor.TicketEntry("alice", 1L,
                System.currentTimeMillis() + 60_000,
                AuthInterceptor.TicketPurpose.NOTIFICATION);
    }

    @Test
    void validTicketEstablishesConnection() {
        NotificationHandshakeInterceptor interceptor =
                new NotificationHandshakeInterceptor(auth, userRepo);
        when(auth.redeem(eq("abc"), anyLong(), eq(AuthInterceptor.TicketPurpose.NOTIFICATION)))
                .thenReturn(validTicket());
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(9L)));

        Exchange ex = exchange("abc");
        Map<String, Object> attrs = new HashMap<>();
        boolean ok = interceptor.beforeHandshake(ex.request(), ex.response(), wsHandler, attrs);

        assertTrue(ok);
        assertEquals(9L, attrs.get("userId"));
        assertEquals("alice", attrs.get("username"));
    }

    @Test
    void invalidTicketIsRejected() {
        NotificationHandshakeInterceptor interceptor =
                new NotificationHandshakeInterceptor(auth, userRepo);
        when(auth.redeem(eq("bad"), anyLong(), eq(AuthInterceptor.TicketPurpose.NOTIFICATION)))
                .thenReturn(null);

        Exchange ex = exchange("bad");
        boolean ok = interceptor.beforeHandshake(ex.request(), ex.response(), wsHandler,
                new HashMap<>());

        assertFalse(ok);
        assertEquals(401, ex.status());
    }

    @Test
    void disabledAccountIsRejected() {
        NotificationHandshakeInterceptor interceptor =
                new NotificationHandshakeInterceptor(auth, userRepo);
        when(auth.redeem(eq("abc"), anyLong(), eq(AuthInterceptor.TicketPurpose.NOTIFICATION)))
                .thenReturn(validTicket());
        SysUser disabled = user(9L);
        disabled.setStatus(0);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(disabled));

        Exchange ex = exchange("abc");
        assertFalse(interceptor.beforeHandshake(ex.request(), ex.response(), wsHandler,
                new HashMap<>()));
        assertEquals(401, ex.status());
    }
}
