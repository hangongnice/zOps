package com.aiops.config;

import com.aiops.audit.AuditChainCoordinator;
import com.aiops.auth.AuthStateStore;
import com.aiops.auth.RedisAuthStateStore;
import com.aiops.repo.AuditRepositories.AuditRepo;
import com.aiops.security.RedisSlidingWindowRateLimiter;
import com.aiops.security.RedisTicketStore;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aiops.cluster.multi-instance-enabled", havingValue = "true")
public class ClusterConfiguration {
    @Bean(destroyMethod = "shutdown")
    RedisClient clusterRedisClient(@Value("${aiops.cluster.redis.uri}") String address,
                                   @Value("${aiops.cluster.redis.timeout-ms}") long timeoutMs) {
        if (timeoutMs <= 0) throw new IllegalStateException("集群 Redis 超时必须为正数");
        RedisURI uri;
        try {
            uri = RedisURI.create(address);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("aiops.cluster.redis.uri 无效");
        }
        Duration timeout = Duration.ofMillis(timeoutMs);
        uri.setTimeout(timeout);
        RedisClient client = RedisClient.create(uri);
        client.setOptions(ClientOptions.builder()
            .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .build());
        return client;
    }

    @Bean(destroyMethod = "close")
    StatefulRedisConnection<String, String> clusterRedisConnection(RedisClient clusterRedisClient) {
        try {
            return clusterRedisClient.connect();
        } catch (RuntimeException e) {
            throw new IllegalStateException("集群 Redis 连接失败，请检查地址、认证与服务状态（"
                + e.getClass().getSimpleName() + "）");
        }
    }

    @Bean
    RedisTicketStore redisTicketStore(StatefulRedisConnection<String, String> redis, ObjectMapper json,
                                     @Value("${aiops.cluster.redis.key-prefix}") String prefix) {
        return new RedisTicketStore(redis.sync(), json, prefix);
    }

    @Bean
    RedisSlidingWindowRateLimiter redisRateLimiter(StatefulRedisConnection<String, String> redis,
                                                  @Value("${aiops.cluster.redis.key-prefix}") String prefix) {
        return new RedisSlidingWindowRateLimiter(redis.sync(), prefix);
    }

    @Bean
    AuthStateStore redisAuthStateStore(StatefulRedisConnection<String, String> redis,
                                      @Value("${aiops.cluster.redis.key-prefix}") String prefix) {
        return new RedisAuthStateStore(redis.sync(), prefix);
    }

    @Bean
    DistributedLeaseService distributedLeaseService(JdbcTemplate jdbc, PlatformTransactionManager tx,
                                                     @Value("${aiops.cluster.node-id:}") String nodeId) {
        return new DistributedLeaseService(jdbc, tx, nodeId);
    }

    @Bean
    AuditChainCoordinator auditChainCoordinator(JdbcTemplate jdbc, PlatformTransactionManager tx, AuditRepo repo) {
        return new AuditChainCoordinator(jdbc, tx, repo);
    }

    @Bean
    @DependsOnDatabaseInitialization
    ClusterReadinessCheck clusterReadinessCheck(StatefulRedisConnection<String, String> redis, RedisTicketStore tickets,
                                                RedisSlidingWindowRateLimiter limiter, DistributedLeaseService leases,
                                                AuditChainCoordinator audit) {
        return new ClusterReadinessCheck(redis.sync(), tickets, limiter, leases, audit);
    }
}
