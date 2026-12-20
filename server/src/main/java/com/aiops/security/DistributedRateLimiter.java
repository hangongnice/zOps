package com.aiops.security;

public interface DistributedRateLimiter {
    record Window(long millis, int limit) {
        public Window {
            if (millis <= 0 || limit <= 0) throw new IllegalArgumentException("限流窗口和限额必须为正数");
        }
    }

    /** Check all windows atomically and record exactly one event if all allow it. */
    boolean tryAcquire(String key, long nowMillis, Window... windows);
}
