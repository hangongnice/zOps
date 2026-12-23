package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 用真实阻塞线程验证取消，不用“标志变true”冒充任务已退出。 */
class AgentRunCancellationTest {
    private final AgentSessionService sessions = mock(AgentSessionService.class);
    private final AgentStreamService streams = mock(AgentStreamService.class);
    private final AgentRunService runs = new AgentRunService(mock(AgentLoop.class), sessions,
        mock(TaskExecutor.class), new AppProperties.Agent(), mock(UserRepositories.UserRepo.class),
        mock(HostService.class), null, null, null, streams);

    @Test void gatewayFirstTurnCanStopBeforeFirstModelCall() {
        var owner = new com.aiops.user.SysUser();
        owner.setId(1L); owner.setUsername("alice"); owner.setStatus(1);
        var users = mock(UserRepositories.UserRepo.class);
        when(users.findByUsername("alice")).thenReturn(java.util.Optional.of(owner));
        var loop = mock(AgentLoop.class);
        var runner = new AgentRunService(loop, sessions, mock(TaskExecutor.class), new AppProperties.Agent(),
            users, mock(HostService.class), null, null, null, streams);
        var session = new AgentSession();
        session.setId(88L);
        when(sessions.create("alice", null, null, "first", TaskMode.DIAGNOSE, "SOLO")).thenReturn(session);
        var result = runner.runGatewayTurn(new AgentRunService.GatewayTurnRequest(
            "alice", null, null, null, TaskMode.DIAGNOSE, "first", "hello", List.of(), "", 120,
            null, null, id -> {
                assertTrue(runner.isRunning(id));
                runner.cancel(id);
            }));
        assertTrue(result.cancelled());
        assertFalse(runner.isRunning(88L));
        var invalid = runner.runGatewayTurn(new AgentRunService.GatewayTurnRequest(
            "alice", null, null, null, TaskMode.DIAGNOSE, "image", "photo", List.of(""), "", 120,
            null, null, id -> fail("无效图片不应启动会话")));
        assertTrue(invalid.answer().contains("图片内容为空"));
        verifyNoInteractions(loop);
    }

