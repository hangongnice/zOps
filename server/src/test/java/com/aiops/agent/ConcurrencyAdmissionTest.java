package com.aiops.agent;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.config.AppProperties;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 多人同时使用时的并发准入。
 *
 * <p>编排线程池容量有限，而单次排查可能持续较长时间。若超过容量的请求
 * 静默排队，接口已返回「已接受」，但用户要一直等待，SSE 连接可能先超时。
 *
 * <p>因此超过容量时直接返回「已满，请稍后」，而不是让请求无声排队。
 */
@ExtendWith(MockitoExtension.class)
class ConcurrencyAdmissionTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;

    private AgentController controller;
    private AppProperties.Agent props;

    @BeforeEach
    void setUp() {
        props = new AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
        // 默认：编排池同步执行，任务提交后立刻跑完并释放名额。
        // 需要模拟"正在跑、还没结束"时，用 holdTasks() 换成不执行的版本。
        runTasksImmediately();
    }

    private void runTasksImmediately() {
        lenient().doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(orchestrator).execute(any(Runnable.class));
        lenient().when(sessions.toMessages(anyLong(), any()))
            .thenReturn(new java.util.ArrayList<>());
        lenient().when(sessions.contextFor(anyString(), any()))
            .thenReturn(mock(com.aiops.agent.tool.AgentTool.ToolContext.class));
        lenient().when(loop.run(any(), any(), any(), any(), any(), any()))
            .thenReturn("排查完毕");
    }

    /**
     * 换成"收下任务但不执行" —— 模拟排查还在跑、占着名额。
     * 真实环境里这就是线程池线程被长时间任务占住的样子。
     */
    private void holdTasks() {
        org.mockito.Mockito.reset(orchestrator);
        lenient().doAnswer(inv -> null).when(orchestrator).execute(any(Runnable.class));
    }

    private com.aiops.agent.tool.AgentTool.ToolContext mockToolContext() {
        return mock(com.aiops.agent.tool.AgentTool.ToolContext.class);
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private AgentSession sessionOf(String owner) {
        AgentSession s = new AgentSession();
        s.setTitle("排查");
        s.setCreatedBy(owner);
        s.setStatus(AgentSession.STATUS_ACTIVE);
        return s;
    }

    private void stubAccess(long sessionId, String owner) {
        // 所有用例中操作人都是会话所有者，requireAccess 会直接通过，
        // 根本不需要查管理员身份（管理员查询应由跨用户访问用例覆盖）
        when(sessions.require(sessionId)).thenReturn(sessionOf(owner));
        lenient().doNothing().when(sessions).appendMessage(anyLong(), any(AgentLoop.Msg.class));
        lenient().doNothing().when(sessions).nameIfDefault(anyLong(), anyString());
    }

    @Test
    @DisplayName("并发数达上限时当场拒绝，并给出可理解的说明（而不是静默排队）")
    void rejectsWhenConcurrencyLimitReached() {
        props.setMaxConcurrentRuns(2);
        holdTasks();   // 任务收下但不执行 = 排查还在跑，名额被占住

        // 先占满 2 个名额（两个不同会话，分别属于不同用户）
        for (int i = 1; i <= 2; i++) {
            long sid = 100L + i;
            stubAccess(sid, "user" + i);
            controller.chat(sid, new AgentController.ChatRequest("查一下", null),
                reqAs("user" + i));
        }

        // 第 3 个人来 —— 应当被明确拒绝
        long sid = 200L;
        stubAccess(sid, "user3");

        BizException e = assertThrows(BizException.class,
            () -> controller.chat(sid, new AgentController.ChatRequest("查一下", null),
                reqAs("user3")));

        assertEquals(429, e.getCode(), "容量不足应返回 429（服务忙），而不是 409 或 500");
        // 消息要说人话：告诉用户发生了什么、为什么、以及该怎么做
        assertTrue(e.getMessage().contains("排查"), "提示里应说明是排查任务满了，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("稍后"), "提示里应告诉用户该怎么做，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("被拒绝的会话不能被永久标记成「正在跑」——否则它之后永远发不出消息")
    void rejectedRequestDoesNotBlockThatSessionForever() {
        props.setMaxConcurrentRuns(1);
        holdTasks();

        // 占满唯一的名额
        stubAccess(1L, "alice");
        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));

        // bob 被拒
        stubAccess(2L, "bob");
        assertThrows(BizException.class,
            () -> controller.chat(2L, new AgentController.ChatRequest("查一下", null), reqAs("bob")));

        // 关键：名额释放后，bob 必须还能发起 ——
        //   如果被拒时没有把 cancels 里的名额还回去，bob 会被 409 顶掉，
        //   而这个会话再也没机会跑起来。
        // 模拟 alice 的排查跑完（finally 里 cancels.remove）
        org.mockito.ArgumentCaptor<Runnable> captured =
            org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(orchestrator, times(1)).execute(captured.capture());
        runTasksImmediately();
        captured.getValue().run();

        // bob 再试：这次不该是 429（容量已空），而应该被正常受理
        stubAccess(2L, "bob");
        com.aiops.common.ApiResponse<java.util.Map<String, Object>> resp = controller.chat(2L, new AgentController.ChatRequest("再查一次", null),
            reqAs("bob"));
        assertEquals(0, resp.getCode(), "容量释放后 bob 应该能正常发起排查");
    }

    @Test
    @DisplayName("maxConcurrentRuns=0 表示不限制并发")
    void zeroMeansUnlimited() {
        props.setMaxConcurrentRuns(0);
        holdTasks();
        assertTrue(props.isConcurrencyUnlimited(), "0 应被识别为不限制");

        // 连开 10 个会话都不该被拒
        for (int i = 1; i <= 10; i++) {
            long sid = 300L + i;
            stubAccess(sid, "u" + i);
            com.aiops.common.ApiResponse<java.util.Map<String, Object>> resp =
                controller.chat(sid, new AgentController.ChatRequest("查", null), reqAs("u" + i));
            assertEquals(0, resp.getCode(), "第 " + i + " 个请求不该被拒");
        }
    }

    @Test
    @DisplayName("跑中的会话再发消息：不再 409，而是进收件箱排队（2026-10-15 改）")
    void messageToRunningSession_isQueued_notRejected() {
        props.setMaxConcurrentRuns(8);
        holdTasks();
        stubAccess(1L, "alice");

        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));

        // 同一会话再次发消息：受理并放入收件箱，由当前轮次在模型准备收尾时消费
        // （见 AgentLoop 的 inboxDrainer），而不是返回 409。
        com.aiops.common.ApiResponse<java.util.Map<String, Object>> resp = controller.chat(1L, new AgentController.ChatRequest("再查", null),
            reqAs("alice"));

        assertEquals(0, resp.getCode(), "跑中的会话再发消息应当被受理，而不是拒绝");
        assertEquals(Boolean.TRUE, resp.getData().get("queued"),
            "应答里要标明这是入队（前端据此显示「排队中」），区别于新开一轮");

        // 而且只应该提交过一个任务：入队不该再起一个 Agent 循环
        verify(orchestrator, times(1)).execute(any(Runnable.class));
    }

    @Test
    @DisplayName("线程池意外满载时也返回明确的 429，而不是裸露内部拒绝异常")
    void executorRejectionIsReportedAsCapacityLimit() {
        props.setMaxConcurrentRuns(0);
        stubAccess(1L, "alice");
        doThrow(new RejectedExecutionException("pool is full"))
            .when(orchestrator).execute(any(Runnable.class));

        BizException e = assertThrows(BizException.class,
            () -> controller.chat(1L, new AgentController.ChatRequest("查一下", null),
                reqAs("alice")));

        assertEquals(429, e.getCode(), "线程池满载应转成用户可理解的容量错误");
        assertTrue(e.getMessage().contains("繁忙"), "错误提示应说明系统繁忙，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("被拒绝的请求不会占用编排线程池")
    void rejectedRequestNeverReachesTheExecutor() {
        props.setMaxConcurrentRuns(1);
        holdTasks();
        stubAccess(1L, "alice");
        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));
        verify(orchestrator, times(1)).execute(any(Runnable.class));

        stubAccess(2L, "bob");
        assertThrows(BizException.class,
            () -> controller.chat(2L, new AgentController.ChatRequest("查一下", null),
                reqAs("bob")));

        // bob 被拒，就不该提交到线程池 —— 否则它会悄悄排在队列里，
        // 用户以为被拒了其实任务还在跑
        verify(orchestrator, times(1)).execute(any(Runnable.class));
    }

    // ==================== 基于 Semaphore 的并发提交用例 ====================

    @Test
    @DisplayName("多个请求真并发提交：超限的直接 429，实际受理数恰好等于上限")
    void concurrentSubmissionsNeverExceedLimit() throws Exception {
        props.setMaxConcurrentRuns(3);
        holdTasks();

        // 20 个线程同时抢 3 个名额；若用 cancels.size() 判断，
        // check 与 put 之间没有原子性，会短暂放进超过 3 个
        int total = 20;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<Boolean>> futures = new java.util.ArrayList<>();
        java.util.concurrent.ExecutorService pool =
            java.util.concurrent.Executors.newFixedThreadPool(total);
        try {
            for (int i = 1; i <= total; i++) {
                final long sid = 400L + i;
                final String user = "u" + i;
                stubAccess(sid, user);
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        controller.chat(sid, new AgentController.ChatRequest("查", null),
                            reqAs(user));
                        return true;
                    } catch (BizException e) {
                        assertEquals(429, e.getCode(), "超限应返回 429");
                        return false;
                    }
                }));
            }
            start.countDown();
            int admitted = 0;
            for (java.util.concurrent.Future<Boolean> f : futures) {
                if (f.get()) {
                    admitted++;
                }
            }
            assertEquals(3, admitted, "恰好受理上限个，不能超卖也不能少卖");
            verify(orchestrator, times(3)).execute(any(Runnable.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("任务跑完后许可归还：满载之后新请求又能提交成功")
    void permitIsReturnedAfterTaskFinishes() throws Exception {
        props.setMaxConcurrentRuns(1);
        holdTasks();
        stubAccess(1L, "alice");
        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));

        stubAccess(2L, "bob");
        assertThrows(BizException.class,
            () -> controller.chat(2L, new AgentController.ChatRequest("查一下", null),
                reqAs("bob")));

        // alice 的任务真正结束（finally 里的 release 执行）
        org.mockito.ArgumentCaptor<Runnable> captured =
            org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(orchestrator, times(1)).execute(captured.capture());
        runTasksImmediately();
        captured.getValue().run();

        // bob 现在能正常提交
        com.aiops.common.ApiResponse<java.util.Map<String, Object>> resp =
            controller.chat(2L, new AgentController.ChatRequest("再查", null), reqAs("bob"));
        assertEquals(0, resp.getCode(), "任务结束后许可应归还，新请求可再次提交");
    }

    @Test
    @DisplayName("排队入收件箱的请求不占准入许可，也不误放别人的许可")
    void queuedMessageDoesNotStealPermits() throws Exception {
        props.setMaxConcurrentRuns(1);
        holdTasks();

        // alice 占住唯一的名额
        stubAccess(1L, "alice");
        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));

        // bob 被拒（满载）
        stubAccess(2L, "bob");
        assertThrows(BizException.class,
            () -> controller.chat(2L, new AgentController.ChatRequest("查一下", null),
                reqAs("bob")));

        // alice 的会话排队入收件箱：不该占新许可……
        com.aiops.common.ApiResponse<java.util.Map<String, Object>> queued =
            controller.chat(1L, new AgentController.ChatRequest("再查", null), reqAs("alice"));
        assertEquals(Boolean.TRUE, queued.getData().get("queued"));

        // ……也不该把 alice 的许可释放掉——bob 仍应被 429
        BizException e = assertThrows(BizException.class,
            () -> controller.chat(2L, new AgentController.ChatRequest("再查", null),
                reqAs("bob")));
        assertEquals(429, e.getCode(), "入收件箱路径不能释放别人的许可");
    }
}
