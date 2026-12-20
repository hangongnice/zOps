package com.aiops.batch;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.repo.TaskRepositories;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
/** 批量任务的执行引擎：并发下发到多台主机、收集结果。汇总由调用方（工具层）按逐台结果自行渲染。 */
@Service
public class BatchEngine {
    private static final Logger log = LoggerFactory.getLogger(BatchEngine.class);
    /** 单次批量最多下发多少台：防止一次请求把工作线程和 SSH 连接长期占满。 */
    static final int MAX_BATCH_HOSTS = 50;
    private final TaskRepositories.BatchTaskRepo taskRepo;
    private final TaskRepositories.BatchHostResultRepo resultRepo;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final TaskExecutor hostExecutor;
    private final java.util.Set<Long> activeBatches = ConcurrentHashMap.newKeySet();
    /** 本进程启动时刻：早于它创建的 RUNNING 批次一定是上一个进程留下的。 */
    private final Instant processStart = Instant.now();
    public BatchEngine(TaskRepositories.BatchTaskRepo taskRepo, TaskRepositories.BatchHostResultRepo resultRepo,
                       HostService hostService, SshExecutor ssh, CommandGuard guard,
                       AuditQueryService audit,
                       @Qualifier("hostWorkerExecutor") TaskExecutor hostExecutor) {
        this.taskRepo = taskRepo;
        this.resultRepo = resultRepo;
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.hostExecutor = hostExecutor;
    }