    @SuppressWarnings("unchecked")
    private <T> Map<Long, T> map(String name) throws Exception {
        var field = AgentRunService.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<Long, T>) field.get(runs);
    }

    @Test
    void cancelInterruptsBlockedRunnerAndRepeatedRequestIsIdempotent() throws Exception {
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        AtomicBoolean flag = new AtomicBoolean();
        map("cancels").put(9L, flag);
        Thread worker = Thread.ofVirtual().start(() -> {
            started.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException expected) { stopped.countDown(); }
        });
        map("activeRunners").put(9L, worker);
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            runs.cancel(9L);
            assertTrue(stopped.await(1, TimeUnit.SECONDS), "取消必须唤醒阻塞任务，不能等待步骤自然结束");
            assertTrue(flag.get());
            assertDoesNotThrow(() -> runs.cancel(9L));
            verifyNoInteractions(streams);
        } finally { worker.interrupt(); worker.join(1000); }
    }

    @Test
    void cancellingQueuedRunDoesNotRequireAnExistingWorker() throws Exception {
        AtomicBoolean flag = new AtomicBoolean();
        map("cancels").put(9L, flag);
        runs.cancel(9L);
        assertTrue(flag.get());
        assertEquals(404, assertThrows(BizException.class, () -> runs.cancel(10L)).getCode());
    }

    @Test
    void cancelRejectsAndWakesPendingApproval() throws Exception {
        map("cancels").put(9L, new AtomicBoolean());
        var pending = new AgentRunService.PendingApproval("test-call", Map.of("callId", "test-call"));
        map("pendings").put(9L, pending);
        assertEquals("test-call", runs.pendingApproval(9L).get("callId"));
        assertNull(runs.pendingApproval(10L));
        runs.cancel(9L);
        assertEquals(AgentRunService.ApprovalOutcome.CANCELLED, pending.resolution.join().outcome());
        assertNull(runs.pendingApproval(9L), "已取消的审批不能在重连后重新出现");
    }

    @Test
    void rejectionWinsAndAnEarlierApprovalCannotResolveTheNextCall() throws Exception {
        var service = spy(runs);
        var session = new AgentSession();
        session.setTaskMode(TaskMode.DEPLOY.wire());
        session.setCreatedBy("alice");
        when(sessions.require(9L)).thenReturn(session);
        var checkingAccount = new CountDownLatch(1);
        var resumeApproval = new CountDownLatch(1);
        doAnswer(inv -> {
            checkingAccount.countDown();
            assertTrue(resumeApproval.await(5, TimeUnit.SECONDS));
            return null;
        }).when(service).requireDeploymentAccount("alice");
        var firstPending = new CountDownLatch(1);
        var nextPending = new CountDownLatch(1);
        var handler = service.new RunApprovalHandler(9L, new AtomicBoolean(), new AtomicBoolean(),
            (sid, call, host, name, cmd, reason, purpose) -> {
                if ("first".equals(call)) firstPending.countDown();
                else nextPending.countDown();
            });
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            try {
                var first = pool.submit(() -> handler.request("first", 1L, "host", "df -h", "first", "inspect"));
                assertTrue(firstPending.await(5, TimeUnit.SECONDS));
                var delayed = pool.submit(() -> service.approve(9L, "first", true));
                assertTrue(checkingAccount.await(5, TimeUnit.SECONDS));
                service.approve(9L, "first", false, "明确拒绝");
                assertFalse(first.get(5, TimeUnit.SECONDS));
                assertEquals("明确拒绝", handler.rejectionReason());

                var next = pool.submit(() -> handler.request("next", 1L, "host", "df -h", "second", "inspect"));
                assertTrue(nextPending.await(5, TimeUnit.SECONDS));
                resumeApproval.countDown();
                delayed.get(5, TimeUnit.SECONDS);
                assertFalse(next.isDone());
                assertEquals("next", service.pendingApproval(9L).get("callId"));
                service.approve(9L, "next", true);
                assertTrue(next.get(5, TimeUnit.SECONDS));
            } finally {
                resumeApproval.countDown();
                service.onShutdown();
            }
        }
    }

    @Test
    void twoNodesCannotStartTheSameSessionAndOnlyTheActiveRunCanBeCancelled() throws Exception {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
            "db/migration/V118__distributed_coordination.sql")).execute(db);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
        var manager = new org.springframework.jdbc.support.JdbcTransactionManager(db);
        var worker = new AtomicReference<Thread>();
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var session = new AgentSession(); session.setTaskMode(TaskMode.DIAGNOSE.wire());
        when(sessions.require(9L)).thenAnswer(inv -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw new java.util.concurrent.CancellationException();
            }
            throw new AssertionError("unused");
        });
        when(sessions.drainPending(9L)).thenReturn(List.of());
        var a = new AgentRunService(mock(AgentLoop.class), sessions,
            task -> worker.set(Thread.ofVirtual().start(task)), new AppProperties.Agent(),
            mock(UserRepositories.UserRepo.class), mock(HostService.class), null, null, null, streams);
        var bExecutor = mock(TaskExecutor.class);
        var b = new AgentRunService(mock(AgentLoop.class), mock(AgentSessionService.class), bExecutor,
            new AppProperties.Agent(), mock(UserRepositories.UserRepo.class), mock(HostService.class), null, null, null, streams);
        a.setDistributedLeases(new com.aiops.config.DistributedLeaseService(jdbc, manager, "a"));
        var bLeases = new com.aiops.config.DistributedLeaseService(jdbc, manager, "b");
        b.setDistributedLeases(bLeases);
        var input = new AgentRunService.ChatInput(9L, "alice", session, null, null,
            "检查服务状态", null, null, null, null);
        try {
            assertEquals(404, assertThrows(BizException.class, () -> b.cancel(9L)).getCode());
            assertEquals(true, a.chat(input).get("accepted"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(b.isRunning(9L));
            assertEquals(409, assertThrows(BizException.class, () -> b.chat(input)).getCode());
            verifyNoInteractions(bExecutor);
            b.cancel(9L);
            a.pollDistributedRuns();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            worker.get().join(5000);
            assertFalse(worker.get().isAlive());
            assertFalse(b.isRunning(9L));
            assertEquals(404, assertThrows(BizException.class, () -> b.cancel(9L)).getCode());

            var next = bLeases.reserveWork("agent-session:9").orElseThrow();
            assertFalse(bLeases.shouldStopWork(next), "上一轮的取消信号不能取消下一轮");
            bLeases.releaseWork(next);
        } finally {
            if (worker.get() != null) worker.get().interrupt();
        }
    }

    @Test
    void completionEmitsCancelledAndReleasesItsOwnSlotEvenIfPushFails() throws Exception {
        var flag = new AtomicBoolean(true);
        var other = new AtomicBoolean();
        map("cancels").put(9L, flag); map("cancels").put(10L, other);
        when(sessions.drainPending(9L)).thenReturn(List.of());
        doThrow(new IllegalStateException("模拟断线")).when(streams)
            .publish(eq(9L), isA(AgentEvent.Cancelled.class));
        var finish = AgentRunService.class.getDeclaredMethod("finishRun", Long.class,
            AtomicBoolean.class, AtomicBoolean.class, long.class);
        finish.setAccessible(true);
        finish.invoke(runs, 9L, flag, new AtomicBoolean(false), 1L);
        assertFalse(map("cancels").containsKey(9L));
        assertSame(other, map("cancels").get(10L));
        verify(streams).publish(eq(9L), isA(AgentEvent.Cancelled.class));
        verify(streams).releaseHistory(9L, 1L);
    }
}
