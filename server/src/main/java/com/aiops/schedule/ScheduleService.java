package com.aiops.schedule;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.common.CronSupport;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 定时任务：到点执行一条只读命令。
 *
 * <p>只允许只读命令 —— 无人值守时执行写操作，出问题没人能拦住。
 */
@Service
public class ScheduleService {

    private static final Logger log = LoggerFactory.getLogger(ScheduleService.class);
    private static final int EXEC_TIMEOUT_SECONDS = 30;
    private static final int MAX_RESULT_CHARS = 4000;

    private final TaskRepositories.ScheduledTaskRepo repo;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final UserRepositories.UserRepo userRepo;
    @Autowired private ScheduleRunLog runLog;
    @Autowired(required = false)
    private DistributedLeaseService leases;
    @Autowired(required = false)
    private com.aiops.config.SystemConfigService platformConfig;

    public ScheduleService(TaskRepositories.ScheduledTaskRepo repo, HostService hostService,
                           SshExecutor ssh, CommandGuard guard, AuditQueryService audit) {
        this(repo, hostService, ssh, guard, audit, null);
    }

    @Autowired
    public ScheduleService(TaskRepositories.ScheduledTaskRepo repo, HostService hostService,
                           SshExecutor ssh, CommandGuard guard, AuditQueryService audit,
                           UserRepositories.UserRepo userRepo) {
        this.repo = repo;
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.userRepo = userRepo;
    }

    @Transactional(readOnly = true)
    public List<ScheduledTask> list(String username, boolean admin) {
        if (admin) return repo.findAllByOrderByIdAsc();
        if (username == null) return List.of();
        // MySQL 排序规则可能忽略大小写，保留应用层精确匹配。
        return repo.findByCreatedByOrderByIdAsc(username).stream()
            .filter(t -> username.equals(t.getCreatedBy())).toList();
    }

    @Transactional
    public ScheduledTask create(ScheduledTask req, String operator) {
        validate(req);
        // 归属校验：定时任务只能建在自己名下的主机上。
        // 少了这一条，任何登录用户都能把任务指向别人的主机，
        // 到点后用别人的 SSH 凭据执行命令并把输出拿回自己手里。
        assertHostUsable(req.getHostId(), operator);
        ScheduledTask t = new ScheduledTask();
        apply(t, req);
        t.setCreatedBy(operator);
        return repo.save(t);
    }

    @Transactional
    public ScheduledTask update(Long id, ScheduledTask req, String operator) {
        ScheduledTask t = requireOwned(id, operator);
        validate(req);
        assertHostUsable(req.getHostId(), operator);
        apply(t, req);
        return repo.save(t);
    }

    @Transactional
    public void delete(Long id, String operator) {
        repo.delete(requireOwned(id, operator));
    }

    /** 立即执行一次，返回执行摘要。 */
    public Map<String, Object> runNow(Long id, String operator) {
        ScheduledTask t = requireOwned(id, operator);
        if (!active.add(id)) throw new BizException(409, "任务正在执行，请等待完成");
        try { t = executeWithLease(id, t); } finally { active.remove(id); }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", t.getLastSuccess() != null && t.getLastSuccess() == 1);
        m.put("uncertain", t.getLastSuccess() == null);
        m.put("result", t.getLastResult());
        m.put("runAt", t.getLastRunAt());
        return m;
    }

    private final java.util.Set<Long> active = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private org.springframework.core.task.TaskExecutor executor = Runnable::run;

    @Autowired
    public void setScheduledExecutor(@org.springframework.beans.factory.annotation.Qualifier("scheduledWorkExecutor")
                                     org.springframework.core.task.TaskExecutor executor) { this.executor = executor; }

