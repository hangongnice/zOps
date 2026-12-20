package com.aiops.agent;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 计划级授权：用户批准一份部署计划后，该计划内的普通写操作不再逐条弹审批。
 *
 * <p>只影响 NORMAL_WRITE。危险档仍由护栏及执行模式判定 ——
 * 批准一份计划不等于授权删除数据。
 *
 * <p>用 ThreadLocal 绑定当前执行线程：工具调用与 runLoop 同线程，
 * 存的是 AtomicBoolean 引用，所以用户在执行过程中点「批准」也能立刻生效。
 */
public final class PlanApproval {

    private static final ThreadLocal<AtomicBoolean> CURRENT = new ThreadLocal<>();

    private PlanApproval() {
    }

    /** 绑定当前线程的计划授权开关（由 runLoop 在会话开始时设置）。 */
    public static void bind(AtomicBoolean approved) {
        CURRENT.set(approved);
    }

    public static void unbind() {
        CURRENT.remove();
    }

    /** 当前会话的计划是否已被批准。没有绑定时一律按「未批准」处理。 */
    public static boolean isApproved() {
        AtomicBoolean b = CURRENT.get();
        return b != null && b.get();
    }

    /**
     * 当前线程绑定的标志（可能为 null）。
     *
     * <p>子代理跑在固定线程池里，ThreadLocal 不会自动继承 ——
     * 提交任务时把这里的引用显式带过去，让子代理也遵守同一份计划授权。
     */
    public static AtomicBoolean current() {
        return CURRENT.get();
    }
}
