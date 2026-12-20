package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.k8s.KubeStore;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class KubeCaseDiagnosisIntegrationTest {
    @Autowired AgentController controller;
    @Autowired AgentSessionService sessions;
    @Autowired AgentStreamService streams;
    @Autowired KubeMaterialSessions materials;
    @Autowired SessionRepositories.SessionRepo sessionRepo;
    @Autowired UserRepositories.UserRepo users;
    @Autowired KubeStore.Clusters clusters;
    @Autowired KubeStore.Cases cases;
    @Autowired KubeStore.Proofs proofs;
    @Autowired SystemConfigService config;
    @Autowired TeamRepository teams;
    @Autowired TeamMemberRepository members;

    private SysUser user(String name) {
        var account = new SysUser();
        account.setUsername(name);
        account.setPassword("unused");
        return users.saveAndFlush(account);
    }

    private void evidence(long id, String kind, String content) {
        var e = new KubeStore.Evidence();
        e.caseId = id;
        e.kind = e.fingerprint = kind;
        e.name = "web";
        e.uid = "pod-uid";
        e.sourceLabel = "web pod";
        e.sampledAt = Instant.now();
        e.evidenceText = content;
        proofs.saveAndFlush(e);
    }

    @Test void caseOwnerCanResumeUntilPreviouslyUsedLogIsRevokedThenStartFreshWithPodEvidence() {
        var owner = user("case-owner-integration");
        var outsider = user("case-outside-integration");
        var c = new KubeStore.Cluster();
        c.ownerId = owner.getId();
        if (!config.personalMode()) {
            var t = new Team();
            t.setName("case-test-team");
            t.setOwnerId(owner.getId());
            c.teamId = teams.saveAndFlush(t).getId();
            var member = new TeamMember();
            member.setTeamId(c.teamId);
            member.setUserId(owner.getId());
            member.setRole(TeamRole.ADMIN);
            members.saveAndFlush(member);
        }
        c.name = "fixture";
        c.endpoint = "https://unused.invalid";
        c.tokenEnc = "unused";
        c.policy = "[{\"namespace\":\"ops\",\"canWrite\":false,\"logsEnabled\":true}]";
        c.logsAllowed = true;
        clusters.saveAndFlush(c);
        var incident = new KubeStore.Incident();
        incident.clusterId = c.id;
        incident.actorId = owner.getId();
        incident.binding = c.binding;
        incident.name = "web";
        incident.uid = "workload-uid";
        incident.namespace = "ops";
        incident.kind = "deployments";
        incident.requestKey = "diagnosis-fixture";
        incident.windowStart = Instant.now();
        cases.saveAndFlush(incident);
        evidence(incident.id, "pod", "Pod is pending");
        evidence(incident.id, "log", "Log from first snapshot");

        var request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USERNAME, owner.getUsername());
        var create = new AgentController.CreateSessionRequest();
        create.setTaskMode("MATERIAL");
        create.setMaterialSource(new AgentEvent.MaterialSource("k8s",null,null,null,null,null,
            c.id, incident.id, incident.namespace, incident.name, incident.uid));
        long id = (long) controller.createSession(create, request).getData().get("id");
        assertEquals(id, controller.createSession(create, request).getData().get("id"));
        assertTrue(sessions.toMessages(id, null).stream().anyMatch(m -> m.content.contains("Kubernetes")));
        assertTrue(materials.modelEvidence(id, owner.getUsername()).contains("Log from first snapshot"));
        assertTrue(sessionRepo.findAll(materials.auditScope(outsider)).stream().noneMatch(s -> s.getId() == id));
        controller.stream(id,request);
        var streamMap = (Map<?,?>) ReflectionTestUtils.getField(streams, "streams");
        var stream = (AgentStreamService.Stream) streamMap.get(id);
        assertEquals(1, stream.emitters.size());
        try {
            c.logsAllowed = false;
            clusters.saveAndFlush(c);
            streams.publishTransient(id, new AgentEvent.AssistantText("answer based on prior log"));
            assertTrue(stream.emitters.isEmpty());
            assertThrows(BizException.class, () -> controller.stream(id,request));
            assertThrows(BizException.class, () -> controller.getSession(id,request));
            assertThrows(BizException.class, () -> sessions.toMessages(id,null));
            assertTrue(controller.listSessions(null,request).getData().isEmpty());
            assertTrue(sessionRepo.findAll(materials.auditScope(owner)).stream().noneMatch(s -> s.getId() == id));
            long fresh = (long) controller.createSession(create,request).getData().get("id");
            assertNotEquals(id, fresh);
            var newContext = materials.modelEvidence(fresh, owner.getUsername());
            assertTrue(newContext.contains("Pod is pending"));
            assertFalse(newContext.contains("Log from first snapshot"));
            assertEquals(fresh, controller.listSessions(null,request).getData().getFirst().get("id"));
        } finally { streams.close(id); }
    }
}
