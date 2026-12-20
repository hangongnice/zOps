package com.aiops.config;

import com.aiops.audit.AuditChainCoordinator;
import com.aiops.repo.AuditRepositories.AuditRepo;
import com.aiops.security.DistributedRateLimiter;
import com.aiops.security.TicketStore;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.api.StatefulRedisConnection;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SingleInstanceGuardTest {
    @Test
    void disabledAndMissingFlagsCreateNoRedisOrCoordinatorBeans() {
        var runner = new ApplicationContextRunner().withUserConfiguration(ClusterConfiguration.class, SingleInstanceGuard.class)
            .withPropertyValues("aiops.cluster.redis.uri=invalid-uri-for-disabled-mode");
        for (boolean explicit : new boolean[]{false, true}) {
            var contextRunner = explicit ? runner.withPropertyValues("aiops.cluster.multi-instance-enabled=false") : runner;
            contextRunner.run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(RedisClient.class)
                    .doesNotHaveBean(StatefulRedisConnection.class).doesNotHaveBean(TicketStore.class)
                    .doesNotHaveBean(DistributedRateLimiter.class).doesNotHaveBean(DistributedLeaseService.class)
                    .doesNotHaveBean(AuditChainCoordinator.class).doesNotHaveBean(ClusterReadinessCheck.class)
                    .doesNotHaveBean(com.aiops.auth.AuthStateStore.class);
                assertThat(context.getBean(SingleInstanceGuard.class).isAvailable()).isTrue();
            });
        }
    }

    @Test
    void enabledModeSkipsTheMysqlLockAndRecoversAfterRedisReturns() {
        var readiness = mock(ClusterReadinessCheck.class);
        var guard = clusterGuard(readiness);
        guard.acquire();
        verify(readiness).verifyStartup();
        assertThat(guard.isAvailable()).isTrue();

        doThrow(new RedisConnectionException("test network unavailable")).when(readiness).probeRedis();
        guard.healthCheck();
        assertThat(guard.isAvailable()).isFalse();
        assertThat(guard.unavailableReason()).isEqualTo("集群 Redis 不可用");

        doNothing().when(readiness).probeRedis();
        guard.healthCheck();
        assertThat(guard.isAvailable()).isTrue();
        assertThat(guard.unavailableReason()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void pongAloneCannotKeepReadinessAt200() {
        var redis = (io.lettuce.core.api.sync.RedisCommands<String, String>) mock(io.lettuce.core.api.sync.RedisCommands.class);
        when(redis.ping()).thenReturn("PONG");
        var tickets = mock(com.aiops.security.RedisTicketStore.class);
        var limiter = mock(com.aiops.security.RedisSlidingWindowRateLimiter.class);
        var readiness = new ClusterReadinessCheck(redis, tickets, limiter,
            mock(DistributedLeaseService.class), mock(AuditChainCoordinator.class));
        var guard = clusterGuard(readiness);
        var availability = mock(org.springframework.boot.availability.ApplicationAvailability.class);
        when(availability.getReadinessState()).thenReturn(org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC);
        var endpoint = new WebSupportController(null, null, null, mock(JdbcTemplate.class), guard, availability);

        guard.healthCheck();
        assertThat(endpoint.ready().getStatusCode().value()).isEqualTo(503);
        var entry = new java.util.concurrent.atomic.AtomicReference<com.aiops.security.AuthInterceptor.TicketEntry>();
        when(tickets.store(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong()))
            .thenAnswer(call -> { entry.set(call.getArgument(1)); return true; });
        when(tickets.redeem(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
            .thenAnswer(call -> entry.get());
        guard.healthCheck();
        assertThat(endpoint.ready().getStatusCode().value()).isEqualTo(503);
        when(limiter.tryAcquire(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.any(DistributedRateLimiter.Window.class))).thenReturn(true);
        guard.healthCheck();
        assertThat(endpoint.ready().getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void enabledModeRefusesStartupIfRedisOrCoordinatorsAreMissing() {
        var readiness = mock(ClusterReadinessCheck.class);
        doThrow(new IllegalStateException("集群 Redis 检查失败")).when(readiness).verifyStartup();
        assertThatThrownBy(clusterGuard(readiness)::acquire).hasMessageContaining("集群 Redis");
        assertThatThrownBy(clusterGuard(null)::acquire).hasMessageContaining("协调组件未装配");
    }

    @Test
    @EnabledIfSystemProperty(named = "opsmind.coordination.redis.uri", matches = ".+")
    void enabledSpringContextChecksRealRedisAndStartsWithoutTheMysqlLock() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__distributed_coordination.sql")).execute(db);
        new ApplicationContextRunner().withUserConfiguration(ClusterConfiguration.class, SingleInstanceGuard.class)
            .withBean(JdbcTemplate.class, () -> new JdbcTemplate(db))
            .withBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(db))
            .withBean(ObjectMapper.class, JsonMapper::new)
            .withBean(AuditRepo.class, () -> mock(AuditRepo.class))
            .withPropertyValues("aiops.cluster.multi-instance-enabled=true",
                "aiops.cluster.redis.uri=" + System.getProperty("opsmind.coordination.redis.uri"),
                "aiops.cluster.redis.timeout-ms=2000", "aiops.cluster.redis.key-prefix=p2-context:",
                "spring.datasource.url=jdbc:mysql:unusable")
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(TicketStore.class).hasSingleBean(DistributedRateLimiter.class)
                    .hasSingleBean(DistributedLeaseService.class).hasSingleBean(AuditChainCoordinator.class);
                assertThat(context.getBean(SingleInstanceGuard.class).isAvailable()).isTrue();
            });
    }

    private static SingleInstanceGuard clusterGuard(ClusterReadinessCheck readiness) {
        var env = new MockEnvironment().withProperty("aiops.cluster.multi-instance-enabled", "true")
            .withProperty("spring.datasource.url", "jdbc:mysql:unusable");
        return new SingleInstanceGuard(env, mock(ApplicationContext.class), readiness);
    }
}
