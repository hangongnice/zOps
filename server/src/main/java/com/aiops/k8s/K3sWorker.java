package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories.UserRepo;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static com.aiops.k8s.K3sInstallation.*;

@Service
class K3sWorker {
    private static final Logger log = LoggerFactory.getLogger(K3sWorker.class);
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING", "VERIFYING");
    private final K3sJobRepo jobs;
    private final K3sNodeRepo nodes;
    private final UserRepo users;
    private final SystemConfigService config;
    private final K3sRemote remote;
    private final TransactionTemplate tx;
    private final DistributedLeaseService leases;
    private final ExecutorService pool = Executors.newFixedThreadPool(2, Thread.ofVirtual().name("k3s-install-", 0).factory());
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private record Step(K3sJob job, K3sNode node, K3sNode server, boolean dispatch) {}

    K3sWorker(K3sJobRepo jobs, K3sNodeRepo nodes, UserRepo users, SystemConfigService config, K3sRemote remote,
              TransactionTemplate tx, ObjectProvider<DistributedLeaseService> leases) {
        this.jobs = jobs;
        this.nodes = nodes;
        this.users = users;
        this.config = config;
        this.remote = remote;
        this.tx = tx;
        this.leases = leases.getIfAvailable();
    }
    @PreDestroy void stop() { pool.shutdownNow(); }

    @Scheduled(fixedDelay = 5000, initialDelay = 12000)
    void poll() {
        for (String id : nodes.activeJobs(PageRequest.of(0, 12))) {
            if (running.size() >= 2) break;
            if (!running.add(id)) continue;
            pool.execute(() -> {
                try {
                    if (leases == null) advance(id, null);
                    else leases.reserveWork("k3s:" + id).ifPresent(lease -> {
                        try { leases.runWhileOwned(lease, () -> { advance(id, lease); return null; }); }
                        finally { leases.releaseWork(lease); }
                    });
                } catch (RuntimeException e) {
                    log.warn("K3s 任务步骤未提交 job={} error={}", id, e.getClass().getSimpleName());
                } finally { running.remove(id); }
            });
        }
    }

    private <T> T commit(LeaseHandle lease, Supplier<T> changes) {
        return lease == null ? tx.execute(status -> changes.get()) : leases.commitWhileOwned(lease, changes);
    }

    private Step next(String id) {
        var j = jobs.lock(id).orElse(null);
        if (j == null) return null;
        List<K3sNode> all = nodes.findByJobIdOrderById(id);
        var server = server(j, all);
        if (!server.state.equals("READY") && !ACTIVE.contains(server.state)) {
            for (var n : all) if (n.state.equals("QUEUED")) {
                mark(n, "BLOCKED", "请先恢复控制节点，再重试此节点");
                nodes.save(n);
            }
            return null;
        }
        var n = !server.state.equals("READY") ? server
            : all.stream().filter(v -> ACTIVE.contains(v.state)).findFirst().orElse(null);
        if (n == null) return null;
        boolean dispatch = n.state.equals("QUEUED");
        if (dispatch) {
            if (j.cancelled) return null;
            n.attempts++;
            mark(n, "RUNNING", "正在核对主机并安装节点");
            nodes.save(n);
        }
        return new Step(j, n, server, dispatch);
    }

    private static final String AUDIT_WARNING = "【审计未确认】";

    void advance(String id, LeaseHandle lease) {
        ScopedValue.where(ManagedExecutor.AUDIT_FAILED, new java.util.concurrent.atomic.AtomicBoolean())
            .run(() -> advanceStep(id, lease));
    }

    private void advanceStep(String id, LeaseHandle lease) {
        var s = commit(lease, () -> next(id));
        if (s == null) return;
        String nextState;
        String detail;
        try {
            var user = users.findById(s.job.ownerId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .orElseThrow(() -> new BizException(403, "任务账号已停用"));
            if (!s.job.edition.equals(config.deploymentMode())) throw new BizException(409, "平台版别发生变化，请核对主机范围");
            String name = user.getUsername();
            for (var n : List.of(s.node, s.server)) {
                var h = remote.authorized(n.hostId, name);
                if (!Objects.equals(s.job.teamId, h.getTeamId()) || !Objects.equals(n.fingerprint, h.getHostKeyFp()))
                    throw new BizException(409, "主机归属或指纹已变化，请核对主机身份");
            }
            String actual = remote.observe(s.job, s.node, name);
            if (!Set.of("ACTIVE","PENDING","FAILED","UNOWNED").contains(actual))
                throw new BizException(502, "无法确认远端服务状态，请先核实主机");
            if (actual.equals("ACTIVE") && remote.ready(s.job, s.server, s.node, name)) {
                nextState = "READY"; detail = "节点身份、地址和 Ready 状态已核对";
            } else if (s.dispatch && !actual.equals("ACTIVE")) {
                if (s.job.networkVersion != null) {
                    var peers = nodes.findByJobIdOrderById(id);
                    remote.verifyNetwork(s.job,s.node,peers,name);
                    if (!s.node.hostId.equals(s.server.hostId)) remote.verifyNetwork(s.job,s.server,peers,name);
                }
                if (lease != null) leases.requireWorkLease(lease);
                remote.install(s.job, s.node, s.server, name);
                nextState = "VERIFYING"; detail = "服务已启动，正在等待集群确认节点就绪";
            } else if (actual.equals("FAILED")) {
                nextState = "FAILED"; detail = "节点服务启动失败，请检查系统服务后重试";
            } else if (actual.equals("UNOWNED") || s.node.changedAt.plus(Duration.ofMinutes(6)).isBefore(Instant.now())) {
                nextState = "UNKNOWN"; detail = "尚未确认节点就绪。核实主机后可重试此节点";
            } else if (s.node.state.equals("VERIFYING")) {
                return; // 保留首次等待时间，超过期限后进入待核实状态。
            } else {
                nextState = "VERIFYING"; detail = "正在核对已有服务和集群节点身份";
            }
        } catch (RuntimeException e) {
            if (Thread.currentThread().isInterrupted() || e instanceof DistributedLeaseService.LeaseLostException) return;
            nextState = e instanceof K3sRemote.StepRejected ? "FAILED" : "UNKNOWN";
            detail = e instanceof BizException ? e.getMessage() : "未取得完整执行结果，请核查主机后重试";
        }
        String state = nextState, message = detail;
        commit(lease, () -> {
            jobs.lock(id).orElseThrow();
            var n = nodes.findById(s.node.id).orElseThrow();
            if (n.attempts == s.node.attempts && ACTIVE.contains(n.state)) {
                boolean warn = ManagedExecutor.AUDIT_FAILED.get().get()
                    || (n.message != null && n.message.startsWith(AUDIT_WARNING));
                mark(n, state, warn ? AUDIT_WARNING + message : message);
                if (s.job.networkVersion != null) {
                    n.networkState = switch (state) {
                        case "READY" -> "NODE_READY";
                        case "VERIFYING" -> n.hostId.equals(s.job.controllerId) ? "STARTING" : "ENTRY_VERIFIED";
                        default -> "PENDING";
                    };
                }
                nodes.save(n);
            }
            return null;
        });
    }
}
