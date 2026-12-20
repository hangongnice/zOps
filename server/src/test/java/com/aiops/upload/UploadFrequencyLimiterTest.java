package com.aiops.upload;
import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class UploadFrequencyLimiterTest {
    @Test void rolling_limits_are_per_account() {
        var limiter = new UploadFrequencyLimiter(2, 3);
        limiter.check(1, 0); limiter.check(1, 1);
        assertEquals(429, assertThrows(BizException.class, () -> limiter.check(1, 2)).getCode());
        assertDoesNotThrow(() -> limiter.check(2, 2));
        limiter.check(1, 60_001);
        assertThrows(BizException.class, () -> limiter.check(1, 120_002));
        assertDoesNotThrow(() -> limiter.check(1, 3_600_001));
    }
    @Test void parallel_requests_cannot_overrun_limit() throws Exception {
        var limiter = new UploadFrequencyLimiter(10, 60);
        var allowed = new java.util.concurrent.atomic.AtomicInteger();
        try (var threads = java.util.concurrent.Executors.newFixedThreadPool(12)) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i=0; i<30; i++) jobs.add(threads.submit(() -> { try { limiter.check(1, 100); allowed.incrementAndGet(); } catch (BizException ignored) { } }));
            for (var job : jobs) job.get();
        }
        assertEquals(10, allowed.get());
    }
}
