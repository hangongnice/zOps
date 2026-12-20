package com.aiops.config;

import com.aiops.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemConfigServiceExecutorTest {

    /**
     * 编排池改虚拟线程后，原「最大线程数 >= 准入上限」的断言不再适用：
     * 虚拟线程没有池上限，阻塞（如等人工审批）不占平台载体线程。
     * 不变式改为：编排池上跑的任务必须是虚拟线程；host 执行池维持平台线程池
     * （真实 SSH 连接不适合跑在虚拟线程上，JSch 的阻塞 IO 未适配）。
     */
    @Test
    void orchestratorRunsTasksOnVirtualThreads() throws Exception {
        TaskExecutor orchestrator = new ExecutionConfig().orchestratorExecutor();
        assertTrue(orchestrator instanceof SimpleAsyncTaskExecutor,
            "编排池应是虚拟线程执行器，阻塞等待（审批）不再占用平台线程");

        AtomicBoolean virtual = new AtomicBoolean(false);
        CountDownLatch ran = new CountDownLatch(1);
        orchestrator.execute(() -> {
            virtual.set(Thread.currentThread().isVirtual());
            ran.countDown();
        });
        assertTrue(ran.await(5, TimeUnit.SECONDS), "任务应立即被执行");
        assertTrue(virtual.get(), "编排池执行的必须是虚拟线程");
        ((SimpleAsyncTaskExecutor) orchestrator).close();
    }

    @Test
    void hostWorkerStaysOnPlatformThreadPool() {
        ThreadPoolTaskExecutor executor =
            (ThreadPoolTaskExecutor) new ExecutionConfig().hostWorkerExecutor();
        try {
            assertTrue(executor.getThreadPoolExecutor().getQueue() instanceof SynchronousQueue<?>
                    || executor.getThreadPoolExecutor().getQueue().remainingCapacity() > 0,
                "host 执行池应保留队列语义");
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void admittedDiagnosesAllStartWithoutQueueing() throws Exception {
        TaskExecutor orchestrator = new ExecutionConfig().orchestratorExecutor();
        try {
            int admittedLimit = new AppProperties.Agent().getMaxConcurrentRuns();

            // 虚拟线程执行器没有池/队列上限，这里验证：提交 admittedLimit 个
            // 同时阻塞的任务，全部都能立刻启动（不会像线程池队列那样静默等待）
            int n = Math.max(admittedLimit, 12);
            CountDownLatch allStarted = new CountDownLatch(n);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(n);
            for (int i = 0; i < n; i++) {
                orchestrator.execute(() -> {
                    allStarted.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    done.countDown();
                });
            }
            assertTrue(allStarted.await(5, TimeUnit.SECONDS),
                "全部已受理的排查都应立即开始执行，不应排队");
            release.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
        } finally {
            ((SimpleAsyncTaskExecutor) orchestrator).close();
        }
    }
}
