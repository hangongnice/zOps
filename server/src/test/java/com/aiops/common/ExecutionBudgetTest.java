package com.aiops.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionBudgetTest {

    @Test
    void withoutBudgetNothingExpires() {
        assertFalse(ExecutionBudget.expired());
        assertDoesNotThrow(ExecutionBudget::check);
        assertEquals(Duration.ofSeconds(30), ExecutionBudget.limit(Duration.ofSeconds(30)));
    }

    @Test
    void expiresWhenLimitReachedAndClearsAfterClose() {
        long[] now = {0};
        try (var budget = new ExecutionBudget(10, () -> now[0])) {
            assertFalse(ExecutionBudget.expired());
            now[0] = Duration.ofSeconds(10).toNanos();
            assertTrue(ExecutionBudget.expired());
            assertThrows(BizException.class, ExecutionBudget::check);
        }
        assertFalse(ExecutionBudget.expired());
    }

    @Test
    void zeroSecondsMeansUnlimited() {
        long[] now = {0};
        try (var budget = new ExecutionBudget(0, () -> now[0])) {
            now[0] = Long.MAX_VALUE / 2;
            assertFalse(ExecutionBudget.expired());
            assertEquals(Duration.ofSeconds(30), ExecutionBudget.limit(Duration.ofSeconds(30)));
        }
    }

    @Test
    void limitShrinksTimeoutToRemainingBudget() {
        long[] now = {0};
        try (var budget = new ExecutionBudget(10, () -> now[0])) {
            assertEquals(Duration.ofSeconds(10), ExecutionBudget.limit(Duration.ofSeconds(30)));
            now[0] = Duration.ofSeconds(7).toNanos();
            assertEquals(Duration.ofSeconds(3), ExecutionBudget.limit(Duration.ofSeconds(30)));
            // 配置的超时本来就更短时，不能被拉长
            assertEquals(Duration.ofSeconds(2), ExecutionBudget.limit(Duration.ofSeconds(2)));
        }
    }

    @Test
    void nestedBudgetRestoresOuterOnClose() {
        long[] outerNow = {0};
        long[] innerNow = {0};
        try (var outer = new ExecutionBudget(100, () -> outerNow[0])) {
            try (var inner = new ExecutionBudget(1, () -> innerNow[0])) {
                innerNow[0] = Duration.ofSeconds(2).toNanos();
                assertTrue(ExecutionBudget.expired());
            }
            // 内层关闭后回到外层预算，外层没到点就不该算过期
            assertFalse(ExecutionBudget.expired());
        }
        assertFalse(ExecutionBudget.expired());
    }

    @Test
    void inheritedBudgetKeepsParentDeadlineAndRestoresWorkerContext() {
        AtomicLong now = new AtomicLong();
        try (var parent = new ExecutionBudget(10, now::get)) {
            ExecutionBudget snapshot = ExecutionBudget.capture();
            var expiry = ExecutionBudget.expirySignal();
            CompletableFuture.runAsync(() -> {
                // 模拟线程池原有上下文：继承结束后必须恢复它。
                try (var previous = new ExecutionBudget(100, () -> 0L)) {
                    try (var inherited = ExecutionBudget.inherit(snapshot)) {
                        assertEquals(Duration.ofSeconds(10),
                            ExecutionBudget.limit(Duration.ofSeconds(60)));
                        now.set(Duration.ofSeconds(10).toNanos());
                        assertTrue(ExecutionBudget.expired());
                        assertTrue(expiry.getAsBoolean());
                        assertThrows(BizException.class, ExecutionBudget::check);
                    }
                    assertFalse(ExecutionBudget.expired());
                    assertEquals(Duration.ofSeconds(60),
                        ExecutionBudget.limit(Duration.ofSeconds(60)));
                }
                assertFalse(ExecutionBudget.expired());
            }).join();
            assertTrue(ExecutionBudget.expired());
        }
        assertFalse(ExecutionBudget.expired());
    }

    @Test
    void absentBudgetExpirySignalIsSafeInOtherThreads() {
        var expiry = ExecutionBudget.expirySignal();
        assertFalse(CompletableFuture.supplyAsync(expiry::getAsBoolean).join());
    }
}
