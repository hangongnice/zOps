package com.aiops.llm;

import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 额度表建行的**真实事务行为**。
 *
 * <p>建行必须连真实数据库验：单测把仓库 mock 掉时，「并发撞唯一键后重取」
 * 那条路径永远通过。真实事务里不是这样 —— saveAndFlush 抛出的唯一键异常会让
 * 失败的实体留在持久化上下文里，后续查询触发 auto-flush 再次失败，事务被带进
 * rollback-only，重试形同虚设，用户看到的是「额度表未初始化，请联系管理员」。
 *
 * <p>这里连真实数据库（H2 的 MySQL 模式，与生产同为 MySQL 方言）跑，
 * 才测得出「建行」这件事到底行不行。
 */
@SpringBootTest
@ActiveProfiles("test")
class FreeModelQuotaIntegrationTest {

    @Autowired FreeModelQuotaService service;
    @Autowired UserRepositories.UsageRepo repo;
    @Autowired org.springframework.transaction.support.TransactionTemplate transaction;

    private static final Long ALICE = 9001L;

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    @Test
    @DisplayName("当天首次调用：建行成功，额度记 1 次")
    void firstCallOfDay_createsRow() {
        service.checkAndRecordRequest(ALICE);

        UserLlmUsage row = repo.findByUserIdAndUsageDate(ALICE, LocalDate.now()).orElse(null);
        assertTrue(row != null, "首次调用后应当建出当天用量行");
        assertEquals(1, row.getRequests());
    }

    @Test
    @DisplayName("建行是幂等的：重复插入不抛异常，也不重置已有计数")
    @Transactional
    void insertIfAbsent_isIdempotent() {
        LocalDate today = LocalDate.now();
        repo.insertIfAbsent(ALICE, today);
        // 第二次必须不抛 —— 真实事务里一旦抛异常，整个事务就废了
        assertDoesNotThrow(() -> repo.insertIfAbsent(ALICE, today),
            "重复插入应当被安静忽略，而不是抛唯一键异常");

        service.checkAndRecordRequest(ALICE);

        UserLlmUsage row = repo.findByUserIdAndUsageDate(ALICE, today).orElse(null);
        assertTrue(row != null);
        assertEquals(1, row.getRequests(), "幂等插入不应把已有计数重置掉");
    }

    @Test
    @DisplayName("并发首次调用：全部成功且计数不丢")
    void concurrentFirstCalls_allSucceed() throws Exception {
        int threads = 4;
        var pool = Executors.newFixedThreadPool(threads);
        var start = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    service.checkAndRecordRequest(ALICE);
                } catch (Throwable t) {
                    errors.add(t);
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "并发调用超时未结束");

        assertTrue(errors.isEmpty(), "并发首次调用不应报错，实际：" + errors);
        UserLlmUsage row = repo.findByUserIdAndUsageDate(ALICE, LocalDate.now()).orElse(null);
        assertTrue(row != null, "并发调用后应当存在当天用量行");
        assertEquals(threads, row.getRequests(), "每一次调用都应计入，不能丢");
    }

    @Test
    void concurrentFirstCallsCannotExceedDailyLimit() throws Exception {
        verifyConcurrentLimit(repo, transaction);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "opsmind.quota.mysql.url", matches = "jdbc:mysql:.+")
    void mysqlRepeatableReadSerializesConcurrentFirstCalls() throws Exception {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource(System.getProperty("opsmind.quota.mysql.url"),
            System.getProperty("opsmind.coordination.mysql.user", "root"),
            System.getProperty("opsmind.coordination.mysql.password", ""));
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()", Integer.class));
        var factory = new org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(db);
        factory.setManagedTypes(org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes.of(UserLlmUsage.class.getName()));
        factory.setJpaVendorAdapter(new org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(java.util.Map.of("hibernate.hbm2ddl.auto", "create-drop"));
        factory.afterPropertiesSet();
        try {
            var emf = factory.getObject();
            var manager = new org.springframework.orm.jpa.JpaTransactionManager(emf);
            var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
            var repos = new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(
                org.springframework.orm.jpa.SharedEntityManagerCreator.createSharedEntityManager(emf));
            verifyConcurrentLimit(repos.getRepository(UserRepositories.UsageRepo.class), tx);
        } finally {
            factory.destroy();
        }
    }

    private static void verifyConcurrentLimit(UserRepositories.UsageRepo usageRepo,
                                              org.springframework.transaction.support.TransactionTemplate tx) throws Exception {
        var limits = org.mockito.Mockito.mock(FreeModelConfigService.class);
        org.mockito.Mockito.when(limits.dailyRequests()).thenReturn(2);
        var quota = new FreeModelQuotaService(usageRepo, limits, java.time.Clock.systemDefaultZone());
        var barrier = new java.util.concurrent.CyclicBarrier(4);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var requests = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 4; i++) {
                requests.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        tx.executeWithoutResult(status -> quota.checkAndRecordRequest(ALICE));
                        return true;
                    } catch (LlmClient.LlmException e) {
                        assertTrue(e.getMessage().contains("今日免费模型调用次数已用完"), e::getMessage);
                        return false;
                    }
                }));
            }
            int accepted = 0;
            for (var request : requests) if (request.get(15, TimeUnit.SECONDS)) accepted++;
            assertEquals(2, accepted);
        }
        assertEquals(2, quota.todayUsage(ALICE).get("requests"));
    }
}
