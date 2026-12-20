package com.aiops.metric;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aiops.metric.HostPollScheduler.Outcome;
import static org.junit.jupiter.api.Assertions.*;

class HostPollSchedulerTest {
    @Test
    void overdueHostsRunBeforeARepeatAndNewIntervalTakesEffectWithoutRestart() throws Exception {
        var attempts = new ConcurrentHashMap<Long, Instant>();
        var order = new CopyOnWriteArrayList<Long>();
        var firstRound = new CountDownLatch(2);
        var again = new CountDownLatch(1);
        var workers = HostPollScheduler.workers("test", 1);
        try (var scheduler = new HostPollScheduler("test", workers, attempts, (id, interval) -> {
            attempts.put(id, Instant.now());
            order.add(id);
            if (order.size() > 2) again.countDown();
            firstRound.countDown();
            return Outcome.SUCCESS;
        })) {
            scheduler.refresh(Map.of(1L, 60_000L, 2L, 60_000L), 0);
            assertTrue(firstRound.await(3, TimeUnit.SECONDS));
            assertEquals(List.of(1L, 2L), order);
            var first = attempts.get(1L);
            scheduler.refresh(Map.of(1L, 80L), 0);
            assertTrue(again.await(3, TimeUnit.SECONDS));
            assertFalse(attempts.get(1L).isBefore(first.plusMillis(80)));
            assertEquals(1L, order.get(2));
            scheduler.refresh(Map.of(), 0);
        }
        assertTrue(workers.isTerminated());
    }

    @Test
    void failedLookupWithOldAttemptDoesNotSpinOrBlockOtherHosts() throws Exception {
        var attempts = new ConcurrentHashMap<Long, Instant>();
        attempts.put(1L, Instant.now().minusSeconds(1000));
        var errors = new AtomicInteger();
        var served = new CountDownLatch(1);
        try (var scheduler = new HostPollScheduler("test", HostPollScheduler.workers("test", 1),
                attempts, (id, interval) -> {
            if (id == 1L) {
                errors.incrementAndGet();
                return Outcome.FAILED;
            }
            attempts.put(id, Instant.now());
            served.countDown();
            return Outcome.SUCCESS;
        })) {
            var periods = Map.of(1L, 60_000L, 2L, 60_000L);
            scheduler.refresh(periods, 0);
            assertTrue(served.await(2, TimeUnit.SECONDS));
            scheduler.refresh(periods, 0);
            assertEquals(1, errors.get());
        }
    }
}
