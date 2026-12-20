package com.aiops.schedule;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.DistributedLeaseService;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.gateway.GatewayHomePush;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ScheduleRunLog {
    private static final String INTERRUPTED = "上次运行中断，执行结果未知；未自动重放该次任务";
    private final TaskRepositories.ScheduleRunRepo runs;
    private final TaskRepositories.ScheduledTaskRepo tasks;
    private final GatewayHomePush outbox;
    private final UserRepositories.UserRepo users;
    private DistributedLeaseService leases;
    private TransactionTemplate recoveryTransaction;
    public ScheduleRunLog(TaskRepositories.ScheduleRunRepo runs, TaskRepositories.ScheduledTaskRepo tasks,
                          GatewayHomePush outbox, UserRepositories.UserRepo users) {
        this.runs = runs;
        this.tasks = tasks;
        this.outbox = outbox;
        this.users = users;
    }

    @Autowired(required = false)
    public void setDistributedLeases(DistributedLeaseService leases, PlatformTransactionManager manager) {
        this.leases = leases;
        this.recoveryTransaction = new TransactionTemplate(manager);
    }

    static String leaseKey(Long taskId) { return "schedule:task:" + taskId; }

    @Transactional
    public void start(String key, ScheduledTask task, Instant at, boolean automatic) {
        int changed = tasks.claimRun(task.getId(), key, task.getLastRunAt(), at, automatic);
        if (changed != 1) throw new BizException(409, "任务已变更或本次运行已受理");
        ScheduleRun run = new ScheduleRun();
        run.id = key; run.taskId = task.getId(); run.startedAt = at;
        run.trigger = automatic ? "SCHEDULED" : "MANUAL"; run.state = "RUNNING";
        runs.save(run);
    }

    @Transactional
    public void finish(String key, ScheduledTask task, Instant at, String state, String message) {
        String safe = AuditQueryService.redactOnly(message);
        if (runs.finish(key, state, safe, Instant.now()) != 1) return;
        tasks.finishClaimedRun(task.getId(), key, task.getLastSuccess(), safe);
        if (!"SUCCESS".equals(state) && task.getHostId() != null) {
            users.findByUsername(task.getCreatedBy()).filter(u -> Integer.valueOf(1).equals(u.getStatus())).ifPresent(u ->
                outbox.pushEvent(u.getId(), "schedule", key, task.getHostId(),
                    "定时任务" + ("UNKNOWN".equals(state) ? "结果未知：" : "执行失败：") + task.getName(), "结果：" + safe));
        }
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    @Transactional
    public void recover() {
        if (leases != null) return;
        Instant startup = Instant.ofEpochMilli(java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime());
        for (ScheduleRun run : runs.findByStateAndStartedAtBefore("RUNNING", startup)) {
            recoverRun(run);
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30_000, initialDelay = 5_000)
    public void recoverClusterRuns() {
        if (leases == null) return;
        for (ScheduleRun run : runs.findByStateAndStartedAtBefore("RUNNING", Instant.now())) {
            var lease = leases.reserveWork(leaseKey(run.taskId)).orElse(null);
            if (lease == null) continue;
            try {
                recoveryTransaction.executeWithoutResult(status -> recoverRun(run));
            } finally {
                leases.releaseWork(lease);
            }
        }
    }

    private void recoverRun(ScheduleRun run) {
        if (runs.finish(run.id, "UNKNOWN", INTERRUPTED, Instant.now()) == 1)
            tasks.finishClaimedRun(run.taskId, run.id, null, INTERRUPTED);
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 15 4 * * *")
    @Transactional
    public void prune() { runs.deleteByFinishedAtBefore(Instant.now().minus(30, ChronoUnit.DAYS)); }

    public List<ScheduleRun> recentForTasks(List<Long> taskIds) {
        return taskIds.isEmpty() ? List.of() : runs.findTop50ByTaskIdInOrderByStartedAtDescIdDesc(taskIds);
    }

    public List<ScheduleRun> recent(Long taskId) { return runs.findTop50ByTaskIdOrderByStartedAtDescIdDesc(taskId); }
}