    /** 调度线程只分发；同一任务执行中合并触发，空闲任务不互相等待。 */
    @Scheduled(fixedRate = 1000, initialDelay = 15_000)
    public void tick() {
        ZonedDateTime now = ZonedDateTime.now();
        for (ScheduledTask candidate : repo.findByEnabled(1)) {
            if (!due(candidate, now) || !active.add(candidate.getId())) continue;
            try {
                executor.execute(() -> {
                    try {
                        executeWithLease(candidate.getId(), null);
                    } catch (RuntimeException e) { log.error("定时任务执行失败", e); }
                    finally { active.remove(candidate.getId()); }
                });
            } catch (RuntimeException e) {
                active.remove(candidate.getId());
                log.warn("定时任务执行队列已满，稍后重试：{}", candidate.getId());
            }
        }
    }

    private ScheduledTask executeWithLease(Long taskId, ScheduledTask manualTask) {
        if (leases == null) return executeIfDue(taskId, manualTask, null);
        var lease = leases.reserveWork(ScheduleRunLog.leaseKey(taskId)).orElse(null);
        if (lease == null) {
            if (manualTask != null) throw new BizException(409, "任务正在执行，请等待完成");
            return null;
        }
        try {
            return executeIfDue(taskId, manualTask, lease);
        } finally {
            leases.releaseWork(lease);
        }
    }

    private ScheduledTask executeIfDue(Long taskId, ScheduledTask manualTask, LeaseHandle lease) {
        if (manualTask != null) return executeTracked(manualTask, false, lease);
        ScheduledTask task = repo.findById(taskId).orElse(null);
        if (task == null || !Integer.valueOf(1).equals(task.getEnabled()) || !due(task, ZonedDateTime.now())) return null;
        return executeTracked(task, true, lease);
    }

    private boolean due(ScheduledTask t, ZonedDateTime nowMinute) {
        return CronSupport.due(t.getCronExpr(), t.getLastRunAt(), t.getCreatedAt(), nowMinute);
    }

    public record TaskRunView(Long taskId, String taskName, Long currentHostId, ScheduleRun run) {}

    /** 沿用任务列表的创建人/管理员范围。历史记录没有保存原始主机，故注明当前绑定。 */
    @Transactional(readOnly = true)
    public List<TaskRunView> recentHistory(String operator, boolean platformAdmin) {
        var visible = list(operator, platformAdmin).stream().collect(
            java.util.stream.Collectors.toMap(ScheduledTask::getId, t -> t));
        return runLog.recentForTasks(List.copyOf(visible.keySet())).stream()
            .filter(run -> visible.containsKey(run.taskId))
            .map(run -> {
                var task = visible.get(run.taskId);
                return new TaskRunView(run.taskId, task.getName(), task.getHostId(), run);
            }).toList();
    }

    public List<ScheduleRun> history(Long id, String operator, boolean platformAdmin) {
        if (platformAdmin) require(id);
        else requireOwned(id, operator);
        return runLog.recent(id);
    }

    private ScheduledTask executeTracked(ScheduledTask t, boolean automatic, LeaseHandle lease) {
        Instant startedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String key = java.util.UUID.randomUUID().toString();
        writeWhileOwned(lease, () -> runLog.start(key, t, startedAt, automatic));
        try {
            execute(t, startedAt, lease);
        } catch (RuntimeException e) {
            boolean missing = e instanceof BizException biz && biz.getCode() == 404;
            t.setLastSuccess(0);
            writeWhileOwned(lease, () -> {
                if (missing && automatic) repo.disableMissingHost(t.getId(), t.getHostId());
                runLog.finish(key, t, startedAt, "NOT_RUN", truncate(missing && automatic
                    ? "任务已暂停：目标主机不存在，请重新选择主机后启用。" : "执行失败：" + e.getMessage()));
            });
            throw e;
        }
        String state = t.getLastSuccess() == null ? "UNKNOWN" : t.getLastSuccess() == 1 ? "SUCCESS" : "FAILED";
        writeWhileOwned(lease, () -> runLog.finish(key, t, startedAt, state, t.getLastResult()));
        return t;
    }

