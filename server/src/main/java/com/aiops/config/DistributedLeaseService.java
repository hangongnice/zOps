package com.aiops.config;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class DistributedLeaseService {
    private static final Logger log = LoggerFactory.getLogger(DistributedLeaseService.class);
    private static final Duration WORK_TTL = Duration.ofMinutes(2);
    private static final String DEADLINE = "TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(3))";

    public record LeaseHandle(String leaseKey, String ownerId, long fencingToken) { }
    public static final class LeaseLostException extends IllegalStateException {
        LeaseLostException(LeaseHandle lease) { super("任务租约已丢失：" + lease.leaseKey()); }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String nodeId;
    private final Set<LeaseHandle> held = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<LeaseHandle, Thread> workers = new ConcurrentHashMap<>();

    public DistributedLeaseService(JdbcTemplate jdbc, PlatformTransactionManager manager, String nodeId) {
        this.jdbc = jdbc;
        this.nodeId = nodeId.isBlank() ? UUID.randomUUID().toString() : validateKey(nodeId);
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // A failed lookup for a new key must not hold a MySQL gap lock on insert.
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Optional<LeaseHandle> tryAcquire(String leaseKey, String ownerId, Duration ttl) {
        validateKey(leaseKey);
        validateKey(ownerId);
        long micros = ttlMicros(ttl);
        return transaction.execute(status -> {
            int taken = jdbc.update("UPDATE distributed_task_lease SET owner_id = ?, lease_until = " + DEADLINE
                    + ", fencing_token = fencing_token + 1, updated_at = CURRENT_TIMESTAMP(3)"
                    + " WHERE lease_key = ? AND lease_until <= CURRENT_TIMESTAMP(3)",
                ownerId, micros, leaseKey);
            if (taken == 1) {
                long token = jdbc.queryForObject("SELECT fencing_token FROM distributed_task_lease WHERE lease_key = ?",
                    Long.class, leaseKey);
                return Optional.of(new LeaseHandle(leaseKey, ownerId, token));
            }
            try {
                jdbc.update("INSERT INTO distributed_task_lease (lease_key, owner_id, lease_until, updated_at) VALUES (?, ?, "
                    + DEADLINE + ", CURRENT_TIMESTAMP(3))", leaseKey, ownerId, micros);
                return Optional.of(new LeaseHandle(leaseKey, ownerId, 1));
            } catch (DuplicateKeyException busy) {
                return Optional.empty();
            }
        });
    }

    public boolean renew(LeaseHandle lease, Duration ttl) {
        return jdbc.update("UPDATE distributed_task_lease SET lease_until = " + DEADLINE
                + ", updated_at = CURRENT_TIMESTAMP(3) WHERE lease_key = ? AND owner_id = ? AND fencing_token = ?"
                + " AND lease_until > CURRENT_TIMESTAMP(3)",
            ttlMicros(ttl), lease.leaseKey(), lease.ownerId(), lease.fencingToken()) == 1;
    }

    public void release(LeaseHandle lease) {
        held.remove(lease);
        // Keep the row so even release followed by reacquisition advances the fencing token.
        jdbc.update("UPDATE distributed_task_lease SET lease_until = CURRENT_TIMESTAMP(3), updated_at = CURRENT_TIMESTAMP(3)"
                + " WHERE lease_key = ? AND owner_id = ? AND fencing_token = ? AND lease_until > CURRENT_TIMESTAMP(3)",
            lease.leaseKey(), lease.ownerId(), lease.fencingToken());
    }

    public Optional<LeaseHandle> reserveWork(String leaseKey) {
        var lease = tryAcquire(leaseKey, nodeId, WORK_TTL);
        lease.ifPresent(held::add);
        return lease;
    }

    public void requireWorkLease(LeaseHandle lease) {
        if (!held.contains(lease) || !renew(lease, WORK_TTL)) {
            throw new LeaseLostException(lease);
        }
    }

    public <T> T runWhileOwned(LeaseHandle lease, Supplier<T> work) {
        Thread worker = Thread.currentThread();
        workers.put(lease, worker);
        try {
            requireWorkLease(lease);
            return work.get();
        } finally {
            workers.remove(lease, worker);
            if (!held.contains(lease)) Thread.interrupted();
        }
    }

    /** Keep the fenced row locked until the business write commits. */
    public void writeWhileOwned(LeaseHandle lease, Runnable write) {
        commitWhileOwned(lease, () -> { write.run(); return null; });
    }

    public <T> T commitWhileOwned(LeaseHandle lease, Supplier<T> write) {
        return transaction.execute(status -> {
            requireWorkLease(lease);
            return write.get();
        });
    }

    public void recoverIfAbandoned(String key, Runnable recover) {
        reserveWork(key).ifPresent(lease -> {
            try { writeWhileOwned(lease, recover); }
            finally { releaseWork(lease); }
        });
    }

    /** Caller owns the per-host work lease. This separate timestamp survives release and process restart. */
    public boolean recordMetricAttempt(LeaseHandle lease, long hostId, Duration interval, boolean manual) {
        String key = "metric:attempt:" + hostId;
        return commitWhileOwned(lease, () -> {
            // The work lease serializes attempts, including the first insertion.
            var elapsed = jdbc.queryForList("SELECT TIMESTAMPDIFF(MICROSECOND, updated_at, CURRENT_TIMESTAMP(3))"
                + " FROM distributed_task_lease WHERE lease_key = ?", Long.class, key);
            if (elapsed.isEmpty()) {
                jdbc.update("INSERT INTO distributed_task_lease (lease_key, owner_id, lease_until, updated_at)"
                    + " VALUES (?, ?, CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))", key, nodeId);
            } else {
                if (!manual && elapsed.getFirst() < ttlMicros(interval)) return false;
                jdbc.update("UPDATE distributed_task_lease SET owner_id = ?, updated_at = CURRENT_TIMESTAMP(3) WHERE lease_key = ?",
                    nodeId, key);
            }
            return true;
        });
    }

    LeaseHandle registerClusterNode() {
        String key = "cluster-node:" + UUID.nameUUIDFromBytes(nodeId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        LeaseHandle lease = reserveWork(key)
            .orElseThrow(() -> new IllegalStateException("集群节点 ID 已在使用：" + nodeId));
        try {
            // Publish the heartbeat before checking the lock. The single-instance path does
            // the opposite: acquire the lock, then check for committed heartbeats.
            Boolean single = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
                if (!"MySQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) return false;
                try (var query = connection.prepareStatement("SELECT IS_USED_LOCK(?) IS NOT NULL")) {
                    query.setQueryTimeout(3);
                    query.setString(1, SingleInstanceGuard.lockName(connection.getCatalog()));
                    try (var result = query.executeQuery()) {
                        return result.next() && result.getBoolean(1);
                    }
                }
            });
            if (Boolean.TRUE.equals(single)) throw new IllegalStateException("同一数据库已有单实例节点，拒绝启动集群节点");
            return lease;
        } catch (RuntimeException e) {
            releaseWork(lease);
            throw e;
        }
    }

    public boolean isActive(LeaseHandle lease) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM distributed_task_lease
                WHERE lease_key = ? AND owner_id = ? AND fencing_token = ? AND lease_until > CURRENT_TIMESTAMP(3))
            """, Boolean.class, lease.leaseKey(), lease.ownerId(), lease.fencingToken()));
    }

    /** A pre-upgrade row without an owner is not proof of a crashed worker. */
    public void recoverKnownExpired(String key, Runnable recovery) {
        boolean expired = Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM distributed_task_lease WHERE lease_key=? AND lease_until<=CURRENT_TIMESTAMP(3))",
            Boolean.class, validateKey(key)));
        if (expired) recoverIfAbandoned(key,recovery);
    }

    public boolean hasActiveWork(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM distributed_task_lease
                WHERE lease_key = ? AND lease_until > CURRENT_TIMESTAMP(3))
            """, Boolean.class, key));
    }

    public boolean requestCancellation(String workKey) {
        String key = validateKey("cancel:" + workKey);
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var active = jdbc.queryForList("""
                SELECT fencing_token FROM distributed_task_lease WHERE lease_key = ?
                    AND lease_until > CURRENT_TIMESTAMP(3) FOR UPDATE
                """, Long.class, workKey);
            if (active.isEmpty()) return false;
            String token = active.getFirst().toString();
            long ttl = ttlMicros(WORK_TTL);
            if (jdbc.update("UPDATE distributed_task_lease SET owner_id = ?, lease_until = " + DEADLINE
                    + ", updated_at = CURRENT_TIMESTAMP(3) WHERE lease_key = ?", token, ttl, key) == 0) {
                jdbc.update("INSERT INTO distributed_task_lease (lease_key, owner_id, lease_until, updated_at) VALUES (?, ?, "
                    + DEADLINE + ", CURRENT_TIMESTAMP(3))", key, token, ttl);
            }
            return true;
        }));
    }

    public boolean shouldStopWork(LeaseHandle lease) {
        return !Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM distributed_task_lease
                WHERE lease_key = ? AND owner_id = ? AND fencing_token = ? AND lease_until > CURRENT_TIMESTAMP(3))
                AND NOT EXISTS (SELECT 1 FROM distributed_task_lease
                WHERE lease_key = ? AND owner_id = ? AND lease_until > CURRENT_TIMESTAMP(3))
            """, Boolean.class, lease.leaseKey(), lease.ownerId(), lease.fencingToken(),
            "cancel:" + lease.leaseKey(), Long.toString(lease.fencingToken())));
    }

    public void releaseWork(LeaseHandle lease) {
        try {
            release(lease);
        } catch (RuntimeException e) {
            log.warn("任务租约释放失败，将等待过期：{} ({})", lease.leaseKey(), e.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 15_000)
    void renewWorkLeases() {
        for (LeaseHandle lease : held) {
            try {
                if (!renew(lease, WORK_TTL) && held.remove(lease)) {
                    log.warn("任务租约已过期：{}", lease.leaseKey());
                    interruptWorker(lease);
                }
            } catch (RuntimeException e) {
                log.warn("任务租约续期失败：{} ({})", lease.leaseKey(), e.getClass().getSimpleName());
                if (workers.containsKey(lease) && held.remove(lease)) interruptWorker(lease);
            }
        }
    }

    private void interruptWorker(LeaseHandle lease) {
        workers.computeIfPresent(lease, (key, worker) -> {
            worker.interrupt();
            return worker;
        });
    }

    void verifySchema() {
        jdbc.queryForList("SELECT lease_key, owner_id, lease_until, fencing_token, updated_at FROM distributed_task_lease LIMIT 0");
    }

    private static long ttlMicros(Duration ttl) {
        long millis = ttl.toMillis();
        if (millis <= 0) throw new IllegalArgumentException("租约时长必须至少为 1ms");
        return Math.multiplyExact(millis, 1000);
    }

    private static String validateKey(String value) {
        if (value == null || value.isBlank() || value.length() > 96) {
            throw new IllegalArgumentException("租约标识长度必须为 1 到 96 个字符");
        }
        return value;
    }
}
