package com.aiops.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class TicketServiceTest {
    @Test
    void ticketsCannotCrossResourcePurposes() {
        String sse = svc.issue("alice", 7L, now.get());
        assertNull(svc.redeem(sse, now.get(), AuthInterceptor.TicketPurpose.SSH_TERMINAL));
        String terminal = svc.issue("alice", 7L, now.get(), AuthInterceptor.TicketPurpose.SSH_TERMINAL);
        assertNull(svc.redeem(terminal, now.get()));
        String valid = svc.issue("alice", 7L, now.get(), AuthInterceptor.TicketPurpose.SSH_TERMINAL);
        assertNotNull(svc.redeem(valid, now.get(), AuthInterceptor.TicketPurpose.SSH_TERMINAL));
    }

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final AuthInterceptor svc = new AuthInterceptor(null, null);

    @Test
    void issue_redeem_roundTrip() {
        String ticket = svc.issue("alice", 7L, now.get());
        assertNotNull(ticket);
        assertEquals(64, ticket.length(), "32 字节 = 64 个 hex 字符");

        AuthInterceptor.TicketEntry e = svc.redeem(ticket, now.get() + 1000);
        assertNotNull(e);
        assertEquals("alice", e.username());
        assertEquals(7L, e.sessionId());
    }

    @Test
    void redeem_secondUse_fails() {
        String ticket = svc.issue("alice", 7L, now.get());
        assertNotNull(svc.redeem(ticket, now.get()));
        assertNull(svc.redeem(ticket, now.get()), "一次性：用后即焚，二次使用必须失败");
    }

    @Test
    void redeem_expired_fails() {
        String ticket = svc.issue("alice", 7L, now.get());
        assertNull(svc.redeem(ticket, now.get() + AuthInterceptor.TTL_MS + 1),
            "超过 60 秒过期");
    }

    @Test
    void redeem_unknownOrNull_fails() {
        assertNull(svc.redeem("deadbeef", now.get()));
        assertNull(svc.redeem(null, now.get()));
        assertNull(svc.redeem("", now.get()));
    }

    @Test
    void tickets_areUnique() {
        assertNotEquals(svc.issue("alice", 1L, now.get()), svc.issue("alice", 1L, now.get()));
    }

    @Test
    void issue_purgesExpiredTicketsAutomatically() {
        svc.issue("alice", 1L, now.get());
        now.addAndGet(AuthInterceptor.TTL_MS + 1);
        svc.issue("bob", 2L, now.get());

        assertEquals(1, svc.sizeForTest(),
            "签发新票时应顺手清掉过期票，否则没人换票的过期条目会一直留在内存里");
    }

    @Test
    void purgeExpired_removesOnlyExpired() {
        svc.issue("alice", 1L, now.get());                       // 旧的 → 过期
        now.addAndGet(AuthInterceptor.TTL_MS + 1);
        svc.issue("bob", 2L, now.get());                         // 新的 → 保留
        svc.purgeExpired(now.get());
        assertEquals(1, svc.sizeForTest());
    }
}
