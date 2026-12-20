package com.aiops.team;

import com.aiops.agent.AgentEvent;
import com.aiops.agent.AgentSession;
import com.aiops.agent.SessionEventService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class TeamHandoffIntegrationTest {
    @Autowired TeamHandoffService handoffs;
    @Autowired TeamService teams;
    @Autowired UserRepositories.UserRepo users;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired SessionRepositories.SessionRepo sessions;
    @Autowired SessionEventService events;
    @Autowired NoticeRepositories.NoticeRepo notices;

    private SysUser user(String prefix) {
        SysUser user = new SysUser(); user.setUsername(prefix + UUID.randomUUID().toString().substring(0, 8));
        user.setPassword("x"); user.setRole(SysUser.ROLE_USER); user.setStatus(1);
        return users.save(user);
    }
    private void join(Team team, SysUser owner, SysUser user, TeamRole role) {
        var inv = teams.inviteMember(team.getId(), user.getId(), role, owner.getId());
        teams.acceptInvitation(inv.getId(), user.getId());
    }
    private Host host(Team team, SysUser owner) {
        Host h = new Host(); h.setName("交接主机"); h.setHost("10.0.0.31"); h.setPort(22);
        h.setUsername("root"); h.setPasswordEnc("x"); h.setTeamId(team.getId()); h.setCreatedBy(owner.getUsername());
        return hosts.save(h);
    }
    private AgentSession session(Host h, SysUser owner) {
        AgentSession s = new AgentSession(); s.setTitle("诊断"); s.setHostId(h.getId()); s.setCreatedBy(owner.getUsername());
        return sessions.save(s);
    }
    private AgentEvent.Report report(AgentSession s, Long toolHost, String callId) {
        events.capture(s.getId(), new AgentEvent.ToolCall(callId, "exec_command", "df -h", "排查", toolHost, true));
        events.capture(s.getId(), new AgentEvent.ToolResult(callId, "exec_command", 0, true, 3,
            "磁盘使用率 99%\ntoken=synthetic-secret-abcdef", "", null));
        AgentEvent.Report report = new AgentEvent.Report("high", "磁盘空间不足 token=synthetic-secret-abcdef",
            "df -h", "", "", false, List.of(), "");
        report.setHostId(s.getHostId());
        events.capture(s.getId(), report);
        return report;
    }

    @Test
    void handoffSharesOnlySelectedRedactedEvidenceAndRechecksAccess() {
        SysUser alice = user("alice"), bob = user("bob"), carol = user("carol"), outsider = user("outside");
        Team team = teams.createTeam("handoff-" + UUID.randomUUID(), "", alice);
        join(team, alice, bob, TeamRole.OPERATOR); join(team, alice, carol, TeamRole.READONLY);
        Host h = host(team, alice); AgentSession s = session(h, alice);
        AgentEvent.Report report = report(s, h.getId(), "call-1");

        var options = handoffs.options(s.getId(), report.getReportId(), alice);
        assertEquals(1, options.evidence().size());
        assertEquals(List.of(bob.getId()), options.recipients().stream().map(TeamHandoffService.Recipient::id).toList());
        assertThrows(BizException.class, () -> handoffs.create(s.getId(), report.getReportId(), bob.getId(),
            List.of("missing"), "检查磁盘", alice));
        assertThrows(BizException.class, () -> handoffs.create(s.getId(), report.getReportId(), carol.getId(),
            List.of("call-1"), "检查磁盘", alice));
        var created = handoffs.create(s.getId(), report.getReportId(), bob.getId(), List.of("call-1"),
            "检查 token=synthetic-secret-abcdef", alice);
        Long id = ((Number) created.get("id")).longValue();
        assertFalse(created.toString().contains("synthetic-secret-abcdef"));
        var notice = notices.findTop50ByUserIdOrderByCreatedAtDesc(bob.getId()).stream()
            .filter(n -> "TEAM_HANDOFF".equals(n.getType())).findFirst().orElseThrow();
        assertEquals(id.toString(), notice.getContent());
        assertFalse(notice.getContent().contains("synthetic-secret-abcdef"));
        assertNotNull(handoffs.get(id, carol));
        assertThrows(BizException.class, () -> handoffs.get(id, outsider));
        assertThrows(BizException.class, () -> handoffs.accept(id, carol));
        var accepted = handoffs.accept(id, bob);
        assertEquals("ACCEPTED", accepted.get("status"));
        assertEquals(accepted.get("acceptedAt"), handoffs.accept(id, bob).get("acceptedAt"));
        assertEquals("REVIEWED", handoffs.review(id, bob).get("status"));
        teams.removeMember(team.getId(), bob.getId(), alice.getId());
        assertThrows(BizException.class, () -> handoffs.get(id, bob));
        h.setTeamId(null); hosts.saveAndFlush(h);
        assertThrows(BizException.class, () -> handoffs.get(id, carol));
    }

    @Test
    void departingRecipientIsReassignedOrClosedWithHistoryAndCannotAcceptAgain() throws Exception {
        SysUser owner = user("owner"), first = user("first"), next = user("next"), outside = user("other");
        Team team = teams.createTeam("reassign-" + UUID.randomUUID(), "", owner);
        join(team, owner, first, TeamRole.OPERATOR); join(team, owner, next, TeamRole.OPERATOR);
        Host host = host(team, owner); AgentSession session = session(host, owner);
        var r = report(session, host.getId(), "reassign");
        long id = ((Number) handoffs.create(session.getId(), r.getReportId(), first.getId(),
            List.of("reassign"), "复核", owner).get("id")).longValue();
        assertThrows(BizException.class, () -> teams.leaveTeam(team.getId(), first.getId(), outside.getId()));
        handoffs.accept(id, first);
        teams.removeMember(team.getId(), first.getId(), owner.getId(), next.getId());
        var reassigned = handoffs.get(id, next);
        assertEquals("PENDING", reassigned.get("status"));
        assertEquals(next.getId(), reassigned.get("recipientId"));
        assertNull(reassigned.get("acceptedAt"));
        TeamHandoffChange change = (TeamHandoffChange) ((List<?>) reassigned.get("responsibilityChanges")).getFirst();
        assertEquals(first.getId(), change.oldRecipientId);
        assertEquals("ACCEPTED", change.oldStatus);
        assertNotNull(change.oldAcceptedAt);
        assertThrows(BizException.class, () -> handoffs.review(id, first));
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var accept = pool.submit(() -> { start.await(); try { handoffs.accept(id, next); } catch (BizException ignored) {} return null; });
            var leave = pool.submit(() -> { start.await(); teams.leaveTeam(team.getId(), next.getId()); return null; });
            start.countDown();
            accept.get(10, java.util.concurrent.TimeUnit.SECONDS); leave.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        var closed = handoffs.get(id, owner);
        assertEquals("CLOSED", closed.get("status"));
        assertEquals(2, ((List<?>) closed.get("responsibilityChanges")).size());
    }

    @Test
    void downgradeSettlesUnfinishedHandoffsWithoutRemovingMember() {
        SysUser owner = user("owner"), first = user("first"), next = user("next");
        Team team = teams.createTeam("downgrade-" + UUID.randomUUID(), "", owner);
        join(team, owner, first, TeamRole.OPERATOR);
        join(team, owner, next, TeamRole.OPERATOR);
        Host host = host(team, owner);
        AgentSession session = session(host, owner);
        var r = report(session, host.getId(), "downgrade");
        long id = ((Number) handoffs.create(session.getId(), r.getReportId(), first.getId(),
            List.of("downgrade"), "检查磁盘", owner).get("id")).longValue();
        handoffs.accept(id, first);
        assertThrows(BizException.class, () -> teams.updateMemberRole(team.getId(), first.getId(),
            TeamRole.READONLY, owner.getId(), first.getId()));
        assertEquals(TeamRole.OPERATOR, teams.getUserRoleInTeam(team.getId(), first.getId()).orElseThrow());
        assertEquals("ACCEPTED", handoffs.get(id, first).get("status"));

        teams.updateMemberRole(team.getId(), first.getId(), TeamRole.READONLY, owner.getId(), next.getId());
        var reassigned = handoffs.get(id, next);
        assertEquals("PENDING", reassigned.get("status"));
        assertEquals(next.getId(), reassigned.get("recipientId"));
        assertNull(reassigned.get("acceptedAt"));
        assertThrows(BizException.class, () -> handoffs.review(id, first));
        teams.updateMemberRole(team.getId(), next.getId(), TeamRole.READONLY, owner.getId());
        var closed = handoffs.get(id, next);
        assertEquals("CLOSED", closed.get("status"));
        assertEquals(2, ((List<?>) closed.get("responsibilityChanges")).size());
    }

    @Test
    void rejectsOtherSessionsReportsAndMixedHostEvidence() {
        SysUser alice = user("alice"), bob = user("bob");
        Team team = teams.createTeam("handoff-" + UUID.randomUUID(), "", alice);
        join(team, alice, bob, TeamRole.OPERATOR);
        Host h = host(team, alice); AgentSession first = session(h, alice); AgentSession second = session(h, alice);
        AgentEvent.Report firstReport = report(first, h.getId(), "first");
        assertThrows(BizException.class, () -> handoffs.options(second.getId(), firstReport.getReportId(), alice));
        AgentEvent.Report mixed = report(second, h.getId() + 123, "other-host");
        assertThrows(BizException.class, () -> handoffs.options(second.getId(), mixed.getReportId(), alice));
        assertThrows(BizException.class, () -> handoffs.options(first.getId(), firstReport.getReportId(), bob));
    }

    @Test
    void longEvidenceMakesTruncationVisible() {
        SysUser alice = user("alice"), bob = user("bob");
        Team team = teams.createTeam("handoff-" + UUID.randomUUID(), "", alice);
        join(team, alice, bob, TeamRole.OPERATOR);
        Host host = host(team, alice); AgentSession session = session(host, alice);
        events.capture(session.getId(), new AgentEvent.ToolCall("long", "exec_command", "df -h", "排查", host.getId(), true));
        events.capture(session.getId(), new AgentEvent.ToolResult("long", "exec_command", 0, true, 1, "x".repeat(5000), "", null));
        AgentEvent.Report report = new AgentEvent.Report("high", "需检查", "df", "", "", false, List.of(), "");
        report.setHostId(host.getId()); events.capture(session.getId(), report);
        assertTrue(handoffs.options(session.getId(), report.getReportId(), alice).evidence().getFirst().stdout().contains("已截断"));
    }
}
