package com.aiops.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * AI 排查与主机批量任务的执行线程池。Bean 名、容量和关闭行为是运行合同的一部分。
 *
 * <p>编排池（orchestratorExecutor）使用虚拟线程：排查循环中存在阻塞点 ——
 * 等待人工审批（最长 5 分钟）。平台线程池下，多个并发排查同时等待审批会
 * 挂起大量线程、接近耗尽线程池；使用虚拟线程后，阻塞在审批锁存器上的线程
 * 会被 JVM 挂起，不占用平台载体线程，编排能力不会被人工等待拖垮。
 * 准入上限仍由运行服务的 Semaphore 控制，不依赖线程池大小。
 */
@Configuration
public class ExecutionConfig {
    @org.springframework.beans.factory.annotation.Autowired
    private ExecutionActivity activity;

    @Bean("orchestratorExecutor")
    public TaskExecutor orchestratorExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("aiop-orch-");
        if (activity != null) executor.setTaskDecorator(activity::decorate);
        executor.setVirtualThreads(true);
        executor.setTaskTerminationTimeout(15_000L);
        return executor;
    }

    @Bean("hostWorkerExecutor")
    public TaskExecutor hostWorkerExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        if (activity != null) executor.setTaskDecorator(activity::decorate);
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("aiop-host-");
        // 队列满时快速失败，绝不让提交请求的线程亲自去跑 SSH 命令：
        // CallerRuns 会把 HTTP / Agent 调用线程变成执行线程，一次批量就能把它占死。
        executor.setRejectedExecutionHandler(activity == null ? new ThreadPoolExecutor.AbortPolicy()
            : (task, pool) -> activity.rejected(task));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
