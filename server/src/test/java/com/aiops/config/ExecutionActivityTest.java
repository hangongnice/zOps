package com.aiops.config;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionActivityTest {
    @Test
    void aShortOperationFinishesWithinTheFirstSwitchRequest() throws Exception {
        var activity = new ExecutionActivity(Duration.ofSeconds(2));
        var permit = activity.begin();
        var change = new FutureTask<>(() -> activity.changeWhenIdle(() -> "switched"));
        Thread changer = Thread.ofPlatform().start(change);
        try {
            awaitWaiting(changer);
            assertFalse(change.isDone());
            permit.close();
            assertEquals("switched", change.get(2, TimeUnit.SECONDS));
        } finally {
            permit.close();
            changer.interrupt();
            changer.join(2_000);
        }
    }

    @Test
    void anAlreadyAdmittedTaskMayStartItsNestedSshOperationWhileSwitchWaits() throws Exception {
        var activity = new ExecutionActivity(Duration.ofSeconds(2));
        var nestedRan = new AtomicBoolean();
        Runnable admitted = activity.decorate(() -> {
            try (var nested = activity.begin()) {
                nestedRan.set(true);
            }
        });
        var change = new FutureTask<>(() -> activity.changeWhenIdle(() -> "switched"));
        Thread changer = Thread.ofPlatform().start(change);
        try {
            awaitWaiting(changer);
            admitted.run();
            assertTrue(nestedRan.get());
            assertEquals("switched", change.get(2, TimeUnit.SECONDS));
        } finally {
            changer.interrupt();
            changer.join(2_000);
        }
    }

    @Test
    void anActualSwitchExcludesAnotherSwitchAndNewOperations() throws Exception {
        var activity = new ExecutionActivity(Duration.ofSeconds(2));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new FutureTask<>(() -> activity.changeWhenIdle(() -> {
            entered.countDown();
            try {
                if (!release.await(2, TimeUnit.SECONDS)) throw new AssertionError("Switch action was not released");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            return "first";
        }));
        Thread changer = Thread.ofPlatform().start(first);
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            BizException competing = assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> "second"));
            assertEquals(409, competing.getCode());
            assertEquals(409, assertThrows(BizException.class, activity::begin).getCode());
        } finally {
            release.countDown();
            changer.join(2_000);
        }
        assertEquals("first", first.get(2, TimeUnit.SECONDS));
        try (var permit = activity.begin()) {
            assertNotNull(permit);
        }
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    @Test
    void anOperationThatOutlivesTheWaitKeepsItsPermitAndPreventsTheAction() {
        var activity = new ExecutionActivity(Duration.ofMillis(40));
        var called = new AtomicBoolean();
        try (var permit = activity.begin()) {
            BizException busy = assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> {
                called.set(true);
                return "must not run";
            }));
            assertEquals(409, busy.getCode());
            assertFalse(called.get());
            // A timeout must leave the existing operation counted.
            assertEquals(409, assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> "still busy")).getCode());
        }
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    @Test
    void interruptionRestoresTheFlagAndLeavesFurtherRequestsUsable() throws Exception {
        var activity = new ExecutionActivity(Duration.ofSeconds(2));
        var interrupted = new AtomicBoolean();
        var called = new AtomicBoolean();
        var change = new FutureTask<>(() -> {
            try {
                activity.changeWhenIdle(() -> { called.set(true); return "must not run"; });
                throw new AssertionError("Interrupted wait returned normally");
            } catch (BizException e) {
                interrupted.set(Thread.currentThread().isInterrupted());
                return e;
            }
        });
        Thread changer;
        try (var permit = activity.begin()) {
            changer = Thread.ofPlatform().start(change);
            awaitWaiting(changer);
            changer.interrupt();
            assertEquals(409, change.get(2, TimeUnit.SECONDS).getCode());
            assertTrue(interrupted.get());
            assertFalse(called.get());
        }
        changer.join(2_000);
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    @Test
    void aFailingSwitchReopensAdmission() {
        var activity = new ExecutionActivity();
        assertThrows(IllegalStateException.class, () -> activity.changeWhenIdle(() -> {
            assertThrows(BizException.class, activity::begin);
            throw new IllegalStateException("Save failed");
        }));
        try (var permit = activity.begin()) {
            assertNotNull(permit);
        }
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    @Test
    void closingAPermitTwiceDoesNotReleaseAnotherOperation() {
        var activity = new ExecutionActivity(Duration.ZERO);
        var first = activity.begin();
        var second = activity.begin();
        try {
            first.close();
            first.close();
            assertEquals(409, assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> "still busy")).getCode());
        } finally {
            first.close();
            second.close();
        }
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    @Test
    void queuedTaskRejectionReleasesItsAdmission() {
        var activity = new ExecutionActivity(Duration.ZERO);
        Runnable task = activity.decorate(() -> fail("Rejected task must not run"));
        assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> "queued"));
        assertThrows(RejectedExecutionException.class, () -> activity.rejected(task));
        assertThrows(RejectedExecutionException.class, () -> activity.rejected(task));
        assertEquals("available", activity.changeWhenIdle(() -> "available"));
    }

    private static void awaitWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (thread.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            if (!thread.isAlive()) fail("Switch thread exited before waiting");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertEquals(Thread.State.TIMED_WAITING, thread.getState(), "Switch must wait for the held permit");
    }
}
