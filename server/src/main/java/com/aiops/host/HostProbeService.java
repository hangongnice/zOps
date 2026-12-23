package com.aiops.host;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.config.SystemConfigService;
import com.aiops.metric.HostPollScheduler;
import com.aiops.metric.HostPollScheduler.Outcome;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主机可达性探测。
 *
 * <p>为什么不是「让巡检代劳」：巡检是让模型自己挑命令做诊断，成本高、结论不确定，
 * 而「这台机器现在活没活着」是一句话就能回答的状态，应该由平台按固定节奏自己测，
 * 巡检与诊断才有稳定的输入（离线机器不必再浪费一次模型回合）。
 *
 * <p>探测走的是与手动操作完全相同的一条链路：解密凭据 → SSH 建连 → 回写状态。
 * 不新增连接方式，凭据异常、指纹不匹配、网络不通都会落到同一套错误文案上。
 */
@Service
public class HostProbeService {
    /** 探测总开关（系统设置里可关，关掉后定时任务直接跳过）。 */
    public static final String KEY_PROBE_ENABLED = "ops.probe_enabled";
    /** 手动探测写审计时的固定类别；具体错误留在主机状态里，审计不记输出。 */
    private static final String AUDIT_KIND_PROBE = "主机可达性探测";
    @Value("${aiops.probe.interval-ms:120000}")
    private long intervalMs = 120_000;
    @Value("${aiops.probe.startup-spread-ms:30000}")
    private long startupSpreadMs = 30_000;
    @Autowired(required = false)
    private DistributedLeaseService leases;

    private final com.aiops.repo.HostRepositories.HostRepo repo;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final SystemConfigService config;
    private final AuditQueryService audit;
    private final Map<Long, Instant> lastAttempt = new ConcurrentHashMap<>();
    private final HostPollScheduler scheduler;

    public HostProbeService(com.aiops.repo.HostRepositories.HostRepo repo, HostService hostService,
                            SshExecutor ssh, SshReadGate gate, SystemConfigService config,
                            AuditQueryService audit) {
        this.repo = repo;
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.config = config;
        this.audit = audit;
        this.scheduler = new HostPollScheduler("host-probe",
            HostPollScheduler.workers("host-probe", gate.probeParallelism()), lastAttempt,
            (id, interval) -> probe(id, interval, null));
    }

    @PreDestroy
    void shutdown() {
        scheduler.close();
    }

    /** 只刷新调度清单。实际探测按每台主机各自的到期时间推进。 */
    @Scheduled(fixedDelay = 10_000, initialDelay = 45_000)
    public void refreshSchedule() {
        try {
            Map<Long, Long> periods = new LinkedHashMap<>();
            if (enabled()) {
                for (Long id : repo.pollableHostIds()) {
                    periods.put(id, Math.max(1_000L, intervalMs));
                }
                lastAttempt.keySet().retainAll(periods.keySet());
            }
            scheduler.refresh(periods, startupSpreadMs);
        } catch (RuntimeException failure) {
            scheduler.refresh(Map.of(), 0);
            throw failure;
        }
    }

    public void tick() {
        if (enabled()) probeAll();
    }

    public boolean enabled() {
        String v = config.get(KEY_PROBE_ENABLED);
        return v == null || v.isBlank() || "true".equalsIgnoreCase(v.trim());
    }

    /** 显式触发的同步单轮仍有 60 秒总时限。 */
    public int probeAll() {
        return scheduler.runOnce(repo.findAll(), Duration.ofSeconds(60),
            h -> probe(h.getId(), intervalMs, h) == Outcome.SUCCESS);
    }

