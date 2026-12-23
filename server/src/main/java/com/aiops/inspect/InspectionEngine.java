package com.aiops.inspect;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.host.HostService;
import com.aiops.mail.MailService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.UserRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/** 执行巡检：逐台主机跑只读诊断，判定异常并通知。 */
@Service
public class InspectionEngine {

    private static final Logger log = LoggerFactory.getLogger(InspectionEngine.class);
    private final InspectRepositories.InspectionRunRepo runRepo;
    private final DutyDiagnosisService duty;
    private final NoticeService notice;
    private HostService hostService;
    private UserRepositories.UserRepo userRepo;
    private MailService mailService;
    private org.springframework.beans.factory.ObjectProvider<com.aiops.gateway.GatewayHomePush> homePush;
    private org.springframework.transaction.support.TransactionTemplate notificationTransaction;

    @Autowired
    public void setTransactionManager(org.springframework.transaction.PlatformTransactionManager manager) {
        notificationTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
    }


    public InspectionEngine(InspectRepositories.InspectionRunRepo runRepo,
                            DutyDiagnosisService duty,
                            NoticeService notice) {
        this.runRepo = runRepo;
        this.duty = duty;
        this.notice = notice;
    }

    @Autowired(required = false)
    public void setHostService(HostService hostService) {
        this.hostService = hostService;
    }

    @Autowired(required = false)
    public void setUserRepo(UserRepositories.UserRepo userRepo) {
        this.userRepo = userRepo;
    }

    @Autowired(required = false)
    public void setMailService(MailService mailService) {
        this.mailService = mailService;
    }

    @Autowired(required = false)
    public void setHomePush(org.springframework.beans.factory.ObjectProvider<com.aiops.gateway.GatewayHomePush> homePush) {
        this.homePush = homePush;
    }

    private final java.util.Set<Long> activePolicies = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Map<Long, LeaseHandle> policyLeases = new java.util.concurrent.ConcurrentHashMap<>();
    private DistributedLeaseService leases;

