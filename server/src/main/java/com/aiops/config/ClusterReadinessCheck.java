package com.aiops.config;

import com.aiops.audit.AuditChainCoordinator;
import com.aiops.security.AuthInterceptor.TicketEntry;
import com.aiops.security.AuthInterceptor.TicketPurpose;
import com.aiops.security.DistributedRateLimiter.Window;
import com.aiops.security.RedisSlidingWindowRateLimiter;
import com.aiops.security.RedisTicketStore;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.UUID;

public final class ClusterReadinessCheck {
    private final RedisCommands<String, String> redis;
    private final RedisTicketStore tickets;
    private final RedisSlidingWindowRateLimiter limiter;
    private final DistributedLeaseService leases;
    private final AuditChainCoordinator audit;
    private final String probeKey = "readiness:probe:" + UUID.randomUUID();
    private DistributedLeaseService.LeaseHandle heartbeat;

    ClusterReadinessCheck(RedisCommands<String, String> redis, RedisTicketStore tickets,
                          RedisSlidingWindowRateLimiter limiter, DistributedLeaseService leases,
                          AuditChainCoordinator audit) {
        this.redis = redis;
        this.tickets = tickets;
        this.limiter = limiter;
        this.leases = leases;
        this.audit = audit;
    }

    void verifyStartup() {
        try {
            probeRedis();
        } catch (RuntimeException e) {
            throw new IllegalStateException("集群 Redis 票据或限流检查失败，请检查 Redis 6.2+ 与命令权限（"
                + e.getClass().getSimpleName() + "）");
        }
        try {
            leases.verifySchema();
        } catch (RuntimeException e) {
            throw new IllegalStateException("集群数据库协调检查失败，请确认已执行 SQL 118 迁移", e);
        }
        heartbeat = leases.registerClusterNode();
        try {
            audit.initialize();
        } catch (RuntimeException e) {
            release();
            throw new IllegalStateException("集群审计链头初始化失败，请确认已执行 SQL 118 迁移", e);
        }
    }

    void probeRedis() {
        if (!"PONG".equals(redis.ping())) throw new IllegalStateException("Redis PING 未返回 PONG");
        long now = System.currentTimeMillis();
        long ttl = 10_000;
        var entry = new TicketEntry("readiness", null, now + ttl, TicketPurpose.SSE_SESSION);
        if (!tickets.store(probeKey, entry, ttl) || !entry.equals(tickets.redeem(probeKey, now, entry.purpose()))
                || !limiter.tryAcquire(probeKey, now, new Window(ttl, 10))) {
            throw new IllegalStateException("分布式票据或限流探针失败");
        }
    }

    boolean heartbeatLost() {
        return heartbeat != null && !leases.isActive(heartbeat);
    }

    void release() {
        if (heartbeat != null) leases.releaseWork(heartbeat);
    }
}