    /** 探测一台并回写；返回是否在线。给手动「测试」按钮之外的资产详情页用。 */
    public Map<String, Object> probeOne(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        h.requireFingerprint();
        /*
         * 许可在 try 之外获取：拿不到时直接抛 429，不能被下面的 finally
         * 当成一次失败的探测写进审计。拿到许可后才开始计时。
         */
        SshReadGate.Permit permit = gate.acquire(hostId);
        long started = System.nanoTime();
        boolean online = false;
        try {
            /*
             * 这里已经持有该主机的读取许可，必须直接探测。
             * 若再走后台用的 probe(h)，它内部的 tryAcquire 会因为同一主机的
             * single-flight 返回 null，手动入口就会把自己闸门拦下的情况
             * 误报成「主机离线」。
             */
            online = probeUnlocked(h, null);
        } finally {
            permit.close();
            auditManualProbe(h, operator, online, elapsedMs(started));
        }
        /*
         * recordProbe 在自己的事务里按 id 重新加载并保存实体，传入的 h 不会随之更新。
         * 返回前回读一次，拿到本次真正落库的错误与时间，避免把旧值（或字面量 "null"）
         * 当成这次探测的结果。
         */
        Host updated = hostService.require(hostId);
        String error = "";
        if (!online) {
            String persisted = updated.getLastCheckError();
            error = persisted == null || persisted.isBlank() ? "连接失败" : persisted;
        }
        String checkedAt = updated.getLastCheckAt() == null
            ? java.time.Instant.now().toString()
            : updated.getLastCheckAt().toString();
        return Map.of("online", online, "error", error, "checkedAt", checkedAt);
    }

    /**
     * 手动探测的最小元数据审计：操作者/主机/固定类别/结果/耗时。
     *
     * 不写任何 SSH 输出、口令或错误正文。后台 probeAll 不逐条写审计。
     */
    private void auditManualProbe(Host h, String operator, boolean ok, long durationMs) {
        try {
            audit.recordForHost(h, operator, AUDIT_KIND_PROBE, CommandAudit.SOURCE_HOSTINFO,
                ok, ok ? null : "探测未通过", null, null, null, durationMs);
        } catch (RuntimeException ignored) {
            // 审计失败不能把一次探测结果变成 500。
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private Outcome probe(Long id, long periodMs, Host snapshot) {
        try (var permit = snapshot == null ? gate.acquireBackground(id) : gate.tryAcquire(id)) {
            if (permit == null) return Outcome.BUSY;
            Instant last = lastAttempt.get(id);
            if (snapshot == null && last != null && last.plusMillis(periodMs).isAfter(Instant.now())) {
                return Outcome.DEFERRED;
            }
            LeaseHandle lease = leases == null ? null : leases.reserveWork("host:probe:" + id).orElse(null);
            if (leases != null && lease == null) return Outcome.DEFERRED;
            try {
                Host h = snapshot == null ? repo.findById(id).orElse(null) : snapshot;
                if (h == null || !h.hasFingerprint() || Thread.currentThread().isInterrupted()) return Outcome.DEFERRED;
                // 集群其他节点可能已经完成探测，取得租约后再读最近一次实际结果。
                if (snapshot == null && lease != null && h.getLastCheckAt() != null
                        && h.getLastCheckAt().plusMillis(periodMs).isAfter(Instant.now())) {
                    lastAttempt.put(id, h.getLastCheckAt());
                    return Outcome.DEFERRED;
                }
                boolean online = lease == null ? probeUnlocked(h, null)
                    : leases.runWhileOwned(lease, () -> probeUnlocked(h, lease));
                return online ? Outcome.SUCCESS : Outcome.FAILED;
            } finally {
                if (lease != null) leases.releaseWork(lease);
            }
        }
    }

    private boolean probeUnlocked(Host h, LeaseHandle lease) {
        lastAttempt.put(h.getId(), Instant.now());
        String password = hostService.decryptPassword(h);
        if (password == null) {
            return persistProbe(h, lease, null, HostService.CREDENTIAL_BROKEN_HINT);
        }
        SshExecutor.SshConnectResult r;
        try {
            r = ssh.testConnect(h, password);
        } catch (RuntimeException e) {
            return persistProbe(h, lease, null, e.getMessage());
        }
        return persistProbe(h, lease, r, r == null ? "连接失败" : r.errorMessage());
    }

    private boolean persistProbe(Host h, LeaseHandle lease, SshExecutor.SshConnectResult result, String error) {
        boolean online = result != null && result.isConnected();
        Runnable write = () -> {
            hostService.recordSshVerification(h, online);
            if (online && result.osDesc() != null && (h.getOsDesc() == null || h.getOsDesc().isBlank())) {
                hostService.recordConnectInfo(h.getId(), null, null, result.osDesc());
            }
            hostService.recordProbe(h.getId(), online, online ? null : error);
        };
        if (lease == null) write.run();
        else leases.writeWhileOwned(lease, write);
        return online;
    }
}
