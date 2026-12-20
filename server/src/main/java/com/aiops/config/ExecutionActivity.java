package com.aiops.config;

import com.aiops.common.BizException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** 版本切换与请求/后台任务互斥；占用可在不同线程释放。 */
@Component
public class ExecutionActivity {
    private final long idleWaitNanos;
    private int active;
    private boolean changing;

    public ExecutionActivity() {
        this(Duration.ofSeconds(3));
    }

    ExecutionActivity(Duration idleWait) {
        idleWaitNanos = idleWait.toNanos();
    }

    public synchronized Permit begin() {
        if (changing) throw new BizException(409, "平台正在切换版本，请稍后重试");
        active++;
        return new Permit();
    }

    public <T> T changeWhenIdle(Supplier<T> action) {
        synchronized (this) {
            long deadline = System.nanoTime() + idleWaitNanos;
            while (active > 0 && !changing) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new BizException(409, "仍有操作或终端连接未结束，请稍后再试；长时间占用时请检查运行中的任务和终端");
                try {
                    // 已准入任务还可能再次调用 SSH；等待期间允许它们完成，不提前关闭准入。
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new BizException(409, "等待切换已中断，请稍后重试");
                }
            }
            if (changing) throw new BizException(409, "平台正在切换版本，请稍后重试");
            // 同一把锁中取得空闲并关闭新准入，避免等待结束到切换开始之间插入任务。
            changing = true;
        }
        try { return action.get(); }
        finally {
            synchronized (this) {
                changing = false;
                notifyAll();
            }
        }
    }

    /** 提交时即占用，避免排队中的任务被漏掉；提交失败由执行器入口处理。 */
    public Runnable decorate(Runnable task) {
        return new TrackedTask(task, begin());
    }

    public void rejected(Runnable task) {
        if (task instanceof TrackedTask tracked) tracked.close();
        throw new java.util.concurrent.RejectedExecutionException("任务队列已满或执行器已关闭");
    }

    private final class TrackedTask implements Runnable, AutoCloseable {
        private final Runnable task;
        private final Permit permit;
        private TrackedTask(Runnable task, Permit permit) { this.task = task; this.permit = permit; }
        @Override public void run() { try { task.run(); } finally { close(); } }
        @Override public void close() { permit.close(); }
    }

    public final class Permit implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();
        @Override public void close() {
            if (closed.compareAndSet(false, true)) synchronized (ExecutionActivity.this) {
                active--;
                ExecutionActivity.this.notifyAll();
            }
        }
    }
}
