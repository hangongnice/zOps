package com.aiops.ssh;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 只读 SSH 准入的所有权与并发边界。
 *
 * <p>重点不是「能拿到锁」，而是「释放只释放自己那一次」：
 * 旧实现用一个共享 AtomicBoolean 再 remove(host)，旧调用释放时可能把
 * 新调用从 Map 里移除，第三个调用就会与第二个并发进入同一主机。
 */
class SshReadGateTest {

    @Test
    void backgroundCannotTakeInteractiveSlotsAndWorkersFitTheSharedBudget() {
        var gate = new SshReadGate(8, 0, 2, 56, 12);
        assertEquals(6, gate.metricParallelism() + gate.probeParallelism());
        assertTrue(gate.probeParallelism() >= 1);
        var held = new java.util.ArrayList<SshReadGate.Permit>();
        try {
            for (long id = 1; id <= 6; id++) {
                var permit = gate.tryAcquire(id);
                assertNotNull(permit);
                held.add(permit);
            }
            assertNull(gate.tryAcquire(7L));
            held.add(gate.acquire(7L));
            held.add(gate.acquire(8L));
            assertThrows(BizException.class, () -> gate.acquire(9L));
        } finally {
            held.forEach(SshReadGate.Permit::close);
        }
        try (var again = gate.tryAcquire(7L)) { assertNotNull(again); }
    }

    @Test
    void globalSaturationReturns429AndReleasesOnClose() {
        SshReadGate gate = new SshReadGate(1);
        SshReadGate.Permit first = gate.acquire(1L);
        try {
            BizException e = assertThrows(BizException.class, () -> gate.acquire(2L));
            assertEquals429(e);
            assertNull(gate.tryAcquire(2L));
        } finally {
            first.close();
        }
        try (SshReadGate.Permit again = gate.acquire(2L)) {
            assertNotNull(again);
        }
    }

    @Test
    void sameHostIsSingleFlight() {
        SshReadGate gate = new SshReadGate(8);
        SshReadGate.Permit first = gate.acquire(7L);
        try {
            assertEquals429(assertThrows(BizException.class, () -> gate.acquire(7L)));
            assertNull(gate.tryAcquire(7L));
        } finally {
            first.close();
        }
        SshReadGate.Permit next = gate.tryAcquire(7L);
        assertNotNull(next);
        next.close();
    }

    @ParameterizedTest
    @ValueSource(longs = {9L, 128L, 4294967297L, Long.MAX_VALUE})
    void staleReleaseCannotFreeTheNextOwner(long hostId) {
        SshReadGate gate = new SshReadGate(8);
        SshReadGate.Permit old = gate.acquire(hostId);
        old.close();
        SshReadGate.Permit current = gate.tryAcquire(hostId);
        assertNotNull(current);
        try {
            // 幂等释放旧 permit：不能影响当前持有者。
            old.close();
            assertNull(gate.tryAcquire(hostId));
        } finally {
            current.close();
        }
        SshReadGate.Permit after = gate.tryAcquire(hostId);
        assertNotNull(after);
        after.close();
    }

    @Test
    void concurrentSameHostNeverOverlaps() throws Exception {
        SshReadGate gate = new SshReadGate(16);
        AtomicInteger active = new AtomicInteger();
        AtomicBoolean overlapped = new AtomicBoolean();
        CountDownLatch start = new CountDownLatch(1);
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200);
                while (System.nanoTime() < until) {
                    SshReadGate.Permit permit = gate.tryAcquire(42L);
                    if (permit == null) {
                        Thread.yield();
                        continue;
                    }
                    try {
                        if (active.incrementAndGet() != 1) {
                            overlapped.set(true);
                        }
                        Thread.yield();
                    } finally {
                        active.decrementAndGet();
                        permit.close();
                    }
                }
            }, "gate-race-" + i);
            threads[i].start();
        }
        start.countDown();
        for (Thread t : threads) {
            t.join();
        }
        assertFalse(overlapped.get(), "同一主机出现了并发读取，说明释放路径存在 ABA 竞态");
        // 全部释放后应能重新拿到，确认没有 token 泄漏。
        SshReadGate.Permit finalPermit = gate.tryAcquire(42L);
        assertNotNull(finalPermit);
        finalPermit.close();
        assertTrue(active.get() == 0);
    }

    private static void assertEquals429(BizException e) {
        assertTrue(e.getCode() == 429, "满载应返回 429，实际 " + e.getCode());
    }

    /**
     * 后台每 10 秒采集一次，用户点页面时不该被立刻弹「正在执行另一项读取任务」：
     * 同主机被占用时最多等 read-wait-ms，前一个释放后应当拿到而不是报错。
     */
    @Test
    void waitsForBusyHostInsteadOfFailingImmediately() throws Exception {
        SshReadGate gate = new SshReadGate(4, 3000);
        SshReadGate.Permit first = gate.acquire(7L);
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            first.close();
        });
        releaser.start();
        try (SshReadGate.Permit second = gate.acquire(7L)) {
            assertNotNull(second);
        }
        releaser.join();
    }
}
