package com.aiops.workspace;

import com.aiops.agent.AgentController;
import com.aiops.agent.AgentSession;
import com.aiops.common.BizException;
import com.aiops.inspect.InspectionPolicy;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.schedule.ScheduledTask;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WorkspaceIntegrityIntegrationTest {
    @Autowired WorkspaceController controller;
    @Autowired AgentController agents;
    @Autowired SessionRepositories.WorkspaceRepo workspaces;
    @Autowired SessionRepositories.SessionRepo sessions;
    @Autowired UserRepositories.UserRepo users;
    @Autowired TaskRepositories.ScheduledTaskRepo tasks;
    @Autowired InspectRepositories.InspectionPolicyRepo policies;
    @Autowired EntityManager em;
    SysUser owner;
    MockHttpServletRequest request;

    @BeforeEach void setup() {
        owner = new SysUser(); owner.setUsername("workspace_review"); owner.setNickname("review");
        owner.setPassword("test-hash"); owner.setRole(SysUser.ROLE_USER); owner.setStatus(1);
        owner = users.saveAndFlush(owner);
        request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USERNAME, owner.getUsername());
    }

    @Test void deleteReturnsSessionsToUngroupedWithoutDeletingHistory() {
        Long workspaceId = (Long) controller.create(Map.of("name", "review"), request).getData().get("id");
        AgentSession s = new AgentSession(); s.setWorkspaceId(workspaceId);
        s.setCreatedBy(owner.getUsername()); s.setTitle("keep history"); s.setTranscript("[]");
        s = sessions.saveAndFlush(s); Long sessionId = s.getId();
        controller.delete(workspaceId, request); em.flush(); em.clear();
        assertFalse(workspaces.existsById(workspaceId));
        assertNull(sessions.findById(sessionId).orElseThrow().getWorkspaceId());
        assertEquals("keep history", sessions.findById(sessionId).orElseThrow().getTitle());
    }

    @Test void foreignWorkspaceCannotBeAssignedToSession() {
        Workspace w = new Workspace(); w.setOwnerId(owner.getId() + 999L); w.setName("foreign");
        w = workspaces.saveAndFlush(w);
        AgentController.CreateSessionRequest req = new AgentController.CreateSessionRequest();
        req.setWorkspaceId(w.getId());
        assertEquals(404, assertThrows(BizException.class, () -> agents.createSession(req, request)).getCode());
    }

    @Test void missingAndSentinelWorkspaceIdsAreRejected() {
        AgentController.CreateSessionRequest req = new AgentController.CreateSessionRequest();
        req.setWorkspaceId(0L);
        assertEquals(404, assertThrows(BizException.class, () -> agents.createSession(req, request)).getCode());
    }

    @Test void runtimeResultsPreserveEditedConfiguration() {
        ScheduledTask t = new ScheduledTask(); t.setName("edited"); t.setCommand("df -h");
        t.setHostId(1L); t.setCronExpr("0 * * * * *"); t.setEnabled(0); t.setCreatedBy(owner.getUsername());
        t = tasks.saveAndFlush(t);
        InspectionPolicy p = new InspectionPolicy(); p.setName("edited"); p.setHostIds("1");
        p.setFocus("new focus"); p.setCronExpr("0 * * * * *"); p.setEnabled(0); p.setCreatedBy(owner.getUsername());
        p = policies.saveAndFlush(p);
        Instant started = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        assertEquals(1, tasks.claimRun(t.getId(), "first", null, started, false));
        assertEquals(0, tasks.claimRun(t.getId(), "second", started, started, false));
        assertEquals(1, tasks.finishClaimedRun(t.getId(), "first", 1, "ok"));
        assertEquals(1, tasks.claimRun(t.getId(), "second", started, started, false));
        assertEquals(0, tasks.finishClaimedRun(t.getId(), "first", 0, "迟到结果"));
        assertEquals(1, tasks.finishClaimedRun(t.getId(), "second", 1, "ok"));
        policies.updateLastRun(p.getId(), Instant.now()); em.clear();
        assertEquals(0, tasks.findById(t.getId()).orElseThrow().getEnabled());
        assertEquals("edited", tasks.findById(t.getId()).orElseThrow().getName());
        assertEquals(0, policies.findById(p.getId()).orElseThrow().getEnabled());
        assertEquals("new focus", policies.findById(p.getId()).orElseThrow().getFocus());
    }
}