    /**
     * 启动对账：把上一个进程遗留的 RUNNING 批量任务收尾。
     *
     * <p>批量任务一落库就是 RUNNING，只有 {@link #run} 跑完才改成 SUCCESS / FAILED。
     * 进程被 kill / 断电时这两步都执行不到，库里那条 RUNNING 永远没人改 ——
     * 界面上这些批次就永远显示「运行中」。启动时统一收尾成 FAILED 并写清原因。
     *
     * <p>只动「上次进程留下的」：本进程正在跑的批次创建时间一定晚于 processStart。
     * 只写数据库，不碰 SSH / 模型 / 邮件 —— 启动阶段不能挂长耗时外部调用。
     */
    @org.springframework.context.event.EventListener(
        org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void reconcileStaleRunningTasks() {
        BatchTask probe = new BatchTask();
        probe.setStatus(BatchTask.STATUS_RUNNING);
        List<BatchTask> running = taskRepo.findAll(org.springframework.data.domain.Example.of(probe));
        for (BatchTask t : running) {
            // 状态再判一次：对账可能被重复触发（重启、手工调用），已经收过的不能再动
            if (!BatchTask.STATUS_RUNNING.equals(t.getStatus())) {
                continue;
            }
            if (t.getCreatedAt() == null || !t.getCreatedAt().isBefore(processStart)) {
                continue;
            }
            resultRepo.interruptInFlight(t.getId());
            var rows = resultRepo.findByBatchIdOrderByIdAsc(t.getId());
            boolean unknown = rows.size() != t.getHostCount() || rows.stream().anyMatch(r -> "UNKNOWN".equals(r.getRunState()));
            int completed = (int) rows.stream().filter(r -> "SUCCESS".equals(r.getRunState())).count();
            t.setOkCount(completed);
            t.setStatus(unknown ? BatchTask.STATUS_UNKNOWN : completed == t.getHostCount() ? BatchTask.STATUS_SUCCESS : BatchTask.STATUS_FAILED);
            t.setErrorMessage("执行被中断（服务重启）；按各主机的记录核对，未自动重放");
            t.setFinishedAt(Instant.now());
            taskRepo.save(t);
            log.warn("收尾上一个进程遗留的批量任务 id={}（创建于 {}）", t.getId(), t.getCreatedAt());
        }
    }

    @org.springframework.transaction.annotation.Transactional
    public BatchTask createTask(List<Long> hostIds, String question, String command,
                               String mode, String operator, boolean writeAuthorized) {
        if (hostIds == null || hostIds.isEmpty()) {
            throw new BizException(400, "请至少选择一台主机");
        }
        if (hostIds.size() > MAX_BATCH_HOSTS) {
            throw new BizException(400,
                "一次最多批量执行 " + MAX_BATCH_HOSTS + " 台主机，请缩小范围后重试");
        }
        if (hostIds.stream().anyMatch(java.util.Objects::isNull) || new java.util.HashSet<>(hostIds).size() != hostIds.size())
            throw new BizException(400, "主机列表包含空项或重复项");
        if (command == null || command.isBlank()) {
            throw new BizException(400, "命令为空");
        }

        GuardDecision d = guard.checkStrict(command);
        if (d.hardBlocked()) {
            throw new BizException(403, "命令被安全护栏拒绝：" + d.getReason());
        }
        if (d.getLevel() != GuardDecision.Level.READ_ONLY && !writeAuthorized) {
            throw new BizException(403,
                "这条命令会修改系统，批量下发需要先获得授权（人工审批，或全自动模式）");
        }

        BatchTask t = new BatchTask();
        t.setQuestion(question == null || question.isBlank() ? command : question);
        t.setCommand(command);
        t.setMode(mode);
        t.setHostCount(hostIds.size());
        t.setStatus(BatchTask.STATUS_RUNNING);
        t.setCreatedBy(operator);
        BatchTask saved = taskRepo.save(t);
        resultRepo.saveAll(hostIds.stream().map(id -> {
            BatchHostResult row = new BatchHostResult();
            row.setBatchId(saved.getId()); row.setHostId(id); row.setHostName("#" + id); row.setHostAddr("");
            row.setRunState("NOT_RUN");
            return row;
        }).toList());
        return saved;
    }

    public BatchTask run(Long batchId, List<Long> hostIds, boolean writeAuthorized) {
        if (!activeBatches.add(batchId)) throw new BizException(409, "此批次正在执行");
        try { return runClaimed(batchId, hostIds, writeAuthorized); }
        finally { activeBatches.remove(batchId); }
    }

    private BatchTask runClaimed(Long batchId, List<Long> hostIds, boolean writeAuthorized) {
        BatchTask task = taskRepo.findById(batchId).orElse(null);
        if (task == null) {
            throw new BizException(404, "批量任务不存在：" + batchId);
        }
        if (hostIds == null || hostIds.isEmpty() || hostIds.size() > MAX_BATCH_HOSTS) {
            throw new BizException(400, "批量主机数量必须在 1~" + MAX_BATCH_HOSTS + " 之间");
        }

        long start = System.currentTimeMillis();

        List<BatchHostResult> results = new ArrayList<>();
        AtomicInteger okCount = new AtomicInteger();
        Map<Long, BatchHostResult> targets = new java.util.HashMap<>();
        for (var row : resultRepo.findByBatchIdOrderByIdAsc(batchId)) targets.put(row.getHostId(), row);
        if (!BatchTask.STATUS_RUNNING.equals(task.getStatus()) || targets.size() != hostIds.size()
                || !targets.keySet().equals(new java.util.HashSet<>(hostIds))
                || targets.values().stream().anyMatch(r -> !"NOT_RUN".equals(r.getRunState())))
            throw new BizException(409, "本批次的目标或执行状态已改变");

        try {
            // 一次取回全部主机，避免「主机数 × 单条查询」的 N+1；再按请求顺序组装。
            Map<Long, Host> byId = new java.util.HashMap<>();
            for (Host h : hostService.listByIds(hostIds)) {
                byId.put(h.getId(), h);
            }
            List<Host> hosts = new ArrayList<>(hostIds.size());
            for (Long id : hostIds) {
                Host h = byId.get(id);
                if (h == null) {
                    throw new BizException(404, "主机不存在：" + id);
                }
                hosts.add(h);
            }
            Map<Long, String> passwords = new ConcurrentHashMap<>();
            for (Host h : hosts) {
                // decryptPassword 解不开时返回 null（不再抛异常）。
                // ConcurrentHashMap 不接受 null 值，所以这里必须显式跳过 ——
                // 直接 put(null) 会抛 NPE，把整个批次带崩。
                String pw = hostService.decryptPassword(h);
                if (pw == null) {
                    log.warn("主机 {} 凭据解密失败，本批次跳过这台主机", h.getId());
                    continue;
                }
                passwords.put(h.getId(), pw);
            }

            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (Host host : hosts) {
                try {
                    futures.add(CompletableFuture.runAsync(() -> {
                        BatchHostResult r = runOnHost(task, host, passwords.get(host.getId()), writeAuthorized, targets.get(host.getId()));
                        synchronized (results) {
                            results.add(r);
                        }
                        if (r.getOk() == 1) {
                            okCount.incrementAndGet();
                        }
                    }, hostExecutor));
                } catch (java.util.concurrent.RejectedExecutionException busy) {
                    var row = targets.get(host.getId());
                    row.setErrorMessage("执行队列已满，未下发命令");
                    resultRepo.save(row);
                }
            }

            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

            long totalMs = System.currentTimeMillis() - start;

            boolean unknown = results.stream().anyMatch(r -> "UNKNOWN".equals(r.getRunState()));
            task.setStatus(unknown ? BatchTask.STATUS_UNKNOWN : okCount.get() == hosts.size() ? BatchTask.STATUS_SUCCESS : BatchTask.STATUS_FAILED);
            task.setOkCount(okCount.get());
            task.setTotalMs((int) totalMs);
            task.setFinishedAt(Instant.now());
            taskRepo.save(task);
            log.info("批量任务 {} 完成：{} 台主机，成功 {} 台，耗时 {}ms",
                batchId, hostIds.size(), okCount.get(), totalMs);
            return task;
        } catch (RuntimeException e) {
            log.error("批量任务 {} 异常", batchId, e);
            resultRepo.interruptInFlight(batchId);
            var rows = resultRepo.findByBatchIdOrderByIdAsc(batchId);
            boolean unknown = rows.size() != task.getHostCount() || rows.stream().anyMatch(r -> "UNKNOWN".equals(r.getRunState()));
            task.setStatus(unknown ? BatchTask.STATUS_UNKNOWN : BatchTask.STATUS_FAILED);
            task.setOkCount((int) rows.stream().filter(r -> "SUCCESS".equals(r.getRunState())).count());
            task.setErrorMessage(truncate(e.getMessage(), 500));
            task.setTotalMs((int) (System.currentTimeMillis() - start));
            task.setFinishedAt(Instant.now());
            taskRepo.save(task);
            return task;
        }
    }

    private BatchHostResult runOnHost(BatchTask task, Host host, String password,
                                       boolean writeAuthorized, BatchHostResult r) {
        r.setHostName(host.getName());
        r.setHostAddr(hostAddr(host));

        if (password == null) {
            r.setOk(0);
            r.setErrorMessage("凭据解密失败，无法连接");
            r.setExecMs(0);
            resultRepo.save(r);
            return r;
        }

        GuardDecision d = guard.checkStrict(task.getCommand());
        if (!canManageHost(host, task.getCreatedBy())) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(task.getCommand(), d);
            if (takeover != null) {
                d = takeover;
            }
        }
        boolean isWrite = d.getLevel() != GuardDecision.Level.READ_ONLY;
        boolean willRun = !d.hardBlocked() && (!isWrite || writeAuthorized);

        audit.recordForHost(host, task.getCreatedBy(), task.getCommand(),
            auditSource(task), willRun,
            willRun ? (isWrite ? "批量写操作（已授权）" : d.getReason()) : d.getReason(),
            null, null, null, 0);

        if (!willRun) {
            r.setOk(0);
            r.setErrorMessage(d.hardBlocked()
                ? "护栏拒绝：" + d.getReason()
                : "写操作未获授权，未执行");
            r.setExecMs(0);
            resultRepo.save(r);
            return r;
        }

        long t0 = System.currentTimeMillis();
        if (resultRepo.beginDispatch(r.getId(), r.getHostName(), r.getHostAddr()) != 1)
            throw new BizException(409, "本主机已经受理过这次执行");
        r.setRunState("RUNNING");
        SshExecResult res;
        try { res = ssh.exec(host, password, task.getCommand()); }
        catch (RuntimeException uncertain) {
            r.setRunState("UNKNOWN");
            r.setErrorMessage("SSH 执行结果未知，请核对远端状态");
            resultRepo.save(r);
            return r;
        }
        long execMs = System.currentTimeMillis() - t0;

        boolean ok = res.errorMessage() == null && !res.isTimedOut()
            && res.exitCode() != null && res.exitCode() == 0;

        r.setOk(ok ? 1 : 0);
        r.setRunState(ok ? "SUCCESS" : res.isTimedOut() || res.exitCode() == null ? "UNKNOWN" : "FAILED");
        r.setExitCode(res.exitCode());
        // 存档前脱敏，与 command_audit 用同一套规则。批量只读命令能 cat/grep 任何
        // 可读文件，若这里存原文，这张 MEDIUMTEXT 表就成了明文凭据仓库 ——
        // 正是脱敏要避免的事。只脱敏不截行：结果本就按主机分段，截到 200 行
        // 会让模型看不到全貌（见 AuditQueryService.redactOnly）。
        r.setStdout(AuditQueryService.redactOnly(res.stdout()));
        r.setStderr(AuditQueryService.redactOnly(res.stderr()));
        r.setExecMs((int) execMs);
        r.setErrorMessage(AuditQueryService.redactOnly(res.errorMessage()));
        resultRepo.save(r);

        audit.recordForHost(host, task.getCreatedBy(), task.getCommand(),
            auditSource(task), true, null, res.exitCode(),
            res.stdout(), res.stderr(), execMs);
        return r;
    }

    /**
     * 审计来源：AI 发起的批量记 AGENT，运维工具里人工发的批量记 MANUAL。
     *
     * <p>两者必须分开，否则人工下发的命令在审计页会显示成 AI 触发，
     * 看板上「人工 / AI」的执行比例就失真了。
     */
    private static String auditSource(BatchTask task) {
        return BatchTask.MODE_AI.equals(task.getMode())
            ? CommandAudit.SOURCE_AGENT : CommandAudit.SOURCE_MANUAL;
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    private static String hostAddr(Host h) {
        return h.getHost() + ":" + h.getPort();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
