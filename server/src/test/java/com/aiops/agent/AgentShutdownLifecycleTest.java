package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.TaskExecutor;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 停机时序：持有 SSE 时，Tomcat 的优雅关闭会先等待，{@code @PreDestroy} 可能晚 45 秒。
 * 必须在 {@code ContextClosedEvent} 阶段就取消运行并关闭 SSE，且早于生命周期 stop。
 */
class AgentShutdownLifecycleTest {

    private final AppProperties.Agent props = new AppProperties.Agent();

    private AgentStreamService streams() {
        return new AgentStreamService(props);
    }

    private AgentRunService runs(AgentStreamService streams) {
        return new AgentRunService(mock(AgentLoop.class), mock(AgentSessionService.class),
            mock(TaskExecutor.class), props, mock(UserRepositories.UserRepo.class),
            mock(HostService.class), null, null, null, streams);
    }

    @Test
    void contextCloseCancelsRunsAndClosesStreamsBeforeLifecycleWait() {
        AgentStreamService streams = streams();
        AgentRunService runs = runs(streams);
        long sessionId = 11L;
        AtomicBoolean cancel = new AtomicBoolean(false);
        cancelsOf(runs).put(sessionId, cancel);
        streams.connect(sessionId);

        AtomicBoolean cancelledAtStop = new AtomicBoolean(false);
        AtomicBoolean streamsClosedAtStop = new AtomicBoolean(false);
        AtomicBoolean running = new AtomicBoolean(false);

        // 模拟 Tomcat 的优雅关闭阶段：它执行时，运行与 SSE 必须已经清理完毕。
        SmartLifecycle gracefulProbe = new SmartLifecycle() {
            @Override
            public void start() {
                running.set(true);
            }

            @Override
            public void stop() {
                cancelledAtStop.set(cancel.get());
                streamsClosedAtStop.set(streamsOf(streams).isEmpty());
                running.set(false);
            }

            @Override
            public void stop(Runnable callback) {
                stop();
                callback.run();
            }

            @Override
            public boolean isRunning() {
                return running.get();
            }
        };

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(KubeMaterialSessions.class, () -> mock(KubeMaterialSessions.class));
            ctx.registerBean(AgentStreamService.class, () -> streams);
            ctx.registerBean(AgentRunService.class, () -> runs);
            ctx.registerBean("gracefulProbe", SmartLifecycle.class, () -> gracefulProbe);
            ctx.refresh();

            ctx.close();
        }

