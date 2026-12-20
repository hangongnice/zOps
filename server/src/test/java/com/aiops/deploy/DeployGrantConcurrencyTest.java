package com.aiops.deploy;

import com.aiops.common.BizException;
import com.aiops.repo.TaskRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审批并发：两个管理员同时处理同一条申请时，只能有一个生效。
 *
 * <p>修之前的写法是「先查后写」：两个线程都读到 PENDING，然后各写各的，
 * 后提交的那个把先提交的决定（连同 expiresAt 一起）静默盖掉，
 * 两个管理员都以为自己的处理成功了。
 */
@SpringBootTest
@ActiveProfiles("test")
class DeployGrantConcurrencyTest {

    @Autowired
    DeployGrantService service;

    @MockitoSpyBean
    TaskRepositories.DeployGrantRepo repo;

    @Autowired
    SaveBarrier barrier;

    @BeforeEach
    void armSaveBarrier() {
        barrier.disarm();
        // save 是「读到旧状态」之后的写入口：让两个线程都读完再一起写，
        // 旧写法必然两边都成功，测试不靠 sleep 碰运气。
        Answer<?> delegate =
            Mockito.mockingDetails(repo).getMockCreationSettings().getDefaultAnswer();
        Mockito.doAnswer(inv -> {
            barrier.arrive();
            return delegate.answer(inv);
        }).when(repo).save(Mockito.any(DeployGrant.class));
    }

    @Test
    void concurrentApproveAndRejectOnlyOneWins() throws Exception {
        DeployGrant g = pending(9001L);
        Instant expiry = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);

        barrier.arm();
        Outcome[] r = race(
            () -> attempt(() -> service.approve(g.getId(), "adminA", expiry)),
            () -> attempt(() -> service.reject(g.getId(), "adminB", "需求不合理")));

        Outcome approve = r[0];
        Outcome reject = r[1];
        assertEquals(1, okCount(approve, reject), "两个管理员同时处理同一条申请，只能有一个生效");
        assertAlreadyHandled(failOf(approve, reject));

        DeployGrant finalRow = repo.findById(g.getId()).orElseThrow();
        assertNotNull(finalRow.getReviewedAt(), "审批时间必须写上");
        if (approve.ok()) {
            assertEquals(DeployGrant.STATUS_APPROVED, finalRow.getStatus());
            assertEquals("adminA", finalRow.getReviewedBy());
            assertClose(expiry, finalRow.getExpiresAt());
        } else {
            assertEquals(DeployGrant.STATUS_REJECTED, finalRow.getStatus());
            assertEquals("adminB", finalRow.getReviewedBy());
            assertEquals("需求不合理", finalRow.getReviewNote());
        }
    }

    @Test
    void concurrentApprovalsKeepTheFirstDecision() throws Exception {
        DeployGrant g = pending(9002L);
        Instant first = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);
        Instant second = Instant.now().plus(8, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);

        barrier.arm();
        Outcome[] r = race(
            () -> attempt(() -> service.approve(g.getId(), "adminA", first)),
            () -> attempt(() -> service.approve(g.getId(), "adminB", second)));

        assertEquals(1, okCount(r[0], r[1]), "两个管理员同时批准，只能有一条生效");
        assertAlreadyHandled(failOf(r[0], r[1]));

        DeployGrant finalRow = repo.findById(g.getId()).orElseThrow();
        assertEquals(DeployGrant.STATUS_APPROVED, finalRow.getStatus());
        Outcome winner = r[0].ok() ? r[0] : r[1];
        assertEquals(winner.grant().getReviewedBy(), finalRow.getReviewedBy());
        // 有效期不能被后到的那次悄悄改掉
        assertClose(winner.grant().getExpiresAt(), finalRow.getExpiresAt());
    }

    /** 永久授权（有效期为空）和不填意见的拒绝，字段也必须照写。 */
    @Test
    void permanentApprovalAndBlankNoteStillWriteEveryField() {
        DeployGrant approved = pending(9003L);
        DeployGrant result = service.approve(approved.getId(), "adminA", null);
        assertEquals(DeployGrant.STATUS_APPROVED, result.getStatus());
        assertEquals("adminA", result.getReviewedBy());
        assertNotNull(result.getReviewedAt());
        assertNull(result.getExpiresAt(), "永久授权不该有有效期");

        DeployGrant rejected = pending(9004L);
        DeployGrant rejectedResult = service.reject(rejected.getId(), "adminB", null);
        assertEquals(DeployGrant.STATUS_REJECTED, rejectedResult.getStatus());
        assertEquals("adminB", rejectedResult.getReviewedBy());
        assertNotNull(rejectedResult.getReviewedAt());
        assertNull(rejectedResult.getReviewNote());
    }

    // ==================== 收回授权 ====================

    @Test
    void concurrentRevokeOnlyOneSucceeds() throws Exception {
        DeployGrant g = service.grantDirectly(9011L, "并发收回", "admin", null);

        Outcome[] r = race(
            () -> attempt(() -> service.revoke(g.getId(), "adminA")),
            () -> attempt(() -> service.revoke(g.getId(), "adminB")));

        assertEquals(1, okCount(r[0], r[1]), "两个管理员同时收回同一条授权，只能有一个生效");
        Outcome failed = failOf(r[0], r[1]);
        assertEquals(400, ((BizException) failed.error()).getCode());
        assertTrue(failed.error().getMessage().contains("只有已批准的授权可以收回"),
            "错误文案要说清楚：" + failed.error().getMessage());

        DeployGrant finalRow = repo.findById(g.getId()).orElseThrow();
        assertEquals(DeployGrant.STATUS_REVOKED, finalRow.getStatus());
        assertNotNull(finalRow.getReviewedAt());
        Outcome winner = r[0].ok() ? r[0] : r[1];
        assertEquals(winner.grant().getReviewedBy(), finalRow.getReviewedBy(),
            "收回人不能被后到的那次覆盖");
    }

    @Test
    void revokeOfPendingGrantIsRejected() {
        DeployGrant g = pending(9012L);
        BizException e = org.junit.jupiter.api.Assertions.assertThrows(BizException.class,
            () -> service.revoke(g.getId(), "adminA"));
        assertEquals(400, e.getCode());
        assertEquals(DeployGrant.STATUS_PENDING,
            repo.findById(g.getId()).orElseThrow().getStatus());
    }

    @Test
    void revokeAllOnlyTouchesValidGrants() {
        DeployGrant valid = service.grantDirectly(9013L, "有效", "admin", null);
        DeployGrant expired = service.grantDirectly(9013L, "已过期", "admin",
            Instant.now().minus(1, ChronoUnit.HOURS));

        int n = service.revokeAllForUser(9013L, "admin");

        assertEquals(1, n, "只收回仍然有效的授权");
        assertEquals(DeployGrant.STATUS_REVOKED,
            repo.findById(valid.getId()).orElseThrow().getStatus());
        assertEquals(DeployGrant.STATUS_APPROVED,
            repo.findById(expired.getId()).orElseThrow().getStatus(),
            "已过期的授权不该被这次批量收回动到");
    }

