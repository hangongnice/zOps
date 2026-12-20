package com.aiops.security;

import com.aiops.common.BizException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public final class InMemoryRateLimiter implements DistributedRateLimiter {
    private record Bucket(ArrayDeque<Long> events, long retentionMs) { }

    private final Map<String, Bucket> buckets = new HashMap<>();
    private final int sweepThreshold;
    private final int capacity;
    private final long sweepIntervalMs;
    private long lastSweep;

    public InMemoryRateLimiter() {
        this(64, Integer.MAX_VALUE, 0);
    }

    public InMemoryRateLimiter(int sweepThreshold, int capacity, long sweepIntervalMs) {
        this.sweepThreshold = sweepThreshold;
        this.capacity = capacity;
        this.sweepIntervalMs = sweepIntervalMs;
    }

    @Override
    public synchronized boolean tryAcquire(String key, long nowMillis, Window... windows) {
        if (windows.length == 0) return true;
        if (buckets.size() > sweepThreshold && nowMillis - lastSweep >= sweepIntervalMs) {
            buckets.values().removeIf(bucket -> nowMillis - bucket.events().getLast() >= bucket.retentionMs());
            lastSweep = nowMillis;
        }
        Bucket bucket = buckets.get(key);
        if (bucket == null) {
            if (buckets.size() >= capacity) throw new BizException(429, "上传请求繁忙，请稍后再试");
            long retention = Arrays.stream(windows).mapToLong(Window::millis).max().orElseThrow();
            bucket = new Bucket(new ArrayDeque<>(), retention);
            buckets.put(key, bucket);
        }
        var events = bucket.events();
        while (!events.isEmpty() && nowMillis - events.getFirst() >= bucket.retentionMs()) events.removeFirst();
        for (Window window : windows) {
            long count = window.millis() == bucket.retentionMs() ? events.size()
                : events.stream().filter(at -> nowMillis - at < window.millis()).count();
            if (count >= window.limit()) return false;
        }
        events.addLast(nowMillis);
        return true;
    }
}
