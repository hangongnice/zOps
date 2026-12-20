package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SSE 空壳清理与建流注册的互斥。
 *
 * <p>真 bug：建流要「computeIfAbsent → 补发整段历史 → 最后才 add emitter」，
 * 这个窗口里 emitters 是空的。心跳的清理恰好在此时把条目删出 map，emitter 就挂在
 * 孤儿对象上 —— 之后 publish 的 computeIfAbsent 会新建一条 Stream，这个连接
 * 永远收不到事件、收不到 ReplayEnd、收不到收尾信号，界面卡在「处理中」直到超时。
 * 触发条件是 streams 条目数超过 200（长期运行必然发生）。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerStreamCleanupTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock org.springframework.core.task.TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;
    @Mock DeployGrantService deployGrants;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        com.aiops.config.AppProperties.Agent props = new com.aiops.config.AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
    }

    private static final Class<?> STREAM_CLASS;
    static {
        try {
            STREAM_CLASS = Class.forName("com.aiops.agent.AgentStreamService$Stream");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<Long, Object> streamsMap() throws Exception {
        Field f = AgentStreamService.class.getDeclaredField("streams");
        f.setAccessible(true);
        return (Map<Long, Object>) f.get(controller.streamService());
    }

    private Object newStream() throws Exception {
        var ctor = STREAM_CLASS.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private ReentrantLock replayLockOf(Object stream) throws Exception {
        Field f = STREAM_CLASS.getDeclaredField("replayLock");
        f.setAccessible(true);
        return (ReentrantLock) f.get(stream);
    }

    @SuppressWarnings("unchecked")
    private void addEmitter(Object stream) throws Exception {
        Field f = STREAM_CLASS.getDeclaredField("emitters");
        f.setAccessible(true);
        ((java.util.Collection<Object>) f.get(stream))
            .add(new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(0L));
    }

    @ParameterizedTest
    @ValueSource(longs = {1L, 128L, 4294967297L, Long.MAX_VALUE})
    @DisplayName("正在注册（持着锁、还没挂 emitter）的条目不能被清理删掉")
    void cleanupKeepsEntryWhileRegistrationHoldsLock(long sessionId) throws Exception {
        Map<Long, Object> streams = streamsMap();
        Object registering = newStream();
        streams.put(sessionId, registering);

        ReentrantLock lock = replayLockOf(registering);
        // 必须由另一条线程持锁：ReentrantLock 同线程是可重入的，
        // 本线程去 tryLock 一定成功，测不出并发语义。
        java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread registeringThread = new Thread(() -> {
            lock.lock(); // 模拟建流线程：已拿到锁，正在补发历史，emitter 还没加进去
            try {
                held.countDown();
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        });
        registeringThread.start();
        assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS), "建流线程没拿到锁");

        try {
            controller.cleanupEmptyStreams();
            assertTrue(streams.containsKey(sessionId),
                "注册进行中的条目被清掉了：emitter 会挂在孤儿对象上，永远收不到事件");
        } finally {
            release.countDown();
            registeringThread.join(5000);
        }

        // 注册结束后（空壳确实没人订阅）应当被正常清掉，不能让 map 无限增长
        controller.cleanupEmptyStreams();
        assertFalse(streams.containsKey(sessionId), "锁释放后空壳应当被清理");
    }

    @Test
    @DisplayName("没有订阅者的空壳正常清理")
    void cleanupRemovesIdleShells() throws Exception {
        Map<Long, Object> streams = streamsMap();
        streams.put(1L, newStream());
        streams.put(2L, newStream());
        streams.put(3L, newStream());

        controller.cleanupEmptyStreams();

        assertTrue(streams.isEmpty(), "空壳应当全部清掉");
    }

    @Test
    @DisplayName("有订阅者的条目不能被清理")
    void cleanupKeepsEntriesWithEmitters() throws Exception {
        Map<Long, Object> streams = streamsMap();
        Object live = newStream();
        addEmitter(live);
        streams.put(7L, live);

        controller.cleanupEmptyStreams();

        assertTrue(streams.containsKey(7L), "有订阅者的条目被误删了");
    }

    // ==================== 失败请求不能清别人的收件箱 ====================

    @Test
    @DisplayName("本次请求失败时，不能清掉别人正在跑的那一轮的收件箱")
    void failedRequestDoesNotClearAnotherRunsInbox() throws Exception {
        SysUser u = new SysUser();
        u.setId(7L);
        u.setUsername("alice");
        u.setRole(SysUser.ROLE_USER);
        lenient().when(userRepo.findByUsername("alice")).thenReturn(Optional.of(u));

        AgentSession s = new AgentSession();
        s.setId(9L);
        s.setCreatedBy("alice");
        when(sessions.require(9L)).thenReturn(s);
        // 主机不属于 alice：归属校验直接拒，chat() 抛异常
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(any(), eq("alice"));

        // 预置：会话 9 已经有人在跑（A 的 cancel 标志），其收件箱里排着补充消息
        Field cf = AgentRunService.class.getDeclaredField("cancels");
        cf.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Long, AtomicBoolean> cancels = (Map<Long, AtomicBoolean>) cf.get(controller.runs());
        AtomicBoolean flagA = new AtomicBoolean(false);
        cancels.put(9L, flagA);

        AgentController.ChatRequest req = new AgentController.ChatRequest("顺便看看内存", null);
        req.setHostId(1L);

        assertThrows(BizException.class, () -> controller.chat(9L, req, requestAs("alice")));

        verify(sessions, never()).clearPending(9L);
        assertTrue(cancels.get(9L) == flagA, "别人那一轮的占位标志不能被删");
    }

    private org.springframework.mock.web.MockHttpServletRequest requestAs(String username) {
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    /** 供上面用例解释「为什么只断言这几个」：sessions 的其余调用不参与判定。 */
    @SuppressWarnings("unused")
    private List<String> unused() {
        return List.of();
    }
}
