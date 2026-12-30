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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 审批等待不得占用编排执行能力。
 *
 * <p>编排池为每个任务使用一个虚拟线程，阻塞在审批锁存器上的线程被 JVM 挂起，
 * 不占平台载体线程；准入许可在挂起期间临时让出，「等待审批」不占
 * 「排查进行中」的容量。
 *
 * <p>验收标准：
 * <ol>
 *   <li>审批挂起期间，orchestrator 能立刻执行新提交的任务；</li>
 *   <li>8 个并发排查全部挂起审批时，第 9 个普通请求不被 429；</li>
 *   <li>审批通过 / 拒绝 / 超时三条路径行为一致。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class ApprovalNonBlockingTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;

    private AgentController controller;
    private AppProperties.Agent props;
    /** 真实的虚拟线程执行器，行为与 SystemConfigService.orchestratorExecutor() 一致 */
    private TaskExecutor orchestrator;

    @BeforeEach
    void setUp() {
        props = new AppProperties.Agent();
        org.springframework.core.task.SimpleAsyncTaskExecutor executor =
            new org.springframework.core.task.SimpleAsyncTaskExecutor("test-orch-");
        executor.setVirtualThreads(true);
        orchestrator = executor;

        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
        lenient().when(hostService.require(any())).thenReturn(new com.aiops.host.Host());

        // runLoop 现在要求能解析出用户（否则 fail-closed），审批测试需要一个存在的账号
        com.aiops.user.SysUser user = new com.aiops.user.SysUser();
        user.setId(7L);
        user.setUsername("alice");
        user.setStatus(1);
        lenient().when(userRepo.findByUsername(anyString()))
            .thenReturn(java.util.Optional.of(user));

        lenient().when(sessions.toMessages(anyLong(), any()))
            .thenAnswer(inv -> new java.util.ArrayList<>(List.of(
                new AgentLoop.Msg("system", "s"), new AgentLoop.Msg("user", "q"))));
        // 工具上下文新增了 withSessionId 链式调用；mock 必须返回自身，否则 runLoop 拿到 null
        com.aiops.agent.tool.AgentTool.ToolContext toolCtx =
            mock(com.aiops.agent.tool.AgentTool.ToolContext.class);
        lenient().when(toolCtx.withSession(any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(toolCtx);
        lenient().when(sessions.contextFor(anyString(), any())).thenReturn(toolCtx);
        // runLoop 走的是带任务模式与审计来源的 5 参重载
        lenient().when(sessions.contextFor(anyString(), any(), any(), any(), any()))
            .thenReturn(toolCtx);
        lenient().doNothing().when(sessions).appendMessage(anyLong(), any(AgentLoop.Msg.class));
        lenient().doNothing().when(sessions).nameIfDefault(anyLong(), anyString());
        lenient().doNothing().when(sessions).appendMessages(anyLong(), any());
        lenient().doNothing().when(sessions).clearPending(anyLong());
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
        when(sessions.require(sessionId)).thenReturn(sessionOf(owner));
    }

    /**
     * 让被 mock 的 loop.run 在第 N 次工具调用时发出 ApprovalNeeded 事件并走
     * 真实的 ApprovalHandler 回调（即 controller 的 awaitApproval）。
     */
    private void loopStuckAtApproval(long sessionId, CountDownLatch approvalPending,
                                     CountDownLatch approvalRequested,
                                     AtomicReference<CountDownLatch> releaseApproval) {
        when(loop.run(any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                AgentLoop.ApprovalHandler approver = inv.getArgument(3);
                // 先发一个审批事件（publish 进 SSE history），再走审批回调
                @SuppressWarnings("unchecked")
                java.util.function.Consumer<AgentEvent> emit =
                    (java.util.function.Consumer<AgentEvent>) inv.getArgument(2);
                emit.accept(new AgentEvent.ApprovalNeeded(
                    "call-1", "exec_command", 1L, "host-1", "rm -rf /tmp/x",
                    "危险操作", "清理"));
                approvalRequested.countDown();
                boolean approved = approver.request("call-1", 1L, "host-1",
                    "rm -rf /tmp/x", "危险操作", "清理");
                approvalPending.countDown();
                if (!approved) {
                    return "用户拒绝了操作";
                }
                releaseApproval.get().await(10, TimeUnit.SECONDS);
                return "排查完毕";
            });
    }

    // ==================== 验收 ①：审批挂起期间编排能力不被占用 ====================

    @Test
    @DisplayName("单会话等审批时，orchestrator 能立刻执行新任务（阻塞不占载体线程）")
    @SuppressWarnings("unchecked")
    void orchestratorStaysResponsiveWhileApprovalPending() throws Exception {
        props.setMaxConcurrentRuns(2);
        CountDownLatch approvalPending = new CountDownLatch(1);
        CountDownLatch approvalRequested = new CountDownLatch(1);
        AtomicReference<CountDownLatch> releaseApproval = new AtomicReference<>(new CountDownLatch(1));
        loopStuckAtApproval(1L, approvalPending, approvalRequested, releaseApproval);

        stubAccess(1L, "alice");
        controller.chat(1L, new AgentController.ChatRequest("查一下", null), reqAs("alice"));

        assertTrue(approvalRequested.await(5, TimeUnit.SECONDS), "应到达审批点");
        assertTrue(awaitApprovalPending(controller, 1L, 5, TimeUnit.SECONDS),
            "应进入审批等待状态");

        // 验收 ①：审批还挂着，orchestrator 应能立刻跑一个新任务
        CountDownLatch probeStarted = new CountDownLatch(1);
        AtomicBoolean probeRanOnVirtualThread = new AtomicBoolean(false);
        orchestrator.execute(() -> {
            probeRanOnVirtualThread.set(Thread.currentThread().isVirtual());
            probeStarted.countDown();
        });
        assertTrue(probeStarted.await(2, TimeUnit.SECONDS),
            "审批挂起期间 orchestrator 必须能立刻执行新任务 —— "
                + "若审批等待还占着编排线程，这条会在 12 线程池耗尽时失败");
        assertTrue(probeRanOnVirtualThread.get(), "编排池任务应跑在虚拟线程上");

        // 收尾：放行
        stubAccess(1L, "alice");
        controller.approve(1L,
            new AgentController.ApproveRequest("call-1", true), reqAs("alice"));
    }

    // ==================== 验收 ②：8 个全挂审批，第 9 个不被 429 ====================

    @Test
    @DisplayName("8 个并发排查全部挂起审批时，第 9 个普通请求不被 429")
    @SuppressWarnings("unchecked")
    void ninthRequestAdmittedWhileEightAwaitApproval() throws Exception {
        props.setMaxConcurrentRuns(8);
        int n = 8;
        CountDownLatch allApprovalRequested = new CountDownLatch(n);
        AtomicReference<CountDownLatch> releaseApproval =
            new AtomicReference<>(new CountDownLatch(1));

        for (long sid = 1; sid <= n; sid++) {
            stubAccess(sid, "u" + sid);
        }
        when(loop.run(any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                AgentLoop.ApprovalHandler approver = inv.getArgument(3);
                @SuppressWarnings("unchecked")
                java.util.function.Consumer<AgentEvent> emit =
                    (java.util.function.Consumer<AgentEvent>) inv.getArgument(2);
                emit.accept(new AgentEvent.ApprovalNeeded(
                    "call-x", "exec_command", 1L, "host-1", "rm -rf /tmp/x",
                    "危险操作", "清理"));
                allApprovalRequested.countDown();
                approver.request("call-x", 1L, "host-1", "rm -rf /tmp/x",
                    "危险操作", "清理");
                releaseApproval.get().await(10, TimeUnit.SECONDS);
                return "排查完毕";
            });

        for (long sid = 1; sid <= n; sid++) {
            controller.chat(sid, new AgentController.ChatRequest("查一下", null),
                reqAs("u" + sid));
        }
        assertTrue(allApprovalRequested.await(5, TimeUnit.SECONDS));
        assertTrue(awaitAllApprovalPending(controller, n, 5, TimeUnit.SECONDS),
            "8 个排查应全部到达审批等待点");

        // 验收 ②：第 9 个普通请求必须能被受理（挂起中的排查不占准入容量）
        stubAccess(99L, "user9");
        com.aiops.common.ApiResponse<java.util.Map<String, Object>> resp =
            controller.chat(99L, new AgentController.ChatRequest("我也查一下", null),
                reqAs("user9"));
        assertEquals(0, resp.getCode(),
            "8 个等审批的排查不应占住准入容量 —— 第 9 个请求不该 429");
        assertEquals(Boolean.FALSE, resp.getData().get("queued"));

        // 收尾：放行全部
        releaseApproval.get().countDown();
    }

    // ==================== 验收 ③：通过 / 拒绝 / 超时三条路径行为一致 ====================

    @Test
    @DisplayName("审批通过：回调返回 true，循环继续执行")
    @SuppressWarnings("unchecked")
    void approvedPath_returnsTrue() throws Exception {
        props.setMaxConcurrentRuns(1);
        AtomicBoolean approvedResult = new AtomicBoolean(false);
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch approvalRequested = new CountDownLatch(1);
        AtomicReference<CountDownLatch> releaseApproval = new AtomicReference<>(new CountDownLatch(1));
        stubAccess(1L, "alice");

        when(loop.run(any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                AgentLoop.ApprovalHandler approver = inv.getArgument(3);
                approvalRequested.countDown();
                approvedResult.set(approver.request("call-1", 1L, "h", "cmd", "r", "p"));
                releaseApproval.get().countDown();
                done.countDown();
                return "排查完毕";
            });

        controller.chat(1L, new AgentController.ChatRequest("查", null), reqAs("alice"));
        assertTrue(approvalRequested.await(5, TimeUnit.SECONDS));

        var resp = controller.approve(1L,
            new AgentController.ApproveRequest("call-1", true), reqAs("alice"));
        assertEquals(0, resp.getCode());

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertTrue(approvedResult.get(), "通过路径审批回调应返回 true");
    }

    @Test
    @DisplayName("审批拒绝：回调返回 false，循环收到拒绝语义")
    @SuppressWarnings("unchecked")
    void rejectedPath_returnsFalse() throws Exception {
        props.setMaxConcurrentRuns(1);
        AtomicBoolean approvedResult = new AtomicBoolean(true);
        AtomicReference<String> rejectionReason = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch approvalRequested = new CountDownLatch(1);
        stubAccess(1L, "alice");

        when(loop.run(any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                AgentLoop.ApprovalHandler approver = inv.getArgument(3);
                approvalRequested.countDown();
                approvedResult.set(approver.request("call-1", 1L, "h", "cmd", "r", "p"));
                rejectionReason.set(approver.rejectionReason());
                done.countDown();
                return "用户拒绝了操作";
            });

        controller.chat(1L, new AgentController.ChatRequest("查", null), reqAs("alice"));
        assertTrue(approvalRequested.await(5, TimeUnit.SECONDS));

        var request = new AgentController.ApproveRequest("call-1", false);
        request.setReason("只备份到已授权的应用目录");
        var resp = controller.approve(1L, request, reqAs("alice"));
        assertEquals(0, resp.getCode());

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertFalse(approvedResult.get(), "拒绝路径审批回调应返回 false");
        assertEquals("只备份到已授权的应用目录", rejectionReason.get());
    }

    @Test
    @DisplayName("审批超时：按拒绝处理，与现状一致（超时秒数已提成配置，默认仍 5 分钟）")
    @SuppressWarnings("unchecked")
    void timeoutPath_treatedAsRejected() throws Exception {
        props.setMaxConcurrentRuns(1);
        props.setApprovalTimeoutSeconds(1); // 测试用 1 秒超时；生产默认 300 秒不变
        AtomicBoolean timedOut = new AtomicBoolean();
        AtomicBoolean approvedResult = new AtomicBoolean(true);
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch approvalRequested = new CountDownLatch(1);
        stubAccess(1L, "alice");

        when(loop.run(any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                AgentLoop.ApprovalHandler approver = inv.getArgument(3);
                approvalRequested.countDown();
                approvedResult.set(approver.request("call-1", 1L, "h", "cmd", "r", "p"));
                timedOut.set(approver.timedOut());
                done.countDown();
                return "已停止";
            });

        controller.chat(1L, new AgentController.ChatRequest("查", null), reqAs("alice"));
        assertTrue(approvalRequested.await(5, TimeUnit.SECONDS));

        // 不调 approve，等超时 —— 应按拒绝处理（返回 false）
        assertTrue(done.await(10, TimeUnit.SECONDS), "审批应在超时后自动返回");
        assertTrue(timedOut.get());
        assertFalse(approvedResult.get(), "超时应按拒绝处理（返回 false），与现状一致");
    }

    // ==================== 挂起期间许可让出/归还的记账 ====================

    // ==================== helpers ====================

    private static boolean awaitApprovalPending(AgentController c, long sessionId,
                                                long timeout, TimeUnit unit)
        throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            if (approvalPendingOf(c, sessionId)) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    private static boolean awaitAllApprovalPending(AgentController c, int count,
                                                   long timeout, TimeUnit unit)
        throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            if (pendingsOf(c).size() >= count) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, Object> pendingsOf(AgentController c) {
        try {
            java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("pendings");
            f.setAccessible(true);
            return (java.util.Map<Long, Object>) f.get(c.runs());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean approvalPendingOf(AgentController c, long sessionId) {
        return pendingsOf(c).containsKey(sessionId);
    }
}