    @Autowired(required = false)
    public void setDistributedLeases(DistributedLeaseService leases) {
        this.leases = leases;
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void recoverInterruptedRuns() {
        if (leases == null) runRepo.failInterruptedRuns(Instant.now());
        else recoverClusterRuns();
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void recoverClusterRuns() {
        if (leases == null) return;
        for (Long policyId : runRepo.findRunningPolicyIds()) {
            if (!reserve(policyId)) continue;
            try {
                writeRun(policyLeases.get(policyId), () -> runRepo.failInterruptedRunsForPolicy(policyId, Instant.now()));
            }
            finally { release(policyId); }
        }
    }

    public boolean reserve(Long policyId) {
        if (!activePolicies.add(policyId)) return false;
        if (leases == null) return true;
        try {
            var lease = leases.reserveWork("inspect:policy:" + policyId);
            lease.ifPresent(handle -> policyLeases.put(policyId, handle));
            return lease.isPresent();
        } finally {
            if (!policyLeases.containsKey(policyId)) activePolicies.remove(policyId);
        }
    }

    public void release(Long policyId) {
        LeaseHandle lease = policyLeases.remove(policyId);
        try {
            if (lease != null) leases.releaseWork(lease);
        } finally {
            activePolicies.remove(policyId);
        }
    }

    void checkLease(Long policyId) {
        if (leases == null) return;
        LeaseHandle lease = policyLeases.get(policyId);
        if (lease == null) throw new IllegalStateException("巡检没有有效任务租约");
        leases.requireWorkLease(lease);
    }

    public void runPolicy(InspectionPolicy policy) {
        if (!reserve(policy.getId())) throw new com.aiops.common.BizException(409, "该策略已经在执行，请等待完成");
        runReservedPolicy(policy);
    }

    public void runReservedPolicy(InspectionPolicy policy) {
        try { executePolicy(policy); }
        finally { release(policy.getId()); }
    }

    /** 调度器需要在结果写入完成后才释放占位。 */
    public void runWhileReserved(InspectionPolicy policy) { executePolicy(policy); }

    private void executePolicy(InspectionPolicy policy) {
        LeaseHandle lease = leases == null ? null : policyLeases.get(policy.getId());
        if (leases != null && lease == null) throw new IllegalStateException("巡检没有有效任务租约");
        String operator = policy.getCreatedBy();
        for (Long hostId : InspectionService.parseHostIds(policy.getHostIds())) {
            if (lease != null) leases.requireWorkLease(lease);
            if (userRepo == null) throw new IllegalStateException("巡检账号权限服务不可用");
            if (userRepo.findByUsername(operator)
                .filter(u -> Integer.valueOf(1).equals(u.getStatus())).isEmpty()) {
                throw new com.aiops.common.BizException(403, "巡检策略所属账号不可用，已停止执行");
            }
            if (hostService == null) throw new IllegalStateException("巡检主机权限服务不可用");
            try {
                var host = hostService.find(hostId).orElse(null);
                if (host == null) throw new com.aiops.common.BizException(404, "主机不存在");
                hostService.assertCanUse(host, operator);
                host.requireFingerprint();
            } catch (com.aiops.common.BizException e) {
                if (e.getCode() != 403 && e.getCode() != 404 && e.getCode() != 409) throw e;
                InspectionRun skipped = new InspectionRun();
                skipped.setPolicyId(policy.getId());
                skipped.setHostId(hostId);
                skipped.setStartedAt(Instant.now());
                skipped.setFinishedAt(Instant.now());
                skipped.setStatus(InspectionRun.STATUS_FAILED);
                skipped.setSummary(e.getCode() == 409 ? "已跳过：主机指纹未确认" : "已跳过：主机不存在或账号无权使用");
                writeRun(lease, () -> runRepo.save(skipped));
                continue;
            }
            runOne(policy, hostId, operator, lease);
        }
    }

    private void writeRun(LeaseHandle lease, Runnable write) {
        if (lease == null) write.run();
        else leases.writeWhileOwned(lease, write);
    }

    private void runOne(InspectionPolicy policy, Long hostId, String operator, LeaseHandle lease) {
        InspectionRun previous = runRepo.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(
            policy.getId(), hostId, InspectionRun.STATUS_RUNNING).orElse(null);
        InspectionRun run = new InspectionRun();
        run.setPolicyId(policy.getId());
        run.setHostId(hostId);
        run.setStartedAt(Instant.now());
        run.setStatus(InspectionRun.STATUS_RUNNING);
        // 先落库：一轮巡检要跑约半分钟，提前写一条「执行中」，看板不用干等
        writeRun(lease, () -> runRepo.save(run));

        try {
            java.util.function.Supplier<DutyDiagnosisService.Outcome> diagnose = () -> duty.run(
                operator, hostId, DutyDiagnosisService.buildPrompt(policy.getFocus()),
                "巡检·" + policy.getName());
            DutyDiagnosisService.Outcome out = lease == null ? diagnose.get() : leases.runWhileOwned(lease, diagnose);
            run.setProblemKey(problemKey(out.rootCause(), out.summary()));
            run.setSessionId(out.sessionId());
            run.setSeverity(out.severity());
            run.setSummary(DutyDiagnosisService.summarize(out.summary()));

            if (!out.finished()) {
                // 模型没给出结论块（反复反问、被截断等）：不能当成「正常」，否则真的异常就漏报了
                run.setStatus(InspectionRun.STATUS_FAILED);
                run.setSummary("巡检未产出结论：" + DutyDiagnosisService.summarize(out.summary()));
            } else if (DutyDiagnosisService.isAbnormal(out.severity())) {
                run.setStatus(InspectionRun.STATUS_ABNORMAL);
            } else if (DutyDiagnosisService.isUnknown(out.severity())) {
                // 证据不足：既不能报异常（会误报），也不能报正常（会漏报）
                run.setStatus(InspectionRun.STATUS_UNKNOWN);
                run.setSummary("证据不足，未能判定：" + DutyDiagnosisService.summarize(out.summary()));
            } else {
                run.setStatus(InspectionRun.STATUS_NORMAL);
            }
        } catch (DistributedLeaseService.LeaseLostException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("巡检失败 policy={} host={}：{}", policy.getId(), hostId, e.getMessage());
            run.setStatus(InspectionRun.STATUS_FAILED);
            run.setProblemKey(problemKey(e.getClass().getSimpleName() + ":" + e.getMessage(), ""));
            run.setSummary("执行失败：" + e.getMessage());
        } finally {
            run.setFinishedAt(Instant.now());
        }
        run.setSummary(DutyDiagnosisService.summarize(run.getSummary()));
        boolean problem = !InspectionRun.STATUS_NORMAL.equals(run.getStatus());
        boolean changed = previous == null || !java.util.Objects.equals(previous.getStatus(), run.getStatus())
            || !java.util.Objects.equals(previous.getSeverity(), run.getSeverity())
            || (problem && !java.util.Objects.equals(previous.getProblemKey(), run.getProblemKey()));
        boolean recovered = !problem && previous != null
            && !InspectionRun.STATUS_NORMAL.equals(previous.getStatus());
        run.setRecoveryPending(recovered || (!problem && previous != null && previous.isRecoveryPending()));
        if (!changed && previous != null) run.setNotifiedAt(previous.getNotifiedAt());
        writeRun(lease, () -> runRepo.save(run));
        if (((changed || (previous != null && previous.getNotifiedAt() == null)) && problem)
                || run.isRecoveryPending()) {
            Instant priorNotification = run.getNotifiedAt();
            boolean pendingRecovery = run.isRecoveryPending();
            try {
                if (lease != null) writeRun(lease, () -> deliverNotification(policy, hostId, run));
                else if (notificationTransaction == null) deliverNotification(policy, hostId, run);
                else notificationTransaction.executeWithoutResult(tx -> deliverNotification(policy, hostId, run));
            } catch (DistributedLeaseService.LeaseLostException e) {
                throw e;
            } catch (RuntimeException e) {
                // 事务回滚不会回滚 Java 对象，必须还原后再保存失败状态。
                run.setNotifiedAt(priorNotification);
                run.setRecoveryPending(pendingRecovery);
                log.warn("巡检通知发送失败 policy={} host={}：{}", policy.getId(), hostId, e.getMessage());
                run.setSummary(DutyDiagnosisService.summarize(run.getSummary() + "（通知发送失败）"));
                writeRun(lease, () -> runRepo.save(run));
            }
        }
    }

    void deliverNotification(InspectionPolicy policy, Long hostId, InspectionRun run) {
        if (notificationTransaction != null) {
            InspectionRun stored = runRepo.lockForNotification(run.getId()).orElseThrow();
            if (stored.getNotifiedAt() != null && !stored.isRecoveryPending()) {
                run.setNotifiedAt(stored.getNotifiedAt());
                run.setRecoveryPending(false);
                return;
            }
        }
        if (notifyOwner(policy, hostId, run, run.isRecoveryPending())) {
            run.setNotifiedAt(Instant.now());
            run.setRecoveryPending(false);
        }
        // 站内通知、邮件入队及完成标记同一事务提交；行锁确保同一运行不会重复通知。
        runRepo.save(run);
    }

    private boolean notifyOwner(InspectionPolicy policy, Long hostId,
                             InspectionRun run, boolean recovered) {
        if (userRepo == null || notice == null) {
            return false;
        }
        var user = userRepo.findByUsername(policy.getCreatedBy()).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return false;
        }
        // 诊断期间可能撤权或删除主机，通知不得暴露已失权的结果。
        if (hostService == null) throw new IllegalStateException("巡检主机权限服务不可用");
        var host = hostService.find(hostId).orElse(null);
        if (host == null) return false;
        try { hostService.assertCanView(host, user.getUsername()); }
        catch (com.aiops.common.BizException e) {
            if (e.getCode() == 403 || e.getCode() == 404) return false;
            throw e;
        }
        String hostName = host.getName();
        String state = recovered ? "巡检恢复正常" : InspectionRun.STATUS_ABNORMAL.equals(run.getStatus())
            ? "巡检发现异常" : InspectionRun.STATUS_UNKNOWN.equals(run.getStatus()) ? "巡检无法判定" : "巡检执行失败";
        String title = state + "：" + hostName;
        String content = "策略「" + policy.getName() + "」\n"
            + "结论：" + (run.getSummary() == null ? "" : run.getSummary());
        notice.pushText(user.getId(), title, content, "inspection");
        // 邮件按策略开关：站内通知始终发，邮件可以被单条策略关掉
        boolean mailNotify = policy.getMailNotify() == null || policy.getMailNotify() != 0;
        if (mailService != null && mailNotify) {
            mailService.sendToUserForHost(user.getId(), "inspection", title, content, "INSPECTION", run.getId(), host);
        }
        if (homePush != null) {
            homePush.ifAvailable(p -> p.pushEvent(user.getId(), "inspection", "run-" + run.getId(), hostId, title, content));
        }
        return true;
    }

    /** 只消除排版差异；保留路径、数字和对象名，避免合并不同故障。 */
    static String problemKey(String rootCause, String summary) {
        String value = rootCause == null || rootCause.isBlank() ? summary : rootCause;
        if (value == null) return "";
        value = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC)
            .strip().replaceAll("(?U)\\s+", " ").replaceAll("[。！!？?]+$", "").strip();
        return DutyDiagnosisService.summarize(value);
    }

    long lastRunId(Long policyId) {
        return runRepo.lastRunId(policyId);
    }

    public List<InspectionRun> latestRuns(String username, boolean admin) {
        return runRepo.latestByPolicyAndHost(username, admin);
    }

    public List<InspectionRun> recentRuns(Long hostId, Long policyId,
                                          String username, boolean admin) {
        if (!admin) {
            int size = hostId != null || policyId != null ? 30 : 100;
            return runRepo.findVisibleRuns(username, hostId, policyId,
                org.springframework.data.domain.PageRequest.of(0, size));
        }
        if (hostId != null && policyId != null) {
            return runRepo.findTop30ByHostIdAndPolicyIdOrderByStartedAtDescIdDesc(hostId, policyId);
        }
        if (hostId != null) {
            return runRepo.findTop30ByHostIdOrderByStartedAtDesc(hostId);
        }
        if (policyId != null) {
            return runRepo.findTop30ByPolicyIdOrderByStartedAtDesc(policyId);
        }
        return runRepo.findTop100ByOrderByStartedAtDesc();
    }
}
