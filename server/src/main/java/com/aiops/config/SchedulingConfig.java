package com.aiops.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/** 调度线程与有界执行池分离，耗时 SSH / 模型调用不占用轮询线程。 */
@Configuration
public class SchedulingConfig implements SchedulingConfigurer {
    @org.springframework.beans.factory.annotation.Autowired
    private ExecutionActivity activity;

    @org.springframework.context.annotation.Bean("scheduledWorkExecutor")
    public org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor scheduledWorkExecutor() {
        var executor = new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        if (activity != null) {
            executor.setTaskDecorator(activity::decorate);
            executor.setRejectedExecutionHandler((task, pool) -> activity.rejected(task));
        }
        executor.setCorePoolSize(4); executor.setMaxPoolSize(8); executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("scheduled-work-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }

    @org.springframework.context.annotation.Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("aiops-sched-");
        scheduler.setDaemon(true);
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(taskScheduler());
    }
}
