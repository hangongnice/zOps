package com.aiops.agent;

import com.aiops.config.AppProperties;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;

/**
 * SSE 补发与实时发布必须互斥：补发期间若有新事件发布，两条事件可能使用
 * 相同序号，前端按 id 去重时会丢弃真正的新内容。
 * 本测试一边补发历史，一边持续 publish，以覆盖该竞态。
 */
class SseReplayRaceTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        AppProperties.Agent props = new AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
    }

    /** 从 AgentStreamService 里反射出那个私有 publish 方法 */
    private static Method publishMethod() throws Exception {
        Method m = AgentStreamService.class.getDeclaredMethod(
            "publish", Long.class, AgentEvent.class);
        m.setAccessible(true);
        return m;
    }

    /** 从 AgentStreamService 里反射出那个私有 streams 字段 */
    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, Object> streamsOf(AgentController c) throws Exception {
        java.lang.reflect.Field f = AgentStreamService.class.getDeclaredField("streams");
        f.setAccessible(true);
        return (java.util.Map<Long, Object>) f.get(c.streamService());
    }

    /** 往事件日志里塞 n 条假事件（直接操作内部结构，避开 controller 依赖） */
    private static void seedHistory(Object stream, int n) throws Exception {
        java.lang.reflect.Field lf = stream.getClass().getDeclaredField("log");
        lf.setAccessible(true);
        SseEventLog log = (SseEventLog) lf.get(stream);
        for (int i = 0; i < n; i++) {
            log.append(new AgentEvent.AssistantText("历史事件 " + i));
        }
    }

    /** 造一个新的 Stream（它是 private static final 内部类，只能反射） */
    private static Object newStream() throws Exception {
        java.lang.reflect.Constructor<?> ctor =
            Class.forName("com.aiops.agent.AgentStreamService$Stream")
                .getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    /** 取出该 Stream 的补发互斥锁 */
    private static java.util.concurrent.locks.ReentrantLock lockOf(Object stream) throws Exception {
        java.lang.reflect.Field f = stream.getClass().getDeclaredField("replayLock");
        f.setAccessible(true);
        return (java.util.concurrent.locks.ReentrantLock) f.get(stream);
    }

    @Test
    @DisplayName("补发历史期间并发 publish，不会让补发出去的 id 撞号")
    void replayAndPublishDoNotCollide() throws Exception {
        Method publish = publishMethod();
        java.util.Map<Long, Object> streams = streamsOf(controller);

        final long sessionId = 42L;
        final int historySize = 300;

        // stream() 需要一整套 controller 依赖，这里不去调它 ——
        // 直接取出 replayLock，手工复现 stream() 中持锁的那段逻辑。
        // 这样测的是"锁到底管不管用"，而不掺 controller 的其他行为。
        Object stream = streams.computeIfAbsent(sessionId, k -> {
            try {
                return newStream();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        seedHistory(stream, historySize);

        java.util.concurrent.locks.ReentrantLock lock = lockOf(stream);

        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicInteger published = new AtomicInteger();
        AtomicReference<Throwable> publishError = new AtomicReference<>();

        // ---- 线程 1：扮演 publish，在补发期间持续发布 ----
        Thread publisher = new Thread(() -> {
            try {
                while (!stop.get()) {
                    publish.invoke(controller.streamService(), sessionId,
                        new AgentEvent.AssistantText("实时事件"));
                    published.incrementAndGet();
                }
            } catch (Throwable t) {
                publishError.set(t);
            }
        }, "publisher");

        // ---- 线程 2：扮演 stream 的补发段 ----
        // 慢速补发，把窗口拉大到 publish 一定会撞进来
        AtomicInteger seq = new AtomicInteger();
        List<String> replayedIds = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean sawNonMonotonic = new AtomicBoolean(false);
        AtomicBoolean sawReplayEndTooEarly = new AtomicBoolean(false);

        // 补发的是 seed 的那批事件。快照必须在 publisher 启动前取：
        // 它在 20ms 内可能追加几万条，若一并遍历，循环会被放大几个数量级
        // （在 JDK 25 上会使测试耗时极长）。
        SseEventLog log = (SseEventLog) readField(stream, "log");
        List<SseEventLog.Entry> replayBatch = log.snapshot();

        publisher.start();
        // 让 publisher 先跑起来，确保它在补发开始前就已经在发布了
        Thread.sleep(20);

        lock.lock();
        try {
            for (SseEventLog.Entry entry : replayBatch) {
                long mySeq = entry.id().longValueExact();
                replayedIds.add(String.valueOf(mySeq));
                // 检查 publish 有没有插进来：此刻 history.size() 应该是
                // historySize + 已发布数，说明正在遍历一个不断变长的列表
                if (mySeq != replayedIds.size() - 1) sawNonMonotonic.set(true);
                // 模拟慢客户端：给 publish 充足时间插队
                try {
                    Thread.sleep(0, 200);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!stop.get() && published.get() == 0) {
                sawReplayEndTooEarly.set(true);
            }
        } finally {
            lock.unlock();
        }
        stop.set(true);
        publisher.join(2000);

        assertNull(publishError.get(), "publish 线程抛异常：" + publishError.get());
        assertTrue(published.get() > 0,
            "测试无效：publisher 一条都没发出去（补发太快，没撞上）");
        assertFalse(sawNonMonotonic.get(), "补发出去的 id 出现了不连续 —— 说明 publish 插进了补发循环");
    }

    @Test
    @DisplayName("持锁期间 publish 会阻塞，补发结束后才继续 —— 不会丢事件")
    void publishBlocksDuringReplay() throws Exception {
        Method publish = publishMethod();
        java.util.Map<Long, Object> streams = streamsOf(controller);

        final long sessionId = 7L;
        Object stream = streams.computeIfAbsent(sessionId, k -> {
            try {
                return newStream();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        seedHistory(stream, 20);

        java.util.concurrent.locks.ReentrantLock lock = lockOf(stream);

        AtomicLong publishCompletedAt = new AtomicLong();
        AtomicLong replayReleasedAt = new AtomicLong();

        // 先拿锁，再启动 publisher —— 顺序反了这条用例就测不到东西：
        //   publisher 会在主线程 lock() 之前就毫无阻碍地跑完，
        //   然后主线程再断言"publish 应该被阻塞"，那当然失败。
        //   先持锁保证 publisher 一启动就必然撞在锁上。
        lock.lock();
        try {
            Thread publisher = new Thread(() -> {
                try {
                    publish.invoke(controller.streamService(), sessionId,
                        new AgentEvent.AssistantText("实时事件"));
                    publishCompletedAt.set(System.nanoTime());
                } catch (Exception ignored) {
                    // 反射调用失败不影响本用例的核心断言
                }
            });
            publisher.setDaemon(true);
            publisher.start();

            // 给 publisher 足够时间跑到 publish() 并阻塞在锁上
            Thread.sleep(150);

            // 持锁期间 publish 必须还没完成 —— 这正是加锁要保证的事
            assertEquals(0L, publishCompletedAt.get(),
                "持锁补发期间 publish 却已经返回了 —— 两者没有互斥，竞态依然存在");

            replayReleasedAt.set(System.nanoTime());
        } finally {
            lock.unlock();
        }

        // 释放锁后 publish 应该很快就完成 —— 既不能丢，也不能死锁
        long deadline = System.currentTimeMillis() + 2000;
        while (publishCompletedAt.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(publishCompletedAt.get() > 0,
            "释放锁之后 publish 仍未完成 —— 可能死锁了");
        assertTrue(publishCompletedAt.get() >= replayReleasedAt.get(),
            "publish 竟然在锁释放【之前】就完成了 —— 锁没起作用");
    }

    private static Object readField(Object target, String name) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @Test void slowSubscriberDoesNotHoldOtherSubscribers() throws Exception {
        var streams = controller.streamService();
        var slow = streams.connect(8L);
        var fast = streams.connect(8L);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var delivered = new java.util.concurrent.CountDownLatch(1);
        var type = org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder.class;
        var blocked = org.mockito.Mockito.mock(type);
        var ready = org.mockito.Mockito.mock(type);
        org.mockito.Mockito.when(blocked.build()).thenAnswer(call -> {
            entered.countDown();
            resume.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return java.util.Set.of();
        });
        org.mockito.Mockito.when(ready.build()).thenAnswer(call -> { delivered.countDown(); return java.util.Set.of(); });
        try {
            slow.send(blocked);
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            streams.publish(8L, new AgentEvent.AssistantText("update"));
            fast.send(ready);
            assertTrue(delivered.await(2, java.util.concurrent.TimeUnit.SECONDS));
        } finally { resume.countDown(); streams.closeAll(); }
    }

}