    private void writeWhileOwned(LeaseHandle lease, Runnable write) {
        if (lease == null) write.run();
        else leases.writeWhileOwned(lease, write);
    }

    private void execute(ScheduledTask t, Instant startedAt, LeaseHandle lease) {
        if (userRepo != null && userRepo.findByUsername(t.getCreatedBy())
            .filter(u -> Integer.valueOf(1).equals(u.getStatus())).isEmpty()) {
            throw new BizException(403, "任务所属账号不可用，已停止执行");
        }
        // 兜底复核主机归属：即便历史脏数据把任务指向了别人的主机，执行前也拦住。
        // 放在 try 之外，让越权以 403 抛出，而不是被当成"执行失败"写进 lastResult。
        Host host = assertHostUsable(t.getHostId(), t.getCreatedBy());

        var decision = guard.check(t.getCommand(), CommandAudit.SOURCE_SCHEDULE);
        if (!decision.allowed()) {
            audit.recordForHost(host, t.getCreatedBy(), t.getCommand(),
                CommandAudit.SOURCE_SCHEDULE, false, decision.getReason(), null, null, null, 0);
            t.setLastRunAt(startedAt);
            t.setLastSuccess(0);
            t.setLastResult("命令被拒绝：" + decision.getReason()
                + "。定时任务只允许只读命令");
            return;
        }
        try {
            String password = hostService.decryptPassword(host);
            if (lease != null) leases.requireWorkLease(lease);
            SshExecResult r = ssh.exec(host, password, t.getCommand(), EXEC_TIMEOUT_SECONDS);
            String out = (r.stdout() == null ? "" : r.stdout())
                + (r.stderr() == null || r.stderr().isBlank()
                    ? "" : "\n[stderr]\n" + r.stderr());
            audit.recordForHost(host, t.getCreatedBy(), t.getCommand(),
                CommandAudit.SOURCE_SCHEDULE, true, null,
                r.exitCode(), r.stdout(), r.stderr(), r.durationMs());
            t.setLastRunAt(startedAt);
            boolean unknown = r.isTimedOut() || (!r.notSent() && (r.exitCode() == null || r.exitCode() < 0));
            t.setLastSuccess(unknown ? null : Integer.valueOf(r.isSuccess() ? 1 : 0));
            // 连接失败时 stdout/stderr 都是空的，但 r.errorMessage() 里有原因
            // （例如「连接超时：主机不可达或被防火墙拦截」）。
            // 只记「（无输出）」等于把失败原因丢掉 —— 用户看到任务红了却不知道为什么。
            String result = out;
            if (result.isBlank() && r.errorMessage() != null && !r.errorMessage().isBlank()) {
                result = r.errorMessage();
            }
            String reason = r.isTimedOut() ? "执行超时，结果未知。" : unknown ? "未收到退出状态，执行结果未知。" : "";
            t.setLastResult(truncate(reason + (result.isBlank() ? "（无输出）" : result)));
        } catch (DistributedLeaseService.LeaseLostException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("定时任务 {} 无法确认执行结果", t.getId(), e);
            t.setLastRunAt(startedAt);
            t.setLastSuccess(null);
            t.setLastResult(truncate("执行结果未知：" + e.getMessage()));
        }
    }

    private static String truncate(String s) {
        return s.length() > MAX_RESULT_CHARS ? s.substring(0, MAX_RESULT_CHARS) : s;
    }