// ==================== 内部工具 ====================
    private DeployGrant pending(Long userId) {
        DeployGrant g = new DeployGrant();
        g.setUserId(userId);
        g.setStatus(DeployGrant.STATUS_PENDING);
        g.setPurpose("装 MySQL");
        g.setRequestedAt(Instant.now());
        return repo.save(g);
    }

    /** 两个动作同时开跑：先各自就位，再一起放行。 */
    private Outcome[] race(Callable<Outcome> a, Callable<Outcome> b) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Outcome> fa = pool.submit(waitForGo(ready, go, a));
            Future<Outcome> fb = pool.submit(waitForGo(ready, go, b));
            assertTrue(ready.await(10, TimeUnit.SECONDS), "两个线程没能同时就位");
            go.countDown();
            return new Outcome[] {
                fa.get(20, TimeUnit.SECONDS),
                fb.get(20, TimeUnit.SECONDS)
            };
        } finally {
            pool.shutdownNow();
        }
    }

    private Callable<Outcome> waitForGo(CountDownLatch ready, CountDownLatch go,
                                         Callable<Outcome> task) {
        return () -> {
            ready.countDown();
            go.await();
            return task.call();
        };
    }

    private Outcome attempt(Callable<DeployGrant> action) {
        try {
            return new Outcome(true, action.call(), null);
        } catch (BizException e) {
            return new Outcome(false, null, e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int okCount(Outcome... outcomes) {
        int n = 0;
        for (Outcome o : outcomes) {
            if (o.ok()) {
                n++;
            }
        }
        return n;
    }

    private Outcome failOf(Outcome... outcomes) {
        for (Outcome o : outcomes) {
            if (!o.ok()) {
                return o;
            }
        }
        throw new AssertionError("两次处理都失败了？");
    }

    private void assertAlreadyHandled(Outcome failed) {
        assertTrue(failed.error() instanceof BizException,
            "失败的一方应该拿到明确的业务错误，实际是：" + failed.error());
        BizException e = (BizException) failed.error();
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("已经处理过了"), "错误文案要说清楚：" + e.getMessage());
    }

    private void assertClose(Instant expected, Instant actual) {
        assertNotNull(actual, "有效期不该被丢掉");
        assertTrue(Math.abs(expected.toEpochMilli() - actual.toEpochMilli()) < 1000,
            "有效期应该是 " + expected + "，实际 " + actual);
    }

    private record Outcome(boolean ok, DeployGrant grant, Throwable error) {
    }

    /**
     * save 的拦截闸：让两个线程都「读到旧状态」之后才允许写。
     *
     * <p>修好之后审批走的是带条件的 UPDATE，不再经过 save，这个闸不会被触发；
     * 它只用来让旧写法必然暴露出「两边都成功」的竞态，测试不靠 sleep 碰运气。
     */
    static class SaveBarrier {

        private volatile CountDownLatch latch;

        void arm() {
            latch = new CountDownLatch(2);
        }

        void disarm() {
            latch = null;
        }

        void arrive() {
            CountDownLatch l = latch;
            if (l == null) {
                return;
            }
            l.countDown();
            try {
                l.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @TestConfiguration
    static class BarrierConfig {

        @Bean
        SaveBarrier saveBarrier() {
            return new SaveBarrier();
        }
    }
}
