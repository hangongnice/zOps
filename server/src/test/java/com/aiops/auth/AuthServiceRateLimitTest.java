package com.aiops.auth;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 锁定阈值、窗口恢复、按用户隔离、过期清理；全部使用可注入时钟，不实际等待 10 分钟。 */
class AuthServiceRateLimitTest {

    private final AtomicLong now = new AtomicLong(System.currentTimeMillis());
    private final AuthService service = new AuthService(null, null, new org.springframework.mock.env.MockEnvironment(), null, null, now::get);

    private void advanceMillis(long ms) {
        now.addAndGet(ms);
    }

    @Test
    void belowThreshold_neverLocked() {
        for (int i = 0; i < AuthService.MAX_FAILS - 1; i++) {
            service.recordFailure("alice");
        }
        assertFalse(service.isLocked("alice"));
    }

    @Test
    void atThreshold_locked() {
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            service.recordFailure("alice");
        }
        assertTrue(service.isLocked("alice"));
    }

    @Test
    void locked_unlocksAfterLockWindow() {
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            service.recordFailure("alice");
        }
        assertTrue(service.isLocked("alice"));

        advanceMillis(AuthService.LOCK_MS + 1);
        assertFalse(service.isLocked("alice"), "锁定期过后应解锁");
    }

    @Test
    void failureCount_expiresAfterWindowWithoutLock() {
        // 错 4 次（不到阈值）后窗口滑过，计数应作废：再错 1 次不锁定
        for (int i = 0; i < AuthService.MAX_FAILS - 1; i++) {
            service.recordFailure("alice");
        }
        advanceMillis(AuthService.WINDOW_MS + 1);
        service.recordFailure("alice");
        assertFalse(service.isLocked("alice"), "窗口过期后计数应重新开始");
    }

    @Test
    void success_clearsCount() {
        for (int i = 0; i < AuthService.MAX_FAILS - 1; i++) {
            service.recordFailure("alice");
        }
        service.recordSuccess("alice");
        for (int i = 0; i < AuthService.MAX_FAILS - 1; i++) {
            service.recordFailure("alice");
        }
        assertFalse(service.isLocked("alice"), "成功清零后旧计数不应累计到阈值");
    }

    @Test
    void users_areIsolated() {
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            service.recordFailure("alice");
        }
        assertTrue(service.isLocked("alice"));
        assertFalse(service.isLocked("bob"), "不同用户互不影响");
    }

    @Test
    void differentNodesEnforceOneAccountAndIpLockoutWindow() {
        var store = new AuthStateStore.Memory();
        checkSharedLockout(store, store);
    }

    static void checkSharedLockout(AuthStateStore a, AuthStateStore b) {
        var env = new org.springframework.mock.env.MockEnvironment();
        var first = new AuthService(null, null, env, null, null);
        var second = new AuthService(null, null, env, null, null);
        first.setAuthStateStore(a);
        second.setAuthStateStore(b);
        String ip = "192.0.2.4";
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            (i % 2 == 0 ? first : second).recordFailure(i % 2 == 0 ? "Alice" : "alice");
        }
        assertTrue(first.isLocked("alice"));
        assertTrue(second.isLocked("ALICE"));
        for (int i = 0; i < AuthService.MAX_IP_FAILS - 1; i++) {
            (i % 2 == 0 ? first : second).recordIpFailure(ip);
        }
        second.recordSuccess("ALICE");
        assertFalse(first.isLocked("alice"));
        assertFalse(second.isIpLocked(ip));
        first.recordIpFailure(ip);
        assertTrue(first.isIpLocked(ip));
        assertTrue(second.isIpLocked(ip));
    }

    @Test
    void cleanup_removesExpiredEntries_only() {
        // bob 留一条窗口内的未锁定记录
        service.recordFailure("bob");

        // 25 分钟后 alice 连错 5 次进入锁定（此时未到清理周期，不会误清）
        advanceMillis(25 * 60 * 1000L);
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            service.recordFailure("alice");
        }

        // 再推进 6 分钟（距上次清理 > 30 分钟）触发惰性清理：
        // bob 的记录窗口已过且未锁定 → 应被清理；alice 锁定中 → 保留
        advanceMillis(6 * 60 * 1000L);
        assertFalse(service.isLocked("bob"));
        assertEquals(1, service.sizeForTest(), "只应剩 alice 一个条目");
        assertTrue(service.isLocked("alice"), "锁定中的条目不被清理");
    }
}
