package com.aiops.metric;

import com.aiops.host.Host;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * 只为每台已启用主机保留一个到期时间，不在等待队列里长驻主机凭据、Future 或连接。
 * 快照更新只负责增删和调整间隔。独立调度线程按到期时间唤醒，工作线程完成后立即补位。
 */
public final class HostPollScheduler implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(HostPollScheduler.class);

    public enum Outcome { SUCCESS, FAILED, BUSY, DEFERRED }

    @FunctionalInterface
    public interface Poll {
        Outcome run(long id, long intervalMs);
    }

    private record Due(long id, Instant time) { }

    private final String name;
    private final ThreadPoolExecutor pool;
    private final Map<Long, Instant> lastAttempt;
    private final Poll poll;
    // 以下字段均在 this 的监视器内访问。SSH、数据库和配置读取在锁外执行。
    private final TreeSet<Due> pending = new TreeSet<>(
        Comparator.comparing(Due::time).thenComparingLong(Due::id));
    private final Set<Long> running = new HashSet<>();
    private Map<Long, Long> intervals = Map.of();
    private Thread dispatcher;
    private boolean closed;
    private int successes, failures, busy, deferred;

    public HostPollScheduler(String name, ThreadPoolExecutor pool, Map<Long, Instant> lastAttempt, Poll poll) {
        this.name = name;
        this.pool = pool;
        this.lastAttempt = lastAttempt;
        this.poll = poll;
    }

    public static ThreadPoolExecutor workers(String name, int width) {
        return new ThreadPoolExecutor(width, width, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(width * 4), Thread.ofVirtual().name(name + "-", 0).factory(),
            new ThreadPoolExecutor.AbortPolicy());
    }

    /** 每次刷新保留旧主机的排队位置和重试时间，只有首次加入的主机需要错峰。 */
    public synchronized void refresh(Map<Long, Long> periods, long spreadMs) {
        if (closed) return;
        Instant now = Instant.now();
        if (!periods.equals(intervals)) rebuild(periods, spreadMs, now);
        if (!pending.isEmpty() && dispatcher == null) {
            dispatcher = Thread.ofVirtual().name(name + "-dispatcher").start(this::dispatch);
        }
        if (successes + failures + busy + deferred > 0) {
            long lag = pending.isEmpty() ? 0 : Math.max(0, Duration.between(pending.first().time(), now).toMillis());
            log.info("{} 上个刷新周期成功 {}，失败 {}，忙碌 {}，暂缓 {}，运行 {}，最长待调度延迟 {}ms",
                name, successes, failures, busy, deferred, running.size(), lag);
            successes = failures = busy = deferred = 0;
        }
        notifyAll();
    }

    private void rebuild(Map<Long, Long> periods, long spreadMs, Instant now) {
        Map<Long, Instant> previous = new HashMap<>();
        for (Due item : pending) previous.put(item.id(), item.time());
        pending.clear();
        int index = 0;
        for (var entry : periods.entrySet()) {
            long id = entry.getKey();
            long period = entry.getValue();
            long offset = (long) (Math.min(period, Math.max(0, spreadMs)) * ((double) index++ / periods.size()));
            if (running.contains(id)) continue;
            Instant due = previous.get(id);
            Instant last = lastAttempt.get(id);
            if (last != null && (due == null || !entry.getValue().equals(intervals.get(id)))) {
                due = last.plusMillis(period);
            }
            if (due == null) due = now.plusMillis(offset);
            pending.add(new Due(id, due));
        }
        intervals = Map.copyOf(periods);
    }

    private synchronized Due take() throws InterruptedException {
        while (!closed) {
            if (running.size() >= pool.getMaximumPoolSize() || pending.isEmpty()) {
                wait();
                continue;
            }
            Due first = pending.first();
            Duration until = Duration.between(Instant.now(), first.time());
            if (until.isPositive()) {
                wait(Math.max(1, until.toMillis()));
                continue;
            }
            pending.pollFirst();
            running.add(first.id());
            return first;
        }
        return null;
    }

    private void dispatch() {
        try {
            while (true) {
                Due next = take();
                if (next == null) return;
                try {
                    pool.execute(() -> execute(next.id()));
                } catch (RejectedExecutionException full) {
                    finish(next.id(), Outcome.BUSY, lastAttempt.get(next.id()));
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    private void execute(long id) {
        Instant before = lastAttempt.get(id);
        Outcome outcome = Outcome.FAILED;
        try {
            Long period;
            synchronized (this) { period = intervals.get(id); }
            if (period == null || Thread.currentThread().isInterrupted()) {
                outcome = Outcome.BUSY;
                return;
            }
            outcome = poll.run(id, period);
        } catch (RuntimeException ex) {
            log.warn("{} 主机 {} 调度异常：{}", name, id, ex.getClass().getSimpleName());
        } finally {
            finish(id, outcome, before);
        }
    }

    private synchronized void finish(long id, Outcome outcome, Instant before) {
        running.remove(id);
        switch (outcome) {
            case SUCCESS -> successes++;
            case FAILED -> failures++;
            case BUSY -> busy++;
            case DEFERRED -> deferred++;
        }
        Long period = intervals.get(id);
        if (!closed && period != null) {
            Instant now = Instant.now();
            Instant last = lastAttempt.get(id);
            Instant due = last == null ? null : last.plusMillis(period);
            // 未获得许可、租约或主机已被删除均不消耗采样间隔，也不能在空闲时忙等。
            if (due == null || (!due.isAfter(now) && Objects.equals(before, last))) {
                due = now.plusMillis(outcome == Outcome.BUSY ? 1000 : Math.min(period, 10_000));
            }
            pending.add(new Due(id, due));
        }
        notifyAll();
    }

    /** 同步单轮入口使用有限滑动窗口，保持原有整轮超时并回收未完成的任务。 */
    public int runOnce(List<Host> hosts, Duration timeout, Predicate<Host> work) {
        var completion = new ExecutorCompletionService<Boolean>(pool);
        Set<Future<Boolean>> outstanding = new HashSet<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        int index = 0;
        int ok = 0;
        try {
            while (index < hosts.size() || !outstanding.isEmpty()) {
                while (index < hosts.size() && outstanding.size() < pool.getMaximumPoolSize()) {
                    Host h = hosts.get(index++);
                    outstanding.add(completion.submit(() -> work.test(h)));
                }
                Future<Boolean> result = completion.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (result == null) break;
                outstanding.remove(result);
                try {
                    if (Boolean.TRUE.equals(result.get())) ok++;
                } catch (ExecutionException failed) {
                    log.warn("{} 单台任务失败：{}", name, failed.getCause().getClass().getSimpleName());
                }
                if (System.nanoTime() >= deadline) break;
            }
        } catch (RejectedExecutionException full) {
            log.debug("{} 工作队列已满或正在关闭", name);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            outstanding.forEach(f -> f.cancel(true));
        }
        return ok;
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            intervals = Map.of();
            pending.clear();
            if (dispatcher != null) dispatcher.interrupt();
            notifyAll();
        }
        pool.shutdownNow();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) log.warn("{} 停机时仍有任务尚未退出", name);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
