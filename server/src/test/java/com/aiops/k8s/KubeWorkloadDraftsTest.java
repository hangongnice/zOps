package com.aiops.k8s;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aiops.common.BizException;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmUserContext;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

class KubeWorkloadDraftsTest {
    KubeWorkloads workloads = mock(KubeWorkloads.class);
    LlmClient llm = mock(LlmClient.class);
    IdentityPolicy identity = mock(IdentityPolicy.class);
    SysUser actor = new SysUser();
    KubeWorkloadDrafts drafts =
            new KubeWorkloadDrafts(workloads, llm, identity, new ObjectMapper());

    @BeforeEach
    void setup() {
        actor.setId(77L);
        var node =
                Map.of(
                        "metadata",
                        Map.of(
                                "name",
                                "worker-02",
                                "uid",
                                "node-2",
                                "labels",
                                Map.of("kubernetes.io/hostname", "worker-02")));
        when(workloads.policy(1, "ops", actor))
                .thenReturn(Map.of("allowedImages", List.of("nginx:1.27"), "nodes", List.of(node)));
    }

    @AfterEach
    void clear() {
        LlmUserContext.clear();
    }

    @Test
    void genuineClientReceivesActorContextAndRestoresPreviousContext() {
        LlmUserContext.set(99L, true);
        when(llm.chat(anyList()))
                .thenAnswer(
                        invocation -> {
                            assertEquals(77L, LlmUserContext.get());
                            assertFalse(LlmUserContext.isAdmin());
                            return "{\"kind\":\"Deployment\",\"name\":\"web\",\"image\":\"nginx:1.27\",\"replicas\":2}";
                        });
        var d =
                drafts.generate(
                        1,
                        new KubeWorkloadDrafts.Request(
                                "ops", null, "在 worker-02 部署web，镜像nginx:1.27，2副本", null),
                        actor);
        assertEquals("node-2", d.nodeUid());
        assertTrue(d.ready());
        assertEquals("ops", d.namespace());
        assertEquals(2, d.replicas());
        assertEquals(99L, LlmUserContext.get());
        assertTrue(LlmUserContext.isAdmin());
        verify(workloads).policy(1, "ops", actor);
        verify(llm).chat(anyList());
    }

    @Test
    void modelCannotInventImageButFollowupUserCanSupplyIt() {
        when(llm.chat(anyList()))
                .thenReturn(
                        "{\"kind\":\"Deployment\",\"name\":\"web\",\"image\":\"nginx:1.27\",\"replicas\":1}");
        assertFalse(
                drafts.generate(
                                1,
                                new KubeWorkloadDrafts.Request("ops", null, "帮我部署web", null),
                                actor)
                        .ready());
        var d =
                drafts.generate(
                        1,
                        new KubeWorkloadDrafts.Request(
                                "ops",
                                "worker-02",
                                "镜像nginx:1.27",
                                List.of(new KubeWorkloadDrafts.Turn("user", "创建Deployment，名称web"))),
                        actor);
        assertTrue(d.ready());
    }

    @Test
    void unavailableScopePreventsModelInvocation() {
        when(workloads.policy(1, "ops", actor)).thenThrow(new BizException(403, "无权限"));
        assertThrows(
                BizException.class,
                () ->
                        drafts.generate(
                                1, new KubeWorkloadDrafts.Request("ops", null, "部署", null), actor));
        verifyNoInteractions(llm);
    }

    @Test
    void selectedNodeMustComeFromTrustedPolicy() {
        assertThrows(
                BizException.class,
                () ->
                        drafts.generate(
                                1,
                                new KubeWorkloadDrafts.Request("ops", "invented-node", "部署", null),
                                actor));
        verifyNoInteractions(llm);
    }

    @Test
    void modelFailureIsExplicitAndDoesNotLeaveContext() {
        when(llm.chat(anyList()))
                .thenThrow(
                        new LlmClient.LlmException(LlmClient.LlmException.Kind.PERMANENT, "请配置模型"));
        var e =
                assertThrows(
                        BizException.class,
                        () ->
                                drafts.generate(
                                        1,
                                        new KubeWorkloadDrafts.Request("ops", null, "部署", null),
                                        actor));
        assertTrue(e.getMessage().contains("手工填写"));
        assertNull(LlmUserContext.get());
    }

    @Test
    void malformedModelOutputIsNotPassedThrough() {
        when(llm.chat(anyList())).thenReturn("kubectl create deployment web");
        assertThrows(
                BizException.class,
                () ->
                        drafts.generate(
                                1, new KubeWorkloadDrafts.Request("ops", null, "部署", null), actor));
    }

    @Test
    void productionControllerInvokesModelWithAuthenticatedIdentity() {
        when(llm.chat(anyList()))
                .thenReturn(
                        "{\"kind\":\"Deployment\",\"name\":\"web\",\"image\":\"nginx:1.27\",\"replicas\":1}");
        var request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USER, actor);
        var controller =
                new KubeWorkloadDraftController(drafts, mock(UserRepositories.UserRepo.class));
        assertNotNull(
                controller.draft(
                        1,
                        new KubeWorkloadDrafts.Request(
                                "ops", null, "创建web Deployment，镜像nginx:1.27", null),
                        request));
        verify(llm).chat(anyList());
    }
}
