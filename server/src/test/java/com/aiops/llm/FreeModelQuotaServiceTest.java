package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 免费模型的三类限制：每日次数、每日 token、每分钟速率，以及按用户/按天隔离。 */
@SpringBootTest
@ActiveProfiles("test")
class FreeModelQuotaServiceTest {

    private static final long ALICE = 3001L;
    private static final long BOB = 3002L;

    @Autowired UserRepositories.UsageRepo usageRepo;
    @Autowired FreeModelConfigService freeConfig;
    @Autowired SystemConfigService configService;
    @Autowired TransactionTemplate tx;

    private MutableClock clock;
    private FreeModelQuotaService service;

    @BeforeEach
    void setUp() {
        usageRepo.deleteAll();
        configService.set(FreeModelConfigService.KEY_DAILY_REQUESTS, "");
        configService.set(FreeModelConfigService.KEY_DAILY_TOKENS, "");
        configService.set(FreeModelConfigService.KEY_RATE_PER_MINUTE, "");
        clock = new MutableClock(Instant.parse("2026-10-18T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        service = new FreeModelQuotaService(usageRepo, freeConfig, clock);
    }

    @AfterEach
    void tearDown() {
        usageRepo.deleteAll();
        configService.set(FreeModelConfigService.KEY_DAILY_REQUESTS, "");
        configService.set(FreeModelConfigService.KEY_DAILY_TOKENS, "");
        configService.set(FreeModelConfigService.KEY_RATE_PER_MINUTE, "");
    }

    private void limits(int dailyRequests, long dailyTokens, int ratePerMinute) {
        configService.set(FreeModelConfigService.KEY_DAILY_REQUESTS,
            String.valueOf(dailyRequests));
        configService.set(FreeModelConfigService.KEY_DAILY_TOKENS,
            String.valueOf(dailyTokens));
        configService.set(FreeModelConfigService.KEY_RATE_PER_MINUTE,
            String.valueOf(ratePerMinute));
    }

    /** 直接 new 出来的服务没有 Spring 事务代理，行级锁需要显式开事务。 */
    private void inTx(Runnable body) {
        tx.executeWithoutResult(status -> body.run());
    }

    @Test
    @DisplayName("每日请求次数超限")
    void dailyRequestsExceeded_rejected() {
        limits(2, 0, 0);

        inTx(() -> service.checkAndRecordRequest(ALICE));
        inTx(() -> service.checkAndRecordRequest(ALICE));

        LlmException e = assertThrows(LlmException.class,
            () -> inTx(() -> service.checkAndRecordRequest(ALICE)));
        assertEquals(LlmException.Kind.PERMANENT, e.getKind());
        assertEquals("今日免费模型调用次数已用完，请在设置里填写自己的 API Key", e.getMessage());
    }

    @Test
    @DisplayName("每日 token 超限")
    void dailyTokensExceeded_rejected() {
        limits(100, 100, 0);
        inTx(() -> service.recordTokens(ALICE, 100));

        LlmException e = assertThrows(LlmException.class,
            () -> inTx(() -> service.checkAndRecordRequest(ALICE)));
        assertEquals(LlmException.Kind.PERMANENT, e.getKind());
        assertEquals("今日免费模型 Token 额度已用完，请在设置里填写自己的 API Key", e.getMessage());
    }

    @Test
    void reservationsPreventConcurrentOverspendAndSettleReportedUsage() {
        limits(100, 100, 0);
        FreeModelQuotaService.Reservation[] reservation = new FreeModelQuotaService.Reservation[1];
        inTx(() -> reservation[0] = service.reserveRequest(ALICE, 80));
        assertEquals(80L, service.todayUsage(ALICE).get("tokens"));
        assertThrows(LlmException.class, () -> inTx(() -> service.reserveRequest(ALICE, 30)));
        inTx(() -> service.settle(reservation[0], 25));
        assertEquals(25L, service.todayUsage(ALICE).get("tokens"));
        inTx(() -> service.reserveRequest(ALICE, 70));
        assertEquals(95L, service.todayUsage(ALICE).get("tokens"));
        // No usage, failure or cancellation keeps the reservation in the ledger.
        assertThrows(LlmException.class, () -> inTx(() -> service.reserveRequest(ALICE, 10)));
    }

    @Test
    @DisplayName("每分钟速率超限，窗口滑过后恢复")
    void rateExceeded_rejectedUntilWindowSlides() {
        limits(100, 0, 2);

        inTx(() -> service.checkAndRecordRequest(ALICE));
        inTx(() -> service.checkAndRecordRequest(ALICE));

        LlmException e = assertThrows(LlmException.class,
            () -> inTx(() -> service.checkAndRecordRequest(ALICE)));
        assertEquals("请求太频繁，请稍后再试；也可以填写自己的 API Key 避免平台限流",
            e.getMessage());

        clock.advance(Duration.ofSeconds(61));
        inTx(() -> service.checkAndRecordRequest(ALICE));
    }

    @Test
    @DisplayName("不同用户、不同日期互不影响")
    void differentUsersAndDates_isolated() {
        limits(1, 0, 0);

        inTx(() -> service.checkAndRecordRequest(ALICE));
        assertThrows(LlmException.class,
            () -> inTx(() -> service.checkAndRecordRequest(ALICE)));
        inTx(() -> service.checkAndRecordRequest(BOB));

        clock.advance(Duration.ofDays(1));
        inTx(() -> service.checkAndRecordRequest(ALICE));
    }

    @Test
    @DisplayName("token 累加正确，未产生记录时返回 0/0")
    void recordTokens_accumulates() {
        Map<String, Object> empty = service.todayUsage(ALICE);
        assertEquals(0, empty.get("requests"));
        assertEquals(0L, empty.get("tokens"));

        inTx(() -> service.recordTokens(ALICE, 10));
        inTx(() -> service.recordTokens(ALICE, 15));

        Map<String, Object> used = service.todayUsage(ALICE);
        assertEquals(0, used.get("requests"));
        assertEquals(25L, used.get("tokens"));
    }

    @Test
    @DisplayName("缺表时今日用量降级为 0/0，不抛 500")
    void todayUsage_missingTable_returnsZero() {
        UserRepositories.UsageRepo brokenRepo =
            org.mockito.Mockito.mock(UserRepositories.UsageRepo.class);
        FreeModelConfigService cfg = org.mockito.Mockito.mock(FreeModelConfigService.class);
        org.mockito.Mockito.when(
                brokenRepo.findByUserIdAndUsageDate(ALICE, LocalDate.now(clock)))
            .thenThrow(new org.springframework.dao.InvalidDataAccessResourceUsageException(
                "Table 'user_llm_usage' not found"));

        FreeModelQuotaService s = new FreeModelQuotaService(brokenRepo, cfg, clock);
        Map<String, Object> m = s.todayUsage(ALICE);

        assertEquals(0, m.get("requests"));
        assertEquals(0L, m.get("tokens"));
    }

    @Test
    @DisplayName("当天还没有行时：先幂等插入，再取出来累加")
    void firstCallOfDay_insertsThenAccumulates() {
        UserRepositories.UsageRepo mockRepo =
            org.mockito.Mockito.mock(UserRepositories.UsageRepo.class);
        FreeModelConfigService cfg = org.mockito.Mockito.mock(FreeModelConfigService.class);
        org.mockito.Mockito.when(cfg.dailyRequests()).thenReturn(10);
        org.mockito.Mockito.when(cfg.dailyTokens()).thenReturn(0L);
        org.mockito.Mockito.when(cfg.ratePerMinute()).thenReturn(0);

        LocalDate today = LocalDate.now(clock);
        UserLlmUsage existing = new UserLlmUsage();
        existing.setUserId(ALICE);
        existing.setUsageDate(today);
        existing.setRequests(5);
        existing.setTokens(0L);

        org.mockito.Mockito.when(mockRepo.findForUpdate(ALICE, today))
            .thenReturn(java.util.Optional.of(existing));

        FreeModelQuotaService s = new FreeModelQuotaService(mockRepo, cfg, clock);
        s.checkAndRecordRequest(ALICE);

        assertEquals(6, existing.getRequests());
        // 建行走幂等插入，而不是 saveAndFlush + 捕获唯一键冲突 ——
        // 后者在真实事务里会把事务带进 rollback-only（见 FreeModelQuotaIntegrationTest）。
        var order = org.mockito.Mockito.inOrder(mockRepo);
        order.verify(mockRepo).insertIfAbsent(ALICE, today);
        order.verify(mockRepo).findForUpdate(ALICE, today);
        order.verify(mockRepo).save(existing);
    }

    @Test
    @DisplayName("缺表时调用直接给出可行动提示，而不是 500")
    void checkAndRecordRequest_missingTable_friendlyError() {
        UserRepositories.UsageRepo brokenRepo =
            org.mockito.Mockito.mock(UserRepositories.UsageRepo.class);
        FreeModelConfigService cfg = org.mockito.Mockito.mock(FreeModelConfigService.class);
        org.mockito.Mockito.when(brokenRepo.findForUpdate(ALICE, LocalDate.now(clock)))
            .thenThrow(new org.springframework.dao.InvalidDataAccessResourceUsageException(
                "Table 'user_llm_usage' not found"));

        FreeModelQuotaService s = new FreeModelQuotaService(brokenRepo, cfg, clock);
        LlmException e = assertThrows(LlmException.class,
            () -> s.checkAndRecordRequest(ALICE));

        assertEquals(LlmException.Kind.PERMANENT, e.getKind());
        assertEquals("平台免费模型额度表未初始化，请联系管理员", e.getMessage());
    }

    /** 可手动推进的时钟，用来验证按天隔离与 60 秒滑动窗口。 */
    static final class MutableClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        MutableClock(Instant start, ZoneId zone) {
            this.current = start;
            this.zone = zone;
        }

        void advance(Duration d) {
            current = current.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId newZone) {
            return new MutableClock(current, newZone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