        assertTrue(cancel.get(), "ContextClosedEvent 必须立即置取消标志，不能等 @PreDestroy");
        assertTrue(cancelledAtStop.get(), "取消必须发生在 Tomcat 优雅等待之前");
        assertTrue(streamsClosedAtStop.get(), "SSE 必须在 Tomcat 优雅等待之前关闭");
        assertTrue(streamsOf(streams).isEmpty(), "停机后不应残留 SSE 会话");
        assertTrue(runs.isStopping(), "停机标志应保留");
        BizException closed = assertThrows(BizException.class, () -> streams.connect(12L));
        assertEquals(503, closed.getCode(), "停机开始后不能再接受新的 SSE 连接");
        assertTrue(streamsOf(streams).isEmpty());
    }

    @Test
    void shutdownIsIdempotentWithPreDestroy() {
        AgentStreamService streams = streams();
        AgentRunService runs = runs(streams);
        runs.onContextClosed();
        runs.onShutdown();
        runs.onShutdown();
        assertTrue(streamsOf(streams).isEmpty());
    }

    @Test
    void newChatIsRejectedOnceShutdownStarted() {
        AgentStreamService streams = streams();
        AgentRunService runs = runs(streams);
        runs.onContextClosed();

        BizException e = assertThrows(BizException.class, () -> runs.chat(
            new AgentRunService.ChatInput(1L, "alice", new AgentSession(), null, null,
                "还在吗", null, null, null, null)));
        assertEquals(503, e.getCode());
    }

    @Test
    void pendingApprovalIsWokenByShutdown() throws Exception {
        AgentStreamService streams = streams();
        AgentRunService runs = runs(streams);
        var pending = new AgentRunService.PendingApproval("test-call", Map.of("callId", "test-call"));
        @SuppressWarnings("unchecked")
        Map<Long, Object> pendings = (Map<Long, Object>) field(runs, "pendings");
        pendings.put(3L, pending);

        runs.onContextClosed();

        assertEquals(AgentRunService.ApprovalOutcome.CANCELLED, pending.resolution.join().outcome());
    }

    @Test
    void registerAfterShutdownCleansUpRaceRebuiltStream() {
        AgentStreamService streams = streams();
        streams.closeAll();

        BizException e = assertThrows(BizException.class, () -> streams.register(1L, 1000L));
        assertEquals(503, e.getCode());
        assertTrue(streamsOf(streams).isEmpty(), "锁内复核后重建的空壳必须被摘掉");
    }

    @Test
    void closeAllAndBlockedRegisterDoNotLeaveStreamEntry() throws Exception {
        AgentStreamService streams = streams();
        streams.connect(1L);
        AgentStreamService.Stream held =
            (AgentStreamService.Stream) streamsOf(streams).get(1L);
        held.replayLock.lock(); // 模拟 connect 已通过入口检查、正卡在 replayLock

        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
            new java.util.concurrent.atomic.AtomicReference<>();
        Thread blocked = new Thread(() -> {
            try {
                streams.register(1L, 1000L);
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "blocked-connect");
        blocked.start();
        Thread.sleep(50);

        // 主线程已持有 S 的锁：closeAll 可重入完成清理，保证停机先发生
        streams.closeAll();
        held.replayLock.unlock();
        blocked.join(2000);

        assertTrue(failure.get() instanceof BizException, "竞态中的 connect 必须被 503 拒绝");
        assertEquals(503, ((BizException) failure.get()).getCode());
        assertTrue(streamsOf(streams).isEmpty(), "停机后不能残留任何 Stream 条目");
    }

    @Test
    void closeAllCompletesEveryRegisteredEmitter() {
        AgentStreamService streams = streams();
        java.util.List<org.springframework.web.servlet.mvc.method.annotation.SseEmitter> ems =
            new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ems.add(streams.connect(9L));
        }

        streams.closeAll();

        // SseEmitter 被 complete 之后 send 会直接拒绝（"has already completed"）。
        // 这里断言的是「连接真的被关掉」，而不只是「map 里没有条目了」——
        // 后者在 emitter 被遗漏时同样成立。
        for (var em : ems) {
            assertThrows(IllegalStateException.class,
                () -> em.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter
                    .event().data("probe")),
                "停机后每个已注册连接都必须被 complete");
        }
    }

    @Test
    void publishTransientDoesNotTouchEventTable() {
        AgentStreamService streams = streams();
        SessionEventService events = mock(SessionEventService.class);
        streams.setSessionEvents(events);
        AgentEvent event = new AgentEvent.Failed("停机");

        streams.publishTransient(5L, event);
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never())
            .capture(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        streams.publish(5L, event);
        org.mockito.Mockito.verify(events).capture(
            org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.same(event));
    }

    @Test
    void runLoopEntryRechecksStoppingAndSetsCancel() throws Exception {
        AgentLoop loop = mock(AgentLoop.class);
        AgentStreamService streams = streams();
        AgentRunService runs = new AgentRunService(loop, mock(AgentSessionService.class),
            mock(TaskExecutor.class), props, mock(UserRepositories.UserRepo.class),
            mock(HostService.class), null, null, null, streams);
        runs.onContextClosed();

        var method = AgentRunService.class.getDeclaredMethod("runLoop",
            Long.class, String.class, Long.class, java.util.Set.class, String.class,
            AtomicBoolean.class, String.class, java.util.List.class,
            AgentLoop.ApprovalHandler.class, String.class, String.class);
        method.setAccessible(true);
        AtomicBoolean cancel = new AtomicBoolean(false);

        method.invoke(runs, 7L, "alice", 1L, null, "查一下", cancel,
            "SOLO", null, (AgentLoop.ApprovalHandler) (a, b, c, d, e, f) -> false,
            "AGENT", null);

        assertTrue(cancel.get(), "停机后进入 runLoop 必须立即置位取消");
        org.mockito.Mockito.verifyNoInteractions(loop);
    }

    @Test
    void concurrentConnectAndCloseLeaveNoStreamEntries() throws Exception {
        for (int i = 0; i < 50; i++) {
            AgentStreamService streams = streams();
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            Thread connect = new Thread(() -> {
                try {
                    start.await();
                    streams.connect(1L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException ignored) {
                    // 停机时被 503 拒绝是预期结果
                }
            });
            Thread shutdown = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                streams.closeAll();
            });
            connect.start();
            shutdown.start();
            start.countDown();
            connect.join(2000);
            shutdown.join(2000);
            assertTrue(streamsOf(streams).isEmpty(), "并发 connect/closeAll 后不能残留 Stream");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, AtomicBoolean> cancelsOf(AgentRunService runs) {
        return (Map<Long, AtomicBoolean>) field(runs, "cancels");
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Object> streamsOf(AgentStreamService streams) {
        return (Map<Long, Object>) field(streams, "streams");
    }

    private static Object field(Object target, String name) {
        try {
            var f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
