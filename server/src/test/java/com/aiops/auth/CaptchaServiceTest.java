package com.aiops.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptchaServiceTest {

    private final CaptchaService svc = new CaptchaService();

    static int answer(CaptchaService service, String id) {
        var store = (AuthStateStore) org.springframework.test.util.ReflectionTestUtils.getField(service, "store");
        return Integer.parseInt(store.get(AuthStateStore.CHALLENGE_PREFIX + id, System.currentTimeMillis()).split(":")[0]);
    }

    @Test
    void issue_returnsWellFormedQuestion() {
        CaptchaService.ChallengeView v = svc.issue();
        assertNotNull(v.id());
        assertTrue(v.image().startsWith("data:image/png;base64,"));
        try {
            var bytes = java.util.Base64.getDecoder().decode(v.image().split(",", 2)[1]);
            var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            assertEquals(240, image.getWidth());
            assertEquals(64, image.getHeight());
        } catch (java.io.IOException e) { throw new AssertionError(e); }
    }

    @Test
    void verify_correctAnswerReturnsUsableOneTimeToken() {
        CaptchaService.ChallengeView v = svc.issue();
        CaptchaService.Pass pass = svc.verify(v.id(), String.valueOf(answer(svc, v.id())));
        assertNotNull(pass, "答对应发放凭证");
        assertTrue(svc.consumePass(pass.token()), "凭证首次可用");
        assertFalse(svc.consumePass(pass.token()), "凭证只能用一次");
    }

    @Test
    void verify_wrongAnswerKeepsChallengeForRetry() {
        CaptchaService.ChallengeView v = svc.issue();
        int answer = answer(svc, v.id());
        assertNull(svc.verify(v.id(), String.valueOf(answer + 100)));
        assertNotNull(svc.verify(v.id(), String.valueOf(answer)), "错一次不该直接作废");
    }

    @Test
    void verify_invalidatesAfterTooManyAttempts() {
        CaptchaService.ChallengeView v = svc.issue();
        int answer = answer(svc, v.id());
        for (int i = 0; i < 3; i++) {
            svc.verify(v.id(), String.valueOf(answer + 100));
        }
        assertNull(svc.verify(v.id(), String.valueOf(answer)), "连续答错 3 次后作废");
    }

    @Test
    void sharedStoreAllowsOnlyOneCrossNodeChallengeAndPassConsume() throws Exception {
        var store = new AuthStateStore.Memory();
        verifyCrossNodeConsume(store, store);
    }

    static void verifyCrossNodeConsume(AuthStateStore firstStore, AuthStateStore secondStore) throws Exception {
        var first = new CaptchaService();
        var second = new CaptchaService();
        first.setAuthStateStore(firstStore);
        second.setAuthStateStore(secondStore);
        var challenge = first.issue();
        String solution = Integer.toString(answer(first, challenge.id()));
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(5, java.util.concurrent.TimeUnit.SECONDS); return first.verify(challenge.id(), solution); });
            var b = pool.submit(() -> { barrier.await(5, java.util.concurrent.TimeUnit.SECONDS); return second.verify(challenge.id(), solution); });
            var aPass = a.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var bPass = b.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue((aPass == null) != (bPass == null));
            var other = aPass == null ? first : second;
            var pass = aPass == null ? bPass : aPass;
            assertTrue(other.consumePass(pass.token()));
            assertFalse(first.consumePass(pass.token()));
            assertFalse(second.consumePass(pass.token()));
        }
    }

    @Test
    void verify_allowsCorrectAnswerOnThirdAttempt() {
        CaptchaService.ChallengeView challenge = svc.issue();
        int expected = answer(svc, challenge.id());
        assertNull(svc.verify(challenge.id(), String.valueOf(expected + 100)));
        assertNull(svc.verify(challenge.id(), String.valueOf(expected + 100)));
        assertNotNull(svc.verify(challenge.id(), String.valueOf(expected)));
    }

    @Test
    void verify_parallelCorrectAnswersIssueOnlyOnePass() throws Exception {
        CaptchaService.ChallengeView challenge = svc.issue();
        String expected = String.valueOf(answer(svc, challenge.id()));
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<CaptchaService.Pass>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> { start.await(); return svc.verify(challenge.id(), expected); }));
            }
            start.countDown();
            int passed = 0;
            for (var task : tasks) {
                if (task.get(5, java.util.concurrent.TimeUnit.SECONDS) != null) passed++;
            }
            assertEquals(1, passed);
        }
    }

    @Test
    void verify_rejectsNonNumericOrUnknownInput() {
        assertNull(svc.verify("no-such-id", "1"));
        CaptchaService.ChallengeView v = svc.issue();
        assertNull(svc.verify(v.id(), "abc"), "非数字答案直接判错");
        assertNull(svc.verify(v.id(), " "), "空答案直接判错");
        assertNull(svc.verify(null, "1"));
    }

    @Test
    void consumePass_rejectsUnknownOrBlank() {
        assertFalse(svc.consumePass(null));
        assertFalse(svc.consumePass(""));
        assertFalse(svc.consumePass("not-a-real-token"));
    }

    @Test
    void issue_isRateLimitedPerSource() {
        CaptchaService s = new CaptchaService();
        for (int i = 0; i < CaptchaService.MAX_ISSUE_PER_MINUTE; i++) {
            assertNotNull(s.issue("1.2.3.4"), "额度内的请求应当正常发题");
        }
        com.aiops.common.BizException e = assertThrows(com.aiops.common.BizException.class,
            () -> s.issue("1.2.3.4"), "同一来源超过额度应当被限流");
        assertEquals(429, e.getCode());
    }

    @Test
    void issue_rateLimitIsPerSourceNotGlobal() {
        CaptchaService s = new CaptchaService();
        for (int i = 0; i < CaptchaService.MAX_ISSUE_PER_MINUTE; i++) {
            s.issue("1.2.3.4");
        }
        assertNotNull(s.issue("5.6.7.8"), "别的来源不该被连带限流");
    }

    @Test
    void issue_whenFullRefusesNewChallengeWithoutWipingOthers() {
        CaptchaService s = new CaptchaService();
        var first = s.issue("seed");
        var store = (AuthStateStore) org.springframework.test.util.ReflectionTestUtils.getField(s, "store");
        long now = System.currentTimeMillis();
        String entry = store.get(AuthStateStore.CHALLENGE_PREFIX + first.id(), now);
        for (int i = 1; i < 5000; i++) {
            assertTrue(store.replace(AuthStateStore.CHALLENGE_PREFIX + "fixture-" + i, null, entry, 60_000, now));
        }
        com.aiops.common.BizException e = assertThrows(com.aiops.common.BizException.class,
            () -> s.issue("9.9.9.9"), "满了应当拒绝新请求");
        assertEquals(429, e.getCode());
        // 拒绝之后，先前发出的题必须仍然能用（不能整体清空）
        assertNotNull(s.verify(first.id(), Integer.toString(answer(s, first.id()))));
    }
}
