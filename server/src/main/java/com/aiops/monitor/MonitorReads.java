package com.aiops.monitor;

import com.aiops.common.BizException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;

/**
 * 合并同一可见范围内的短时间重复查询。只在登记/移除时持锁，查库和等待都在锁外。
 * 同一键的调用共用查询起点，不给旧结果贴上新的时间。缓存同时限制键数和指标行数。
 */
final class MonitorReads<K, V> {
    private static final int MAX_KEYS = 32;
    private static final int MAX_WAITERS = 200;

    private final LinkedHashMap<K, Entry<V>> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Clock clock;
    private final Duration ttl;
    private final int maxQueries;
    private final int waitSeconds;
    private final int maxRows;
    private final ToIntBiFunction<K, V> rows;
    private int active;
    private int waiting;
    private int cachedRows;

    private static final class Entry<V> {
        final Instant at;
        final CompletableFuture<V> result = new CompletableFuture<>();
        int rows;

        Entry(Instant at) {
            this.at = at;
        }
    }

    MonitorReads(Clock clock, Duration ttl, int maxQueries, int waitSeconds,
                 int maxRows, ToIntBiFunction<K, V> rows) {
        this.clock = clock;
        this.ttl = ttl;
        this.maxQueries = maxQueries;
        this.waitSeconds = waitSeconds;
        this.maxRows = maxRows;
        this.rows = rows;
    }

    V get(K key, long cursorMillis, Function<Instant, V> query) {
        // 上层若自带事务，既不等待其他连接，也不把未提交的结果发布给其他请求。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return query.apply(clock.instant());
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(waitSeconds);
        for (;;) {
            Entry<V> entry;
            Instant now;
            boolean owner;
            synchronized (this) {
                if (deadline - System.nanoTime() <= 0) throw busy();
                now = clock.instant();
                entry = entries.get(key);
                if (entry != null && entry.result.isDone()) {
                    if (usable(entry, now, cursorMillis)) return entry.result.join();
                    entries.remove(key);
                    cachedRows -= entry.rows;
                    entry = null;
                }
                owner = entry == null;
                if (owner) {
                    if (active >= maxQueries) throw busy();
                    entry = new Entry<>(now);
                    entries.put(key, entry);
                    active++;
                } else {
                    if (waiting >= MAX_WAITERS) throw busy();
                    waiting++;
                }
            }
            if (owner) return execute(key, entry, query);
            V value = await(entry, deadline);
            // 到达时旧查询已经超出 TTL 或早于本次游标，等它释放名额后重读。
            if (usable(entry, now, cursorMillis)) return value;
        }
    }

    private boolean usable(Entry<V> entry, Instant now, long cursorMillis) {
        return entry.at.toEpochMilli() >= cursorMillis
            && !now.isBefore(entry.at) && now.isBefore(entry.at.plus(ttl));
    }

    private V execute(K key, Entry<V> entry, Function<Instant, V> query) {
        try {
            V value = query.apply(entry.at);
            int count = rows.applyAsInt(key, value);
            synchronized (this) {
                if (count > maxRows || !clock.instant().isBefore(entry.at.plus(ttl))) {
                    entries.remove(key);
                } else {
                    entry.rows = count;
                    cachedRows += count;
                    var oldest = entries.values().iterator();
                    while ((cachedRows > maxRows || entries.size() > MAX_KEYS) && oldest.hasNext()) {
                        Entry<V> candidate = oldest.next();
                        if (candidate != entry && !candidate.result.isDone()) continue;
                        cachedRows -= candidate.rows;
                        oldest.remove();
                    }
                }
                active--;
                entry.result.complete(value);
            }
            return value;
        } catch (RuntimeException | Error failure) {
            synchronized (this) {
                active--;
                entries.remove(key);
                entry.result.completeExceptionally(failure);
            }
            throw failure;
        }
    }

    private V await(Entry<V> entry, long deadline) {
        try {
            return entry.result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw busy();
        } catch (TimeoutException timeout) {
            throw busy();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw busy();
        } finally {
            synchronized (this) {
                waiting--;
            }
        }
    }

    private static BizException busy() {
        return new BizException(503, "监控查询繁忙，请稍后重试");
    }
}
