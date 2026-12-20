package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.CommandAudit;
import com.aiops.config.PermissionMode;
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
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「同一个会话只能跑一轮排查」这条护栏，必须把巡检也算进去。
 *
 * <p>真 bug：巡检诊断自建了一个 cancel 标志，既没写进会话占位表也没持会话锁，
 * 于是巡检跑着的时候，用户在这条巡检会话里发言 —— 前端看侧栏显示「不在运行」，
 * chat 判定「没人在跑」，另起一轮 Agent 循环。两个循环并发往同一条会话写历史、
 * 交错推 SSE，模型下一轮拿到的是被对方中途改写的历史，用户点取消也停不掉巡检那一轮。
 *
 * <p>另一个真 bug：计划级授权批准后没有失效点，注释承诺的「会话结束或下一轮
 * 重新开始时失效」在代码里没有实现 —— 批准一次，该会话此后每一轮普通写操作
 * 都不再逐条确认。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerDutySlotTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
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

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private SysUser user(String name) {
        SysUser u = new SysUser();
        u.setId(7L);
        u.setUsername(name);
        u.setRole(SysUser.ROLE_USER);
        lenient().when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    private AgentSession session(long id, String owner, String taskMode) {
        AgentSession s = new AgentSession();
        s.setId(id);
        s.setCreatedBy(owner);
        s.setTaskMode(taskMode);
        return s;
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<Long, AtomicBoolean> cancelsMap() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("cancels");
        f.setAccessible(true);
        return (java.util.Map<Long, AtomicBoolean>) f.get(controller.runs());
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<Long, AtomicBoolean> planApprovalsMap() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("planApprovals");
        f.setAccessible(true);
        return (java.util.Map<Long, AtomicBoolean>) f.get(controller.runs());
    }

    // ==================== 巡检也要占住单跑位置 ====================

    @ParameterizedTest
    @ValueSource(longs = {9L, 128L, 4294967297L, Long.MAX_VALUE})
    @DisplayName("巡检诊断期间，同一会话的用户发言应排队而不是并发再开一轮")
    void dutyDiagnosis_occupiesSessionSlot(long sessionId) throws Exception {
        user("alice");
        AgentSession s = session(sessionId, "alice", "DIAGNOSE");
        when(sessions.create(anyString(), any(), anyString())).thenReturn(s);
        when(sessions.require(sessionId)).thenReturn(s);
        when(sessions.toMessages(eq(sessionId), any(), any())).thenReturn(List.of());
        when(sessions.contextFor(anyString(), any(), any(), any(), anyString()))
            .thenReturn(new com.aiops.agent.tool.AgentTool.ToolContext("alice", 1L));

        // 巡检这一轮卡在循环里，直到测试放行
        CountDownLatch inLoop = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(loop.run(any(), any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            inLoop.countDown();
            release.await(5, TimeUnit.SECONDS);
            return "巡检结论";
        });

        Thread duty = new Thread(() ->
            controller.runDutyDiagnosis("alice", 1L, "看看磁盘", "每日巡检"));
        duty.start();
        assertTrue(inLoop.await(5, TimeUnit.SECONDS), "巡检应该已经进入 Agent 循环");

        try {
            // 占位表里有这条会话 → 侧栏显示「进行中」，chat 会当作「已在跑」
            assertTrue(cancelsMap().containsKey(sessionId),
                "巡检没有占住会话位置，用户能在同一条会话里并发再开一轮");

            // 用户在这条巡检会话里发言：应进收件箱排队，而不是另起一轮
            AgentController.ChatRequest req = new AgentController.ChatRequest("顺便看看内存", null);
            req.setHostId(1L);
            var resp = controller.chat(sessionId, req, reqAs("alice"));

            assertEquals(Boolean.TRUE, resp.getData().get("queued"),
                "巡检在跑时用户的消息应排队，不该并发开第二轮");
            verify(sessions).enqueuePending(eq(sessionId), anyString());
            verify(loop, times(1)).run(any(), any(), any(), any(), any(), any(), any());
        } finally {
            release.countDown();
            duty.join(5000);
        }
    }

    @Test
    @DisplayName("巡检结束后要让出会话位置，否则这条会话再也起不了新任务")
    void dutyDiagnosis_releasesSessionSlot() throws Exception {
        user("alice");
        AgentSession s = session(9L, "alice", "DIAGNOSE");
        when(sessions.create(anyString(), any(), anyString())).thenReturn(s);
        when(sessions.require(9L)).thenReturn(s);
        when(sessions.toMessages(eq(9L), any(), any())).thenReturn(List.of());
        when(sessions.contextFor(anyString(), any(), any(), any(), anyString()))
            .thenReturn(new com.aiops.agent.tool.AgentTool.ToolContext("alice", 1L));
        when(loop.run(any(), any(), any(), any(), any(), any(), any())).thenReturn("巡检结论");

        controller.runDutyDiagnosis("alice", 1L, "看看磁盘", "每日巡检");

        verify(sessions).contextFor(eq("alice"), eq(1L), eq(java.util.Set.of(1L)), eq(TaskMode.DIAGNOSE),
            eq(com.aiops.audit.CommandAudit.SOURCE_INSPECT));
        assertFalse(cancelsMap().containsKey(9L),
            "巡检结束后必须让出位置，否则用户在这条会话里再也发不了消息");
    }

    // ==================== 计划级授权的失效点 ====================

    @ParameterizedTest
    @ValueSource(longs = {9L, 128L, 4294967297L, Long.MAX_VALUE})
    @DisplayName("计划授权下一轮重新开始时失效，要重新批准")
    void planApproval_expiresOnNextRound(long sessionId) throws Exception {
        // 管理员：部署模式天然可用，不必再桩部署授权
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("alice");
        admin.setRole(SysUser.ROLE_ADMIN);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(admin));
        AgentSession s = session(sessionId, "alice", "DEPLOY");
        when(sessions.require(sessionId)).thenReturn(s);
        when(sessions.toMessages(eq(sessionId), any(), any())).thenReturn(List.of());
        when(sessions.contextFor(anyString(), any(), any(), any(), anyString()))
            .thenReturn(new com.aiops.agent.tool.AgentTool.ToolContext(
                "alice", 1L, null, TaskMode.DEPLOY));
        when(loop.run(any(), any(), any(), any(), any(), any(), any())).thenReturn("干完了");

        // 编排器就地执行：Agent 循环必须真的跑起来，授权的失效点才在代码里生效
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(orchestrator).execute(any(Runnable.class));

        // 管理员已批准计划
        controller.approvePlan(sessionId, reqAs("alice"));
        assertTrue(planApprovalsMap().get(sessionId).get(), "批准后标志应为真");

        // 下一轮开始：授权必须失效
        controller.chat(sessionId, new AgentController.ChatRequest("继续装 nginx", null), reqAs("alice"));

        assertFalse(planApprovalsMap().get(sessionId).get(),
            "计划授权在下一轮重新开始时必须失效（否则一次批准就永久免确认）");
    }

    @Test
    @DisplayName("会话删除时计划授权一起回收")
    void planApproval_removedWithSession() throws Exception {
        user("alice");
        AgentSession s = session(9L, "alice", "DEPLOY");
        when(sessions.require(9L)).thenReturn(s);

        controller.approvePlan(9L, reqAs("alice"));
        assertTrue(planApprovalsMap().containsKey(9L));

        controller.deleteSession(9L, reqAs("alice"));

        assertFalse(planApprovalsMap().containsKey(9L),
            "会话删了，授权标志必须一起回收，不能一直挂在内存里");
    }

    @Test
    @DisplayName("计划授权只放宽普通写，危险档仍然每次确认")
    void planApproval_doesNotCoverDangerous() {
        // 授权位只影响 NORMAL_WRITE：危险档在所有模式都要人确认
        var d = com.aiops.ssh.CommandGuard.GuardDecision.dangerous("删库");
        var disp = PermissionMode.decide(PermissionMode.BYPASS_PERMISSIONS, d.getLevel(), false);
        assertEquals(PermissionMode.Disposition.ASK, disp,
            "危险档在任何模式下都要人确认，计划授权不该覆盖它");
    }
}
