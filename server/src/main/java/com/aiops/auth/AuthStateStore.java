package com.aiops.auth;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Short-lived authentication state. A replacement succeeds only for the value the caller observed. */
public interface AuthStateStore {
    String CHALLENGE_PREFIX = "captcha:challenge:";

    String get(String key, long now);

    boolean replace(String key, String expected, String value, long ttlMs, long now);

    void remove(String key);

    boolean createChallenge(String id, String value, int maxEntries, long ttlMs, long now);

    final class Memory implements AuthStateStore {
        private record Entry(String value, long expiresAt) { }
        private final Map<String, Entry> entries = new HashMap<>();
        private long nextSweep;

        @Override
        public synchronized String get(String key, long now) {
            if (now >= nextSweep) {
                entries.values().removeIf(entry -> entry.expiresAt() <= now);
                nextSweep = now + 60_000;
            }
            Entry entry = entries.get(key);
            if (entry == null) return null;
            if (entry.expiresAt() > now) return entry.value();
            entries.remove(key);
            return null;
        }

        @Override
        public synchronized boolean replace(String key, String expected, String value, long ttlMs, long now) {
            if (!Objects.equals(get(key, now), expected)) return false;
            if (value == null || ttlMs <= 0) entries.remove(key);
            else entries.put(key, new Entry(value, now + ttlMs));
            return true;
        }

        @Override
        public synchronized void remove(String key) {
            entries.remove(key);
        }

        @Override
        public synchronized boolean createChallenge(String id, String value, int maxEntries, long ttlMs, long now) {
            long count = entries.entrySet().stream()
                .filter(e -> e.getKey().startsWith(CHALLENGE_PREFIX) && e.getValue().expiresAt() > now)
                .count();
            return count < maxEntries && replace(CHALLENGE_PREFIX + id, null, value, ttlMs, now);
        }

        synchronized int size(String prefix, long now) {
            return (int) entries.entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix) && e.getValue().expiresAt() > now).count();
        }
    }
}