    private void validate(ScheduledTask req) {
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(400, "请填写任务名");
        }
        if (req.getHostId() == null) {
            throw new BizException(400, "请选择目标主机");
        }
        if (req.getCommand() == null || req.getCommand().isBlank()) {
            throw new BizException(400, "请填写要执行的命令");
        }
        if (req.getGroupName() != null && req.getGroupName().trim().length() > 64) {
            throw new BizException(400, "分组名过长（上限 64 字）");
        }
        try {
            CronExpression.parse(normalizeCron(req.getCronExpr()));
        } catch (RuntimeException e) {
            throw new BizException(400, "cron 表达式不合法：" + req.getCronExpr());
        }
    }

    /**
     * 把常见的 5 段 Unix cron（分 时 日 月 周）补成 Spring 的 6 段（秒 分 时 日 月 周）。
     *
     * <p>界面上给用户看的是标准 5 段写法（{@code 0 9 * * *} = 每天 09:00），
     * 而 Spring 的 {@link CronExpression} 认的是 6 段，直接 parse 5 段必然报错，
     * 定时任务功能等于不可用。这里做一次兼容归一：5 段补秒位，6 段原样放行。
     */
    static String normalizeCron(String raw) {
        return CronSupport.normalize(raw);
    }

    private void apply(ScheduledTask target, ScheduledTask req) {
        target.setName(req.getName().trim());
        target.setGroupName(req.getGroupName() == null || req.getGroupName().isBlank()
            ? null : req.getGroupName().trim());
        // 存归一后的 6 段写法，保证 due() 解析与前端展示的口径一致
        target.setCronExpr(normalizeCron(req.getCronExpr()));
        target.setHostId(req.getHostId());
        target.setCommand(req.getCommand().trim());
        target.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
    }

    /** 导入结果：成功入库的条数，以及被跳过的条目与原因。 */
    public record ImportResult(int imported, List<String> skipped) {
    }

    /**
     * 批量导入定时任务。
     *
     * <p>同名（同一账号下已存在）一律跳过，不覆盖；主机不可用、cron 不合法的条目
     * 也跳过并写明原因 —— 导入是「把别处的配置搬过来」，最不该发生的是悄悄改掉
     * 本机正在跑的任务。
     */
    @Transactional
    public ImportResult importAll(List<ScheduledTask> incoming, String operator) {
        List<String> skipped = new ArrayList<>();
        Set<String> existing = new HashSet<>();
        for (ScheduledTask t : list(operator, false)) existing.add(t.getName());
        int imported = 0;
        for (ScheduledTask in : incoming) {
            String name = in == null || in.getName() == null ? "" : in.getName().trim();
            if (name.isEmpty()) {
                continue;
            }
            if (existing.contains(name)) {
                skipped.add(name + "（同名任务已存在）");
                continue;
            }
            try {
                validate(in);
                assertHostUsable(in.getHostId(), operator);
            } catch (BizException e) {
                skipped.add(name + "（" + e.getMessage() + "）");
                continue;
            }
            ScheduledTask t = new ScheduledTask();
            apply(t, in);
            t.setCreatedBy(operator);
            repo.save(t);
            existing.add(name);
            imported++;
        }
        return new ImportResult(imported, skipped);
    }

    private ScheduledTask require(Long id) {
        return repo.findById(id).orElseThrow(() -> new BizException(404, "找不到这个定时任务"));
    }

    /**
     * 取任务并校验归属：只有创建人本人能改、删、立即执行它。
     *
     * <p>与主机归属同一把尺子（{@link HostService#assertCanManage}）：定时任务是
     * 「我的主机 + 我的命令 + 我的 cron」，任何一环被别人操作都是越权。
     */
    private ScheduledTask requireOwned(Long id, String operator) {
        ScheduledTask t = require(id);
        String owner = t.getCreatedBy();
        if (owner == null || !owner.equals(operator)) {
            throw new BizException(403, "只有创建这个定时任务的人可以修改、删除或执行它");
        }
        return t;
    }

    /**
     * 校验这台主机当前用户有权使用（执行命令）。
     *
     * <p>复用主机侧的归属判定，不另立一套规则：管理员也不例外，只能用自己添加的主机。
     */
    private Host assertHostUsable(Long hostId, String operator) {
        if (hostId == null) {
            throw new BizException(400, "请选择目标主机");
        }
        if (operator == null) {
            throw new BizException(403, "任务没有归属人，无法执行");
        }
        Host host = hostService.require(hostId);
        hostService.assertCanUse(host, operator);
        return host;
    }
}
