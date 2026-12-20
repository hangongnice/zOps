package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 建会话时的任务模式：部署会话需要有效授权，排障会话不受影响。 */
@ExtendWith(MockitoExtension.class)
class AgentControllerDeploySessionTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;
    @Mock DeployGrantService deployGrants;
    @Mock SessionEventService events;
    @Mock com.aiops.database.DbInstanceService instances;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        com.aiops.config.AppProperties.Agent props = new com.aiops.config.AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "sessionEvents", events);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "dbInstances", instances);
        lenient().when(hostService.require(any())).thenReturn(new com.aiops.host.Host());
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private SysUser user(long id, String name, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(role);
        lenient().when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    private AgentController.CreateSessionRequest request(String mode) {
        AgentController.CreateSessionRequest r = new AgentController.CreateSessionRequest();
        r.setHostId(1L);
        r.setTaskMode(mode);
        return r;
    }

    @Test
    void deployWithoutGrantIsAllowed() {
        user(7L, "alice", SysUser.ROLE_USER);

        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(new AgentSession());
        controller.createSession(request("DEPLOY"), reqAs("alice"));
        verify(sessions).create(eq("alice"), eq(1L), eq(null), any(), eq(TaskMode.DEPLOY), any());

    }

    @Test
    void scriptDraftSessionHasNoHostOrTools() {
        var req = request("MATERIAL");
        var source = new AgentEvent.MaterialSource("script", null, null, null, null, null);
        req.setMaterialSource(source);
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        req.setHostId(null);
        var created = new AgentSession();
        created.setId(9L);
        when(sessions.create("alice", null, null, "新对话", TaskMode.MATERIAL, "SOLO")).thenReturn(created);
        controller.createSession(req, reqAs("alice"));
        verify(events).capture(9L, source);
    }

    @Test
    void materialCreationBindsAuthorizedSourceAndRejectsConflictingContext() {
        var req = request("MATERIAL");
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        req.setMaterialSource(new AgentEvent.MaterialSource("logs", 2L, null, null, null, null));
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        req.setMaterialSource(new AgentEvent.MaterialSource("logs", null, null, null, null, null));
        req.setCollabMode("PANEL");
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        verify(sessions, never()).create(any(), any(), any(), any(), any(), any());

        req.setCollabMode("SOLO");
        AgentSession created = new AgentSession();
        created.setId(9L);
        when(sessions.create("alice", 1L, null, "新对话", TaskMode.MATERIAL, "SOLO")).thenReturn(created);
        controller.createSession(req, reqAs("alice"));
        verify(events).capture(9L, new AgentEvent.MaterialSource("logs", 1L, null, null, null, null));

        var source = new AgentEvent.MaterialSource("sql", 1L, 3L, "app-readonly", "mysql", null);
        req.setMaterialSource(source);
        var instance = new com.aiops.database.DbInstance();
        instance.setHostId(2L);
        instance.setEngine("mysql");
        when(instances.require(3L, "alice")).thenReturn(instance);
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        instance.setHostId(1L);
        instance.setEngine("postgres");
        assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice")));
        instance.setEngine("mysql");
        controller.createSession(req, reqAs("alice"));
        verify(events).capture(9L, source);
    }

    @Test
    void diskMaterialBindsDeviceToTheAuthorizedHost() {
        var req = request("MATERIAL");
        req.setMaterialSource(new AgentEvent.MaterialSource("disk", 2L, null, null, null, "vda"));
        assertEquals(409, assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice"))).getCode());
        for (String invalid : List.of("", "../vda", "/dev/vda", "vda\nsda", "x".repeat(256))) {
            req.setMaterialSource(new AgentEvent.MaterialSource("disk", 1L, null, null, null, invalid));
            assertEquals(400, assertThrows(BizException.class, () -> controller.createSession(req, reqAs("alice"))).getCode());
        }
        verify(sessions, never()).create(any(), any(), any(), any(), any(), any());
        var created = new AgentSession();
        created.setId(9L);
        when(sessions.create("alice", 1L, null, "新对话", TaskMode.MATERIAL, "SOLO")).thenReturn(created);
        req.setMaterialSource(new AgentEvent.MaterialSource("disk", 1L, 8L, "other", "mysql", "cciss!c0d0"));
        controller.createSession(req, reqAs("alice"));
        verify(events).capture(9L, new AgentEvent.MaterialSource("disk", 1L, null, null, null, "cciss!c0d0"));
    }

    @Test
    void materialFollowupRejectsOtherHostsGroupsExpertsAndFilesBeforeStarting() {
        AgentSession material = new AgentSession();
        material.setId(9L);
        material.setCreatedBy("alice");
        material.setHostId(1L);
        material.setTaskMode(TaskMode.MATERIAL.wire());
        when(sessions.require(9L)).thenReturn(material);
        List<java.util.function.Consumer<AgentController.ChatRequest>> invalid = List.of(
            r -> r.setHostId(2L), r -> r.setGroupId(3L), r -> r.setExpectedGroupHosts(List.of(1L)),
            r -> r.setExpertKeys(List.of("container")), r -> r.setImages(List.of("image")),
            r -> r.setAttachmentIds(List.of(5L)));
        for (var change : invalid) {
            var req = new AgentController.ChatRequest("解读日志", null);
            change.accept(req);
            assertEquals(400, assertThrows(BizException.class, () -> controller.chat(9L, req, reqAs("alice"))).getCode());
        }
        material.setHostId(null);
        var req = new AgentController.ChatRequest("解读日志", null);
        assertThrows(BizException.class, () -> controller.chat(9L, req, reqAs("alice")));
        verify(sessions, never()).appendMessage(any(), any());
        verify(orchestrator, never()).execute(any());
    }

    @Test
    void deployWithGrantIsAllowed() {
        user(7L, "alice", SysUser.ROLE_USER);
        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(new AgentSession());

        controller.createSession(request("DEPLOY"), reqAs("alice"));
        verify(sessions).create(eq("alice"), eq(1L), eq(null), eq("新对话"), eq(TaskMode.DEPLOY), any());
    }

    @Test
    void adminNeedsNoGrant() {
        user(1L, "admin", SysUser.ROLE_ADMIN);
        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(new AgentSession());

        controller.createSession(request("DEPLOY"), reqAs("admin"));
        verify(sessions).create(eq("admin"), eq(1L), eq(null), eq("新对话"), eq(TaskMode.DEPLOY), any());
    }

    @Test
    void diagnoseDoesNotCheckGrant() {
        user(7L, "alice", SysUser.ROLE_USER);
        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(new AgentSession());

        controller.createSession(request(null), reqAs("alice"));
        verify(deployGrants, never()).canMakeChanges(org.mockito.ArgumentMatchers.any(SysUser.class), org.mockito.ArgumentMatchers.<java.util.Collection<Long>>any());
    }

    @Test
    void unknownTaskModeFallsBackToDiagnose() {
        user(7L, "alice", SysUser.ROLE_USER);
        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(new AgentSession());

        controller.createSession(request("whatever"), reqAs("alice"));
        verify(sessions).create(eq("alice"), eq(1L), eq(null), eq("新对话"), eq(TaskMode.DIAGNOSE), any());
    }

    /**
     * 真 bug 回归钉：部署会话里跑 Agent 循环时，工具上下文必须带 DEPLOY。
     *
     * <p>之前这里用的是三参 {@code contextFor}，默认回落到 DIAGNOSE —— 于是用户明明切到了
     * 部署模式，护栏仍按排查模式硬拒 mkdir / apt-get，AI 还会反过来告诉用户"我这边还是排查模式"。
     */
    @ParameterizedTest
    @ValueSource(longs = {9L, 128L, 4294967297L, Long.MAX_VALUE})
    void deploySessionPassesDeployModeToToolContext(long sessionId) {
        user(7L, "alice", SysUser.ROLE_USER);

        AgentSession s = new AgentSession();
        s.setId(sessionId);
        s.setCreatedBy("alice");
        s.setTaskMode(TaskMode.DEPLOY.wire());
        when(sessions.require(sessionId)).thenReturn(s);
        when(sessions.toMessages(eq(sessionId), any(), any())).thenReturn(List.of());
        when(sessions.contextFor(eq("alice"), any(), any(), eq(TaskMode.DEPLOY), anyString()))
            .thenReturn(new com.aiops.agent.tool.AgentTool.ToolContext(
                "alice", null, null, TaskMode.DEPLOY));
        when(loop.run(any(), any(), any(), any(), any(), any(), any())).thenReturn("ok");

        // 编排器在单测里同步执行，才能看到 runLoop 内部的调用
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(orchestrator).execute(any());

        controller.chat(sessionId, new AgentController.ChatRequest("装 docker", null), reqAs("alice"));

        verify(sessions).contextFor(eq("alice"), any(), any(), eq(TaskMode.DEPLOY), anyString());
    }

    /** 授权被收回后，旧的部署会话也不能继续跑。 */
    @Test
    void deploySessionStopsWhenAccountIsDisabled() {
        user(7L, "alice", SysUser.ROLE_USER).setStatus(0);

        AgentSession s = new AgentSession();
        s.setId(9L);
        s.setCreatedBy("alice");
        s.setTaskMode(TaskMode.DEPLOY.wire());
        when(sessions.require(9L)).thenReturn(s);

        assertThrows(BizException.class,
            () -> controller.chat(9L,
                new AgentController.ChatRequest("继续装", null), reqAs("alice")));
        verify(loop, never()).run(any(), any(), any(), any(), any(), any(), any());
    }
}
