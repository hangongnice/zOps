package com.aiops.config;

import com.aiops.audit.AuditChainCoordinator;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.repo.AuditRepositories.AuditRepo;
import javax.sql.DataSource;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MultiInstanceCoordinationTest {
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final int ROUNDS = 20;
    private static final int WRITES_PER_NODE = 32;

    @Test
    void h2AuditChainContinuesAcrossTwoWritersAndRollsBackAtomically() {
        DataSource db = h2();
        createCoordinationTables(db);
        verifyConcurrentAudit(db, false);
    }

    @Test
    void h2LeaseCompetitionHasNoDuplicatesAndRejectsStaleOwners() throws Exception {
        DataSource db = h2();
        createCoordinationTables(db);
        verifyLeaseRaces(db);
        var jdbc = new JdbcTemplate(db);
        var a = new DistributedLeaseService(jdbc, new JdbcTransactionManager(db), "node-a");
        var b = new DistributedLeaseService(jdbc, new JdbcTransactionManager(db), "node-b");
        LeaseHandle first = a.tryAcquire("expired", "node-a", TTL).orElseThrow();
        assertThat(a.renew(first, TTL)).isTrue();
        jdbc.update("UPDATE distributed_task_lease SET lease_until = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(3))"
            + " WHERE lease_key = 'expired'");
        assertThat(a.renew(first, TTL)).isFalse();
        LeaseHandle second = b.tryAcquire("expired", "node-b", TTL).orElseThrow();
        assertThat(second.fencingToken()).isEqualTo(first.fencingToken() + 1);
        a.release(first);
        assertThat(a.tryAcquire("expired", "node-a", TTL)).isEmpty();
        b.release(second);
        assertThat(a.tryAcquire("expired", "node-a", TTL)).get().extracting(LeaseHandle::fencingToken)
            .isEqualTo(second.fencingToken() + 1);
    }

    @Test
    void leaseWatchdogInterruptsAnInFlightWorkerAfterExpiry() throws Exception {
        DataSource db = h2();
        createCoordinationTables(db);
        var jdbc = new JdbcTemplate(db);
        var leases = new DistributedLeaseService(jdbc, new JdbcTransactionManager(db), "worker");
        var lease = leases.reserveWork("inspect:policy:7").orElseThrow();
        var running = new java.util.concurrent.CountDownLatch(1);
        var interrupted = new java.util.concurrent.CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var work = pool.submit(() -> leases.runWhileOwned(lease, () -> {
                running.countDown();
                try {
                    new java.util.concurrent.CountDownLatch(1).await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    interrupted.countDown();
                }
                return null;
            }));
            assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE distributed_task_lease SET lease_until = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(3))");
            leases.renewWorkLeases();
            assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
            work.get(5, TimeUnit.SECONDS);
        } finally {
            leases.releaseWork(lease);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "opsmind.coordination.mysql.url", matches = "jdbc:mysql:.+")
    void mysql117To118ContinuesLegacyAuditAndHasNoDuplicateLeaseWinners() throws Exception {
        var db = new DriverManagerDataSource(System.getProperty("opsmind.coordination.mysql.url"),
            System.getProperty("opsmind.coordination.mysql.user", "root"),
            System.getProperty("opsmind.coordination.mysql.password", ""));
        try (var connection = db.getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            assertThat(connection.getMetaData().getDatabaseMajorVersion()).isEqualTo(8);
            assertThat(connection.getCatalog()).isNotBlank();
        }
        var jdbc = new JdbcTemplate(db);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()",
            Long.class)).as("Requires an empty, disposable MySQL schema").isZero();
        var baseline = Flyway.configure().dataSource(db).target("117").load();
        assertThat(baseline.migrate().migrationsExecuted).isEqualTo(1);
        try (var legacy = new AuditNode(db, "legacy", "none")) {
            legacy.writeLegacy();
        }
        var environment = new org.springframework.mock.env.MockEnvironment()
            .withProperty("spring.datasource.url", db.getUrl())
            .withProperty("spring.datasource.username", db.getUsername())
            .withProperty("spring.datasource.password", System.getProperty("opsmind.coordination.mysql.password", ""));
        var context = mock(org.springframework.context.ApplicationContext.class);
        var single = new SingleInstanceGuard(environment, context);
        var otherSingle = new SingleInstanceGuard(environment, context);
        var cluster = new DistributedLeaseService(jdbc, new JdbcTransactionManager(db), "mode-test");
        single.acquire(); // The V117 database has no lease table.
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(otherSingle::acquire).hasMessageContaining("命名锁");
            // Exercise the V117 -> V118 coordination boundary even after newer migrations ship.
            var upgrade = Flyway.configure().dataSource(db).target("118").load();
            assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(upgrade.info().current().getVersion().toString()).isEqualTo("118");
            assertThat(upgrade.migrate().migrationsExecuted).isZero();
            org.assertj.core.api.Assertions.assertThatThrownBy(cluster::registerClusterNode).hasMessageContaining("已有单实例");
        } finally {
            single.release();
        }
        var heartbeat = cluster.registerClusterNode();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(single::acquire).hasMessageContaining("已有集群");
            assertThat(cluster.isActive(heartbeat)).isTrue();
        } finally {
            cluster.releaseWork(heartbeat);
        }
        single.acquire();
        single.release();
        verifyConcurrentAudit(db, true);
        verifyLeaseRaces(db);
    }

    private static void verifyConcurrentAudit(DataSource db, boolean mysql) {
        try (var a = new AuditNode(db, "node-a", mysql ? "none" : "create");
             var b = new AuditNode(db, "node-b", "none");
             var pool = Executors.newFixedThreadPool(2)) {
            if (!mysql) a.writeLegacy();
            var gate = new CyclicBarrier(2);
            var first = pool.submit(() -> writeAuditBatch(gate, a));
            var second = pool.submit(() -> writeAuditBatch(gate, b));
            assertThat(first.get(30, TimeUnit.SECONDS) + second.get(30, TimeUnit.SECONDS)).isEqualTo(2 * WRITES_PER_NODE);

            var jdbc = new JdbcTemplate(db);
            var mostRecent = a.transaction.execute(status -> a.repo.findTopByEntryHashNotNullOrderByIdDesc().orElseThrow());
            assertThat(jdbc.queryForObject("SELECT last_audit_id FROM audit_chain_head WHERE scope_key = 'global'", Long.class))
                .isEqualTo(mostRecent.getId());
            assertThat(jdbc.queryForObject("SELECT last_hash FROM audit_chain_head WHERE scope_key = 'global'", String.class))
                .isEqualTo(mostRecent.getEntryHash());

            CommandAudit independent = a.transaction.execute(status -> {
                var row = writeAudit(a.service, "outer-rolled-back");
                status.setRollbackOnly();
                return row;
            });
            assertThat(independent.getPrevHash()).isEqualTo(mostRecent.getEntryHash());
            assertThat(writeAudit(b.service, "after-rollback").getPrevHash()).isEqualTo(independent.getEntryHash());
            Map<String, Object> result = a.transaction.execute(status -> a.service.verifyChain(200));
            assertThat(result).containsEntry("checked", 1 + 2 * WRITES_PER_NODE + 2)
                .containsEntry("valid", true).containsEntry("brokenAt", null);
        } catch (Exception e) {
            throw new AssertionError("Concurrent audit fixture failed", e);
        }
    }

    private static int writeAuditBatch(CyclicBarrier gate, AuditNode node) throws Exception {
        gate.await(5, TimeUnit.SECONDS);
        for (int i = 0; i < WRITES_PER_NODE; i++) writeAudit(node.service, node.name + "-" + i);
        return WRITES_PER_NODE;
    }

    private static CommandAudit writeAudit(AuditQueryService service, String text) {
        return service.record(null, "tester", text, CommandAudit.SOURCE_INSPECT, true, null, 0, "ok", null, 1);
    }

    private static void verifyLeaseRaces(DataSource db) throws Exception {
        var a = new DistributedLeaseService(new JdbcTemplate(db), new JdbcTransactionManager(db), "node-a");
        var b = new DistributedLeaseService(new JdbcTemplate(db), new JdbcTransactionManager(db), "node-b");
        var executed = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < ROUNDS; i++) {
                String key = i % 2 == 0 ? "inspect:policy:11" : "schedule:task:22";
                var gate = new CyclicBarrier(2);
                var first = pool.submit(() -> attempt(gate, a, key, executed));
                var second = pool.submit(() -> attempt(gate, b, key, executed));
                var one = first.get(10, TimeUnit.SECONDS);
                var two = second.get(10, TimeUnit.SECONDS);
                assertThat(one.isPresent()).isNotEqualTo(two.isPresent());
                one.ifPresent(a::release);
                two.ifPresent(b::release);
            }
        }
        assertThat(executed).hasValue(ROUNDS);
    }

    private static Optional<LeaseHandle> attempt(CyclicBarrier gate, DistributedLeaseService leases, String key,
                                                 AtomicInteger executed) throws Exception {
        gate.await(5, TimeUnit.SECONDS);
        var lease = leases.reserveWork(key);
        lease.ifPresent(handle -> {
            leases.requireWorkLease(handle);
            executed.incrementAndGet();
        });
        return lease;
    }

    private static DataSource h2() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000", "sa", "");
    }

    private static void createCoordinationTables(DataSource db) {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__distributed_coordination.sql")).execute(db);
    }

    private static final class AuditNode implements AutoCloseable {
        private final String name;
        private final LocalContainerEntityManagerFactoryBean factory;
        private final TransactionTemplate transaction;
        private final AuditRepo repo;
        private final SystemConfigService config = mock(SystemConfigService.class);
        private final AuditQueryService service;

        private AuditNode(DataSource db, String name, String schemaAction) {
            this.name = name;
            factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(db);
            factory.setPersistenceUnitName(name);
            factory.setManagedTypes(PersistenceManagedTypes.of(CommandAudit.class.getName()));
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", schemaAction, "hibernate.jdbc.time_zone", "Asia/Shanghai"));
            factory.afterPropertiesSet();
            var emf = factory.getObject();
            var manager = new JpaTransactionManager(emf);
            manager.afterPropertiesSet();
            transaction = new TransactionTemplate(manager);
            repo = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf)).getRepository(AuditRepo.class);
            when(config.fortressAuditChain()).thenReturn(true);
            service = new AuditQueryService(repo);
            service.setConfig(config);
            service.setChainCoordinator(new AuditChainCoordinator(new JdbcTemplate(db), manager, repo));
        }

        private void writeLegacy() {
            var legacy = new AuditQueryService(repo);
            legacy.setConfig(config);
            transaction.execute(status -> writeAudit(legacy, "legacy"));
        }

        @Override
        public void close() {
            factory.destroy();
        }
    }

    @Test void startupSkipsLiveAndUnownedRowsAndFencesExpiredWork() {
        var source = h2();
        createCoordinationTables(source);
        var jdbc = new JdbcTemplate(source);
        var primary = new DistributedLeaseService(jdbc,new JdbcTransactionManager(source),"first");
        var standby = new DistributedLeaseService(jdbc,new JdbcTransactionManager(source),"second");
        for (String key : java.util.List.of("release:fixture","recording:fixture","mail:outbox","gateway:consumer")) {
            var recovered = new java.util.concurrent.atomic.AtomicInteger();
            standby.recoverKnownExpired(key, recovered::incrementAndGet);
            var active = primary.reserveWork(key).orElseThrow();
            standby.recoverKnownExpired(key, recovered::incrementAndGet);
            assertThat(recovered.get()).isZero();
            jdbc.update("UPDATE distributed_task_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE lease_key=?",key);
            standby.recoverKnownExpired(key, recovered::incrementAndGet);
            assertThat(recovered.get()).isEqualTo(1);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> primary.writeWhileOwned(active, recovered::incrementAndGet));
            assertThat(recovered.get()).isEqualTo(1);
        }
    }

}
