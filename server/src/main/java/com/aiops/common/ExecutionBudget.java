package com.aiops.common;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.BooleanSupplier;

/** 整次任务（会诊和执行）共享的单调时钟预算；子线程须显式继承同一个截止时间。 */
public final class ExecutionBudget implements AutoCloseable {
    private static final ThreadLocal<ExecutionBudget> CURRENT = new ThreadLocal<>();
    private final ExecutionBudget previous;
    private final LongSupplier clock;
    private final long started;
    private final long nanos;

    public ExecutionBudget(long seconds) {
        this(seconds, System::nanoTime);
    }

    ExecutionBudget(long seconds, LongSupplier clock) {
        this.previous = CURRENT.get();
        this.clock = clock;
        this.started = clock.getAsLong();
        this.nanos = seconds <= 0 ? Long.MAX_VALUE : Duration.ofSeconds(seconds).toNanos();
        CURRENT.set(this);
    }

    public static boolean expired() {
        ExecutionBudget budget = CURRENT.get();
        return budget != null && budget.remaining() <= 0;
    }

    /** 预算字段不可变，可以将当前截止时间带到子代理工作线程。 */
    public static ExecutionBudget capture() {
        return CURRENT.get();
    }

    /** 可在取消监视线程中读取，不能在那里重新读取 ThreadLocal。 */
    public static BooleanSupplier expirySignal() {
        ExecutionBudget budget = CURRENT.get();
        return budget == null ? () -> false : () -> budget.remaining() <= 0;
    }

    public static Binding inherit(ExecutionBudget budget) {
        return new Binding(budget);
    }

    /** 只绑定既有预算，不重新计时；关闭时恢复线程池原有的上下文。 */
    public static final class Binding implements AutoCloseable {
        private final ExecutionBudget previous = CURRENT.get();

        private Binding(ExecutionBudget budget) {
            if (budget == null) CURRENT.remove(); else CURRENT.set(budget);
        }

        @Override public void close() {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }

    public static void check() {
        if (expired()) throw new BizException(408, "本次任务已达到总时长上限，已停止启动后续操作；已执行的操作请查看记录。");
    }

    public static Duration limit(Duration configured) {
        check();
        ExecutionBudget budget = CURRENT.get();
        if (budget == null) return configured;
        return Duration.ofNanos(Math.min(configured.toNanos(), Math.max(1, budget.remaining())));
    }

    private long remaining() {
        return nanos == Long.MAX_VALUE ? Long.MAX_VALUE : nanos - (clock.getAsLong() - started);
    }

    @Override public void close() {
        if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
    }
}
