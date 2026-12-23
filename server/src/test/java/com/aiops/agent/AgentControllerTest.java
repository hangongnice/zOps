package com.aiops.agent;

import com.aiops.config.AppProperties;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话归属隔离：只有会话创建者本人可用，管理员也不例外；
 * 列表中每个人都只看到自己创建的会话。
 * 覆盖查看、SSE 订阅、删除/改名和审批等入口。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;
    @Mock com.aiops.group.HostGroupService groups;

    private AgentController controller;

    private static final Long SESSION_ID = 7L;

    @BeforeEach
    void setUp() {
        AppProperties.Agent props = new AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, groups, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
        lenient().when(hostService.require(any())).thenReturn(new com.aiops.host.Host());
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    /** 一个属于 alice 的会话 */
    private AgentSession aliceSession() {
        AgentSession s = new AgentSession();
        s.setTitle("nginx 排查");
        s.setCreatedBy("alice");
        s.setStatus(AgentSession.STATUS_ACTIVE);
        return s;
    }

    /**
     * 侧栏列表用的是投影查询（不加载 MEDIUMTEXT 的 transcript），
     * 字段顺序必须与 SessionRepo.listRowsByOwner 的 select 一致。
     */
    private Object[] sessionRow() {
        return new Object[]{
            1L, "nginx 排查", 1L, null, "DIAGNOSE", "SOLO",
            AgentSession.STATUS_ACTIVE, 0, "", null, null,
        };
    }

    // ==================== 列表：普通用户只看自己的 ====================

    @Test
    void listSessions_regularUser_seesOnlyOwn() {
        when(sessions.listRecentRowsByOwner("bob", null)).thenReturn(List.<Object[]>of(sessionRow()));

        ApiResponse<List<java.util.Map<String, Object>>> resp =
            controller.listSessions(null, reqAs("bob"));

        verify(sessions).listRecentRowsByOwner("bob", null);
        verify(sessions, never()).listRecent();
        assertEquals(1, resp.getData().size());
    }

    @Test
    void listSessions_admin_seesOnlyOwn() {
        when(sessions.listRecentRowsByOwner("admin", null)).thenReturn(List.<Object[]>of(sessionRow()));

        controller.listSessions(null, reqAs("admin"));

        verify(sessions).listRecentRowsByOwner("admin", null);
        verify(sessions, never()).listRecent();
    }

    // ==================== 详情 / 删除：仅创建者本人 ====================

    @Test
    void getSession_byOtherUser_forbidden() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        BizException e = assertThrows(BizException.class,
            () -> controller.getSession(SESSION_ID, reqAs("bob")));
        assertEquals(403, e.getCode());
    }
    @Test
    void pagedHistoryStillRequiresSessionOwnership() {
        var summary = org.mockito.Mockito.mock(com.aiops.repo.SessionRepositories.SessionDetailSummary.class);
        when(summary.getCreatedBy()).thenReturn("alice");
        when(sessions.requireSummary(SESSION_ID)).thenReturn(summary);
        assertEquals(403, assertThrows(BizException.class, () -> controller.getSessionPaged(SESSION_ID, reqAs("bob"))).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> controller.getSessionMessages(SESSION_ID, 4L, reqAs("bob"))).getCode());
        verify(sessions, never()).viewMessagePage(any(), any());
    }

    @Test
    void getSession_byOwner_ok() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        lenient().when(sessions.viewMessages(SESSION_ID)).thenReturn(List.of());

        ApiResponse<java.util.Map<String, Object>> resp =
            controller.getSession(SESSION_ID, reqAs("alice"));

        assertEquals("nginx 排查", resp.getData().get("title"));
    }

    @Test
    void getSession_byAdminEvenNotOwner_forbidden() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        BizException e = assertThrows(BizException.class,
            () -> controller.getSession(SESSION_ID, reqAs("admin")));
        assertEquals(403, e.getCode());
    }

    @Test
    void deleteSession_byOtherUser_forbiddenAndNotDeleted() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        assertThrows(BizException.class,
            () -> controller.deleteSession(SESSION_ID, reqAs("bob")));
        verify(sessions, never()).delete(SESSION_ID);
    }

    @Test
    void deleteSessions_byAdmin_skipsOthersSessions() {
        AgentSession others = aliceSession();
        AgentSession own = aliceSession();
        own.setCreatedBy("admin");
        when(sessions.require(1L)).thenReturn(others);
        when(sessions.require(2L)).thenReturn(own);

        ApiResponse<java.util.Map<String, Object>> resp = controller.deleteSessions(
            new AgentController.BatchDeleteRequest(List.of(1L, 2L)), reqAs("admin"));

        assertEquals(1, resp.getData().get("deleted"));
        assertEquals(1, resp.getData().get("skipped"));
        verify(sessions, never()).delete(1L);
        verify(sessions).delete(2L);
    }

    // ==================== 审批：不能替别人批准 ====================

    @Test
    void approve_byOtherUser_forbidden() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        AgentController.ApproveRequest req =
            new AgentController.ApproveRequest("call-1", true);

        BizException e = assertThrows(BizException.class,
            () -> controller.approve(SESSION_ID, req, reqAs("bob")));
        assertEquals(403, e.getCode());
    }

    // ==================== 全部主机模式 ====================

    /**
     * hostId 允许为空 —— 界面上的「全部主机（批量只读）」就是靠它表达的。
     */
    @Test
    void createSession_withoutHost_isAllowedForBatchScope() {
        when(sessions.create("alice", null, null, "新对话", TaskMode.DIAGNOSE, null)).thenReturn(aliceSession());

        ApiResponse<?> resp = controller.createSession(
            new AgentController.CreateSessionRequest(null), reqAs("alice"));

        assertEquals(0, resp.getCode(), "不指定主机的会话应当能建");
        verify(sessions).create("alice", null, null, "新对话", TaskMode.DIAGNOSE, null);
    }

    // ==================== SSE 连接上限 ====================

    @Test
    void tooManyStreamsForOneSession_isRejected() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        MockHttpServletRequest req = reqAs("alice");

        for (int i = 0; i < 4; i++) {
            controller.stream(SESSION_ID, req);
        }

        BizException e = assertThrows(BizException.class,
            () -> controller.stream(SESSION_ID, req));
        assertEquals(429, e.getCode(), "单个会话的实时连接不能无限增长");
    }

    // ==================== 会话持久化不能重复 / 漏存 ====================

    @Test
    void queuedMessage_isNotPersistedTwice() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        // 第一次：正常受理（编排器是 mock，不会真的跑，所以占位会留在 cancels 里）
        controller.chat(SESSION_ID,
            new AgentController.ChatRequest("第一条", null), reqAs("alice"));
        // 第二次：会话正在跑 → 进收件箱
        controller.chat(SESSION_ID,
            new AgentController.ChatRequest("第二条", null), reqAs("alice"));

        verify(sessions, times(1))
            .appendMessage(eq(SESSION_ID), any(AgentLoop.Msg.class));
        verify(sessions).enqueuePending(SESSION_ID, "第二条");
    }

    @Test
    void queuedMessageCannotSwitchHosts() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        controller.chat(SESSION_ID, new AgentController.ChatRequest("查 A", 1L), reqAs("alice"));
        var error = assertThrows(BizException.class, () ->
            controller.chat(SESSION_ID, new AgentController.ChatRequest("查 B", 2L), reqAs("alice")));
        assertEquals(409, error.getCode());
        verify(sessions, never()).enqueuePending(eq(SESSION_ID), any());
        controller.chat(SESSION_ID, new AgentController.ChatRequest("继续查 A", 1L), reqAs("alice"));
        verify(sessions).enqueuePending(SESSION_ID, "继续查 A");
    }

    @Test
    void queuedMessageRejectsGroupOrMembershipChange() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        var members = new java.util.HashSet<>(List.of(1L, 2L));
        when(groups.hostIdsOf(10L, "alice")).thenReturn(members);
        when(groups.hostIdsOf(11L, "alice")).thenReturn(members);
        var first = new AgentController.ChatRequest("排查", null, 10L);
        controller.chat(SESSION_ID, first, reqAs("alice"));
        assertEquals(409, assertThrows(BizException.class, () -> controller.chat(SESSION_ID,
            new AgentController.ChatRequest("换组", null, 11L), reqAs("alice"))).getCode());
        members.remove(1L);
        assertEquals(409, assertThrows(BizException.class,
            () -> controller.chat(SESSION_ID, first, reqAs("alice"))).getCode());
        verify(sessions, never()).enqueuePending(eq(SESSION_ID), any());
    }

    @Test
    void busySessionRejectsImagesInsteadOfAcknowledgingAndDroppingThem() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        controller.chat(SESSION_ID, new AgentController.ChatRequest("第一条", null), reqAs("alice"));
        var request = new AgentController.ChatRequest("带图片", null);
        request.setImages(List.of("data:image/png;base64,AA=="));
        BizException error = assertThrows(BizException.class, () -> controller.chat(SESSION_ID, request, reqAs("alice")));
        assertEquals(409, error.getCode());
        assertTrue(error.getMessage().contains("图片或附件"));
        verify(sessions, never()).enqueuePending(eq(SESSION_ID), any());
    }

    @Test
    void createSession_withHost_checksHostOwnership() {
        when(sessions.create("alice", 5L, null, "新对话", TaskMode.DIAGNOSE, null)).thenReturn(aliceSession());

        controller.createSession(
            new AgentController.CreateSessionRequest(5L), reqAs("alice"));

        // 会话锚定的主机也必须是自己的：否则系统提示词会把别人的
        // 主机名/IP/系统版本渲染进去（自增 id 可枚举）。
        verify(hostService).assertCanUse(any(), eq("alice"));
    }

    @Test
    void indexAfterAnchor_survivesHistoryTrimming() {
        AgentLoop.Msg q1 = new AgentLoop.Msg("user", "问题一");
        AgentLoop.Msg a1 = new AgentLoop.Msg("assistant", "回答一");
        AgentLoop.Msg q2 = new AgentLoop.Msg("user", "问题二");
        AgentLoop.Msg a2 = new AgentLoop.Msg("assistant", "回答二");

        List<AgentLoop.Msg> history = new java.util.ArrayList<>(List.of(q1, a1, q2, a2));

        // 锚点是 a1；正常情况从它后面继续
        assertEquals(2, AgentRunService.indexAfterAnchor(history, a1, 0));

        // 模拟 trimHistory 从头部删掉 q1：锚点还在，下标自然左移
        history.remove(0);
        assertEquals(1, AgentRunService.indexAfterAnchor(history, a1, 0));

        // 锚点自己被裁掉时，退回本轮起点（不会把整段历史重复写一遍）
        history.remove(0);
        assertEquals(1, AgentRunService.indexAfterAnchor(history, a1, 1));

        // 空历史 + 无锚点
        assertEquals(0, AgentRunService.indexAfterAnchor(List.of(), null, 0));
    }
    @Test
    void repairReservationRejectsChatAndDeletionWithoutMutatingTarget() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        controller.whileIdleForRepair(SESSION_ID, () -> {
            assertThrows(BizException.class, () -> controller.chat(SESSION_ID,
                new AgentController.ChatRequest("change target", 8L), reqAs("alice")));
            assertThrows(BizException.class, () -> controller.deleteSession(SESSION_ID, reqAs("alice")));
            verify(sessions, never()).bindHost(any(), any());
            verify(sessions, never()).delete(any());
            return null;
        });
        assertEquals("released", controller.whileIdleForRepair(SESSION_ID, () -> "released"));
    }

    @Test
    void runningDiagnosisRejectsRepairReservation() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());
        controller.chat(SESSION_ID, new AgentController.ChatRequest("inspect", null), reqAs("alice"));
        assertThrows(BizException.class, () -> controller.whileIdleForRepair(SESSION_ID, () -> "should not run"));
    }

    // ==================== 删除：进程内状态必须完整回收 ====================

    @SuppressWarnings("unchecked")
    private java.util.Map<Long, java.util.concurrent.atomic.AtomicBoolean> cancelsMap() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("cancels");
        f.setAccessible(true);
        return (java.util.Map<Long, java.util.concurrent.atomic.AtomicBoolean>) f.get(controller.runs());
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<Long, java.util.concurrent.atomic.AtomicBoolean> planApprovalsMap() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("planApprovals");
        f.setAccessible(true);
        return (java.util.Map<Long, java.util.concurrent.atomic.AtomicBoolean>) f.get(controller.runs());
    }

    /** 部署会话：chat 占住运行句柄，approvePlan 留下计划授权。 */
    private AgentSession deploySession() {
        var alice = new com.aiops.user.SysUser();
        alice.setUsername("alice");
        alice.setStatus(1);
        when(userRepo.findByUsername("alice")).thenReturn(java.util.Optional.of(alice));
        AgentSession s = aliceSession();
        s.setTaskMode(TaskMode.DEPLOY.wire());
        return s;
    }

    @Test
    void deleteSession_purgesRunningHandleAndPlanApproval() throws Exception {
        AgentSession session = deploySession();
        when(sessions.require(SESSION_ID)).thenReturn(session);

        controller.chat(SESSION_ID, new AgentController.ChatRequest("排查", null), reqAs("alice"));
        controller.approvePlan(SESSION_ID, reqAs("alice"));
        assertTrue(controller.isRunning(SESSION_ID), "占位后应显示运行中");
        java.util.concurrent.atomic.AtomicBoolean running = cancelsMap().get(SESSION_ID);
        assertNotNull(running);
        assertTrue(planApprovalsMap().containsKey(SESSION_ID), "批准后应有计划授权");

        controller.deleteSession(SESSION_ID, reqAs("alice"));

        assertTrue(running.get(), "删会话必须先停掉还在跑的那一轮");
        assertFalse(controller.isRunning(SESSION_ID), "删掉的会话不能还挂着运行句柄");
        assertFalse(planApprovalsMap().containsKey(SESSION_ID), "计划授权必须随会话回收");
        verify(sessions).clearPending(SESSION_ID);
        verify(sessions).delete(SESSION_ID);
    }

    @Test
    void deleteSessions_purgesSameStateAsSingleDelete() throws Exception {
        AgentSession session = deploySession();
        when(sessions.require(SESSION_ID)).thenReturn(session);

        controller.chat(SESSION_ID, new AgentController.ChatRequest("排查", null), reqAs("alice"));
        controller.approvePlan(SESSION_ID, reqAs("alice"));
        java.util.concurrent.atomic.AtomicBoolean running = cancelsMap().get(SESSION_ID);
        assertNotNull(running);

        ApiResponse<java.util.Map<String, Object>> resp = controller.deleteSessions(
            new AgentController.BatchDeleteRequest(List.of(SESSION_ID)), reqAs("alice"));

        assertEquals(1, resp.getData().get("deleted"));
        assertEquals(0, resp.getData().get("skipped"));
        assertTrue(running.get(), "批删也必须停掉还在跑的那一轮");
        assertFalse(controller.isRunning(SESSION_ID), "批删也要回收运行句柄");
        assertFalse(planApprovalsMap().containsKey(SESSION_ID), "批删也要回收计划授权");
        verify(sessions).clearPending(SESSION_ID);
        verify(sessions).delete(SESSION_ID);
    }

    @Test
    void deleteSessions_skipsSessionUnderRepair() {
        when(sessions.require(SESSION_ID)).thenReturn(aliceSession());

        controller.whileIdleForRepair(SESSION_ID, () -> {
            ApiResponse<java.util.Map<String, Object>> resp = controller.deleteSessions(
                new AgentController.BatchDeleteRequest(List.of(SESSION_ID)), reqAs("alice"));
            assertEquals(0, resp.getData().get("deleted"));
            assertEquals(1, resp.getData().get("skipped"));
            verify(sessions, never()).delete(SESSION_ID);
            return null;
        });
    }

    @Test
    void sessionLocks_areFixedStripes() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("SESSION_LOCKS");
        f.setAccessible(true);
        Object[] stripes = (Object[]) f.get(null);
        assertEquals(64, stripes.length, "锁必须是固定数量分片：按会话 id 建锁会让历史 id 永久占内存");
        for (Object stripe : stripes) {
            assertNotNull(stripe, "分片锁不能为 null");
        }

        java.lang.reflect.Method lockOf = AgentRunService.class.getDeclaredMethod("lockOf", Long.class);
        lockOf.setAccessible(true);
        assertEquals(stripes[Math.floorMod(Long.hashCode(SESSION_ID), stripes.length)],
            lockOf.invoke(null, SESSION_ID), "同一个会话必须永远落到同一把锁");
        assertEquals(lockOf.invoke(null, SESSION_ID), lockOf.invoke(null, SESSION_ID));
    }

}
