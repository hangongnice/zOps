package com.aiops.auth;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 找回密码发信的按 IP 限流：锁定阈值、窗口恢复、无来源信息放行。
 * 与登录限流同一套可注入时钟，不实际等待一小时。
 */
class AuthServiceResetRateLimitTest {

    private final AtomicLong now = new AtomicLong(System.currentTimeMillis());
    private final AuthService service = new AuthService(null, null,
        new org.springframework.mock.env.MockEnvironment(), null, null, now::get);

    private void advanceMillis(long ms) {
        now.addAndGet(ms);
    }

    @Test
    void belowLimit_allowed() {
        for (int i = 0; i < AuthService.MAX_RESET_SENDS_PER_HOUR; i++) {
            assertTrue(service.tryAcquireResetSend("10.0.0.1"));
        }
    }

    @Test
    void atLimit_rejected() {
        for (int i = 0; i < AuthService.MAX_RESET_SENDS_PER_HOUR; i++) {
            assertTrue(service.tryAcquireResetSend("10.0.0.2"));
        }
        assertFalse(service.tryAcquireResetSend("10.0.0.2"));
    }

    @Test
    void windowSlides_earlierAttemptsExpire() {
        for (int i = 0; i < AuthService.MAX_RESET_SENDS_PER_HOUR; i++) {
            assertTrue(service.tryAcquireResetSend("10.0.0.3"));
        }
        assertFalse(service.tryAcquireResetSend("10.0.0.3"));
        // 一小时窗口滑过，最早的一次已出窗：应重新放行一次
        advanceMillis(AuthService.REG_WINDOW_MS + 1);
        assertTrue(service.tryAcquireResetSend("10.0.0.3"));
    }

    @Test
    void differentIpsAreIndependent() {
        for (int i = 0; i < AuthService.MAX_RESET_SENDS_PER_HOUR; i++) {
            assertTrue(service.tryAcquireResetSend("10.0.0.4"));
        }
        assertFalse(service.tryAcquireResetSend("10.0.0.4"));
        assertTrue(service.tryAcquireResetSend("10.0.0.5"), "不同来源互不影响");
    }

    @Test
    void missingIpIsAllowed() {
        // 内部调用 / 单元测试没有来源信息：放行（真实请求总有 RemoteAddr）
        assertTrue(service.tryAcquireResetSend(null));
        assertTrue(service.tryAcquireResetSend("  "));
    }

    @Test
    void resetAttemptsAreRateLimitedPerIp() {
        for (int i = 0; i < AuthService.MAX_RESET_ATTEMPTS_PER_HOUR; i++) {
            assertTrue(service.tryAcquireResetAttempt("10.0.0.6"));
        }
        assertFalse(service.tryAcquireResetAttempt("10.0.0.6"),
            "重置提交超过阈值后必须拒绝，防止把接口当作账号枚举器");
        assertTrue(service.tryAcquireResetAttempt("10.0.0.7"), "不同来源互不影响");
    }
}
