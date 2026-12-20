package com.aiops.team;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.collaboration.CollaborationService;
import com.aiops.collaboration.ResourceLockRepository;
import com.aiops.collaboration.ResourceType;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 企业版团队协作的端到端服务测试。
 *
 * <p>覆盖：邀请确认流程、团队共享主机可见性与角色权限、资源锁冲突、
 * 按团队筛选审计。全部接真库（H2 内存库），不走 mock。
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.aiops.team.TeamCollaborationIntegrationTest$CountQueries")
@ActiveProfiles("test")
class TeamCollaborationIntegrationTest {

    @Autowired TeamService teamService;
    @Autowired TeamRepository teamRepo;
    @Autowired TeamMemberRepository memberRepo;
    @Autowired TeamInvitationRepository invitationRepo;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired HostService hostService;
    @Autowired CollaborationService collaborationService;
    @Autowired ResourceLockRepository lockRepo;
    @Autowired AuditRepositories.AuditRepo auditRepo;
    @Autowired AuditQueryService auditQueryService;
    @Autowired TeamController teamController;
    @Autowired TeamApprovalRepository approvalRepo;
    @Autowired com.aiops.user.UserService accounts;

    @Test
    void ownerCanRetireOnlyAfterDissolutionAndCannotCreateAgain() {
        SysUser owner = user("owner");
        Team active = teamService.createTeam("owned-" + UUID.randomUUID(), "", owner);
        var blocked = assertThrows(BizException.class, () -> accounts.delete(owner.getId(), "admin"));
        assertTrue(blocked.getMessage().contains(active.getName()));
        assertEquals(1, userRepo.findById(owner.getId()).orElseThrow().getStatus());
        teamService.deleteTeam(active.getId(), owner.getId());
        accounts.delete(owner.getId(), "admin");
        assertThrows(BizException.class, () -> teamService.createTeam("stale-" + UUID.randomUUID(), "", owner));
        assertEquals(SysUser.STATUS_RETIRED, userRepo.findById(owner.getId()).orElseThrow().getStatus());
    }

    @Test
    void concurrentTeamCreationAndRetirementCannotStrandOwnership() throws Exception {
        SysUser owner = user("racer");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var create = pool.submit(() -> {
                start.await();
                try { team(owner); return true; }
                catch (BizException expected) { return false; }
            });
            var retire = pool.submit(() -> {
                start.await();
                try { accounts.delete(owner.getId(), "admin"); return true; }
                catch (BizException expected) { return false; }
            });
            start.countDown();
            boolean created = create.get(10, TimeUnit.SECONDS);
            assertEquals(!created, retire.get(10, TimeUnit.SECONDS));
            assertEquals(created ? 1 : 0, teamRepo.findByOwnerId(owner.getId()).size());
            assertEquals(created ? 1 : SysUser.STATUS_RETIRED, userRepo.findById(owner.getId()).orElseThrow().getStatus());
        }
    }

    @BeforeEach
    void clean() {
        approvalRepo.deleteAll();
        lockRepo.deleteAll();
        invitationRepo.deleteAll();
        memberRepo.deleteAll();
        teamRepo.deleteAll();
        hostRepo.deleteAll();
        auditRepo.deleteAll();
    }

    private SysUser user(String prefix) {
        SysUser u = new SysUser();
        u.setUsername(prefix + "-" + UUID.randomUUID().toString().substring(0, 8));
        u.setPassword("x");
        u.setNickname(prefix);
        u.setRole(SysUser.ROLE_USER);
        u.setStatus(1);
        return userRepo.save(u);
    }

    private Team team(SysUser owner) {
        return teamService.createTeam("team-" + UUID.randomUUID().toString().substring(0, 8),
                "integration", owner);
    }

    private void join(Team team, SysUser inviter, SysUser invitee, TeamRole role) {
        TeamInvitation inv = teamService.inviteMember(team.getId(), invitee.getId(),
                role, inviter.getId());
        teamService.acceptInvitation(inv.getId(), invitee.getId());
    }

    private Host host(Team team, SysUser owner) {
        Host h = new Host();
        h.setName("it-host-" + UUID.randomUUID().toString().substring(0, 6));
        h.setHost("team-" + team.getId() + ".example.invalid");
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("enc");
        h.setCreatedBy(owner.getUsername());
        h.setTeamId(team.getId());
        return hostRepo.save(h);
    }

    @Test
    void invitation_requiresAcceptanceBeforeMembership() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);

        TeamInvitation inv = teamService.inviteMember(t.getId(), bob.getId(),
                TeamRole.OPERATOR, alice.getId());

        assertEquals(TeamInvitation.STATUS_PENDING, inv.getStatus());
        assertFalse(memberRepo.existsByTeamIdAndUserId(t.getId(), bob.getId()),
                "未接受邀请前不能成为成员");
        assertEquals(1, teamService.getMyPendingInvitations(bob.getId()).size());
        // 重复邀请会被拦
        assertThrows(BizException.class, () -> teamService.inviteMember(
                t.getId(), bob.getId(), TeamRole.OPERATOR, alice.getId()));

        Long teamId = teamService.acceptInvitation(inv.getId(), bob.getId());

        assertEquals(t.getId(), teamId);
        assertTrue(memberRepo.existsByTeamIdAndUserId(t.getId(), bob.getId()));
        assertEquals(TeamRole.OPERATOR,
                teamService.getUserRoleInTeam(t.getId(), bob.getId()).orElseThrow());
        assertEquals(0, teamService.getMyPendingInvitations(bob.getId()).size());
    }

    @Test
    void invitation_canBeRejected() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        TeamInvitation inv = teamService.inviteMember(t.getId(), bob.getId(),
                TeamRole.READONLY, alice.getId());

        teamService.rejectInvitation(inv.getId(), bob.getId());

        assertFalse(memberRepo.existsByTeamIdAndUserId(t.getId(), bob.getId()));
        assertTrue(invitationRepo.findById(inv.getId())
                .map(i -> TeamInvitation.STATUS_REJECTED.equals(i.getStatus()))
                .orElse(false));
    }

    @Test
    void invitation_repeatedRejectionAndRejoiningPreserveHistory() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        for (int i = 0; i < 2; i++) {
            TeamInvitation inv = teamService.inviteMember(t.getId(), bob.getId(), TeamRole.OPERATOR, alice.getId());
            teamService.rejectInvitation(inv.getId(), bob.getId());
        }
        for (int i = 0; i < 2; i++) {
            TeamInvitation inv = teamService.inviteMember(t.getId(), bob.getId(), TeamRole.OPERATOR, alice.getId());
            teamService.acceptInvitation(inv.getId(), bob.getId());
            teamService.removeMember(t.getId(), bob.getId(), alice.getId());
        }
        assertEquals(4, invitationRepo.findAll().stream().filter(i -> i.getTeamId().equals(t.getId())).count());
    }

    @Test
    void invitation_acceptAndCancelHaveOneConsistentOutcome() throws Exception {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        TeamInvitation inv = teamService.inviteMember(t.getId(), bob.getId(), TeamRole.OPERATOR, alice.getId());
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var accepted = executor.submit(() -> {
                start.await();
                try { teamService.acceptInvitation(inv.getId(), bob.getId()); return true; }
                catch (BizException e) { return false; }
            });
            var canceled = executor.submit(() -> {
                start.await();
                try { teamService.cancelInvitation(inv.getId(), alice.getId()); return true; }
                catch (BizException e) { return false; }
            });
            start.countDown();
            boolean didAccept = accepted.get(10, TimeUnit.SECONDS);
            boolean didCancel = canceled.get(10, TimeUnit.SECONDS);
            assertTrue(didAccept ^ didCancel, "接受和撤回必须只有一个成功");
            TeamInvitation result = invitationRepo.findById(inv.getId()).orElseThrow();
            assertEquals(didAccept ? TeamInvitation.STATUS_ACCEPTED : TeamInvitation.STATUS_CANCELED, result.getStatus());
            assertEquals(didAccept, memberRepo.existsByTeamIdAndUserId(t.getId(), bob.getId()));
        }
    }

    @Test
    void concurrentHostCreationAndDissolutionNeverLeaveAnOrphan() throws Exception {
        SysUser alice = user("alice");
        Team t = team(alice);
        HostService.HostRequest request = new HostService.HostRequest("并发主机", "10.0.0.28", 22, "root", "password", "");
        request.setTeamId(t.getId());
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var create = executor.submit(() -> {
                start.await();
                try { hostService.create(request, alice.getUsername()); return true; }
                catch (BizException e) { assertTrue(e.getMessage().contains("解散"), e.getMessage()); return false; }
            });
            var dissolve = executor.submit(() -> {
                start.await();
                try { teamService.deleteTeam(t.getId(), alice.getId()); return true; }
                catch (BizException e) { assertTrue(e.getMessage().contains("主机"), e.getMessage()); return false; }
            });
            start.countDown();
            boolean created = create.get(10, TimeUnit.SECONDS);
            boolean dissolved = dissolve.get(10, TimeUnit.SECONDS);
            assertTrue(created ^ dissolved, "加主机与解散必须互斥");
            assertEquals(created ? 1 : 0, hostRepo.countByTeamId(t.getId()));
            assertEquals(dissolved, teamService.getUserRoleInTeam(t.getId(), alice.getId()).isEmpty());
        }
    }

    @Test
    void teamHosts_areVisibleAndPermissionedByRole() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        SysUser dave = user("dave");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);
        join(t, alice, carol, TeamRole.READONLY);
        Host h = host(t, alice);

        assertTrue(hostService.listVisible(bob.getUsername()).stream()
                .anyMatch(x -> x.getId().equals(h.getId())), "运维成员能看到共享主机");
        assertTrue(hostService.listVisible(carol.getUsername()).stream()
                .anyMatch(x -> x.getId().equals(h.getId())), "只读成员能看到共享主机");
        assertFalse(hostService.listVisible(dave.getUsername()).stream()
                .anyMatch(x -> x.getId().equals(h.getId())), "非成员看不到共享主机");

        assertDoesNotThrow(() -> hostService.assertCanUse(h, bob.getUsername()));
        assertThrows(BizException.class,
                () -> hostService.assertCanManageHost(h, bob.getUsername()),
                "运维不能修改团队主机");
        assertDoesNotThrow(() -> hostService.assertCanView(h, carol.getUsername()));
        assertThrows(BizException.class,
                () -> hostService.assertCanUse(h, carol.getUsername()),
                "只读不能使用团队主机");
        assertThrows(BizException.class,
                () -> hostService.assertCanView(h, dave.getUsername()));
    }

    @Test
    void resourceLock_blocksSecondUserUntilOwnerReleases() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);
        Host h = host(t, alice);

        assertTrue(collaborationService.tryLock(ResourceType.HOST, h.getId(),
                alice.getId(), alice.getUsername(), "正在诊断"));
        assertFalse(collaborationService.tryLock(ResourceType.HOST, h.getId(),
                bob.getId(), bob.getUsername(), "正在诊断"));
        assertTrue(collaborationService.getLock(ResourceType.HOST, h.getId()).isPresent());

        collaborationService.unlock(ResourceType.HOST, h.getId(), bob.getId());
        assertTrue(collaborationService.getLock(ResourceType.HOST, h.getId()).isPresent(),
                "非持锁人不能释放别人的锁");

        collaborationService.unlock(ResourceType.HOST, h.getId(), alice.getId());
        assertTrue(collaborationService.getLock(ResourceType.HOST, h.getId()).isEmpty());
    }

    @Test
    void audit_canBeFilteredByTeamHost() {
        SysUser alice = user("alice");
        Team t = team(alice);
        Team other = team(alice);
        Host h = host(t, alice);

        auditQueryService.record(h.getId(), alice.getUsername(), "df -h", CommandAudit.SOURCE_AGENT,
                true, null, 0, null, null, 5);

        h.setTeamId(other.getId());
        hostRepo.saveAndFlush(h);
        auditQueryService.record(h.getId(), alice.getUsername(), "free -m", CommandAudit.SOURCE_AGENT,
                true, null, 0, null, null, 5);

        AuditQueryService.Filters filters = new AuditQueryService.Filters(
                null, null, null, null, null, null, null);
        filters.setTeamId(t.getId());
        long matched = auditQueryService.query(alice.getUsername(), true, filters, 0, 20).getTotal();

        AuditQueryService.Filters otherFilters = new AuditQueryService.Filters(
                null, null, null, null, null, null, null);
        otherFilters.setTeamId(other.getId());
        long notMatched = auditQueryService.query(alice.getUsername(), true,
                otherFilters, 0, 20).getTotal();

        assertEquals(1, matched);
        assertEquals(1, notMatched);
        assertEquals("df -h", auditQueryService.query(alice.getUsername(), true, filters, 0, 20).getItems().getFirst().getCommand());
        assertEquals("free -m", auditQueryService.query(alice.getUsername(), true, otherFilters, 0, 20).getItems().getFirst().getCommand());
    }

    public static final class CountQueries implements org.hibernate.resource.jdbc.spi.StatementInspector {
        static final ThreadLocal<int[]> count = new ThreadLocal<>();
        @Override public String inspect(String sql) {
            var scope = count.get();
            if (scope != null) scope[0]++;
            return sql;
        }
    }

    private static void measure(String name, int budget, Runnable read) {
        read.run();
        int[] count = {0};
        long[] times = new long[5];
        CountQueries.count.set(count);
        try {
            for (int i = 0; i < times.length; i++) {
                var start = System.nanoTime();
                read.run();
                times[i] = System.nanoTime() - start;
            }
        } finally { CountQueries.count.remove(); }
        java.util.Arrays.sort(times);
        System.out.println("TEAM_READ " + name + " statements=" + count[0]/times.length + " ns=" + java.util.Arrays.toString(times));
        assertTrue(count[0] > 0 && count[0] <= budget * times.length, name + " queries: " + count[0]);
    }

    @Test void onlyCurrentMembersCanReadDetailsAndArchivedTeamsDoNotGrantAccess() {
        SysUser owner = user("lead"), other = user("other");
        var t = team(owner);
        var req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, other.getUsername());
        assertEquals(403, assertThrows(BizException.class, () -> teamController.getTeam(t.getId(), req)).getCode());
        join(t, owner, other, TeamRole.READONLY);
        var member = teamController.getTeam(t.getId(), req).getData().members().stream()
            .filter(m -> m.userId().equals(other.getId())).findFirst().orElseThrow();
        assertEquals(other.getUsername(), member.username());
        assertEquals(other.getNickname(), member.nickname());
        assertEquals("READONLY", member.role());
        assertTrue(teamService.isAdminOfAnyTeam(owner.getId()));
        assertFalse(teamService.isAdminOfAnyTeam(other.getId()));
        teamService.deleteTeam(t.getId(), owner.getId());
        assertFalse(teamService.isAdminOfAnyTeam(owner.getId()));
        assertTrue(teamController.getMyTeams(req).getData().isEmpty());
        assertEquals("READONLY", teamController.archivedTeams(req).getData().getFirst().myRole());
        assertEquals(403, assertThrows(BizException.class, () -> teamController.getTeam(t.getId(), req)).getCode());
    }

    @Test void teamReadsStayBoundedAndPreserveDistinctPeopleAndRoles() {
        SysUser owner = user("owner"), member = user("member"), pending = user("pending");
        member.setLastLoginAt(java.time.Instant.now());
        userRepo.saveAndFlush(member);
        host(team(pending), pending);
        var req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, member.getUsername());
        assertEquals(0, teamController.overview(req).getData().teamCount());
        var invited = new MockHttpServletRequest();
        invited.setAttribute(AuthInterceptor.ATTR_USERNAME, pending.getUsername());
        int size = 24;
        var groups = new java.util.ArrayList<Team>();
        for (int i = 0; i < size; i++) {
            Team group = team(owner);
            groups.add(group);
            join(group, owner, member, i % 2 == 0 ? TeamRole.OPERATOR : TeamRole.READONLY);
            if (i > 0) join(groups.getFirst(), owner, user("more"), TeamRole.READONLY);
            teamService.inviteMember(group.getId(), pending.getId(), TeamRole.READONLY, owner.getId());
            if (i % 3 != 0) {
                var h = host(group, owner);
                if (i % 3 == 1) collaborationService.tryLock(ResourceType.HOST, h.getId(),
                    owner.getId(), owner.getUsername(), "test");
            }
        }
        var role = new java.util.HashMap<Long, String>();
        for (int i = 0; i < size; i++) role.put(groups.get(i).getId(), i % 2 == 0 ? "OPERATOR" : "READONLY");
        measure("mine", 2, () -> {
            var result = teamController.getMyTeams(req).getData();
            assertEquals(size, result.size());
            for (var row : result) assertEquals(role.get(row.id()), row.myRole());
        });
        measure("overview", 4, () -> {
            var v = teamController.overview(req).getData();
            assertEquals(size, v.teamCount());
            assertEquals(size + 1, v.memberCount());
            assertEquals(1, v.onlineCount());
            assertEquals(16, v.hostCount());
            assertEquals(8, v.occupiedCount());
            for (var row : v.teams()) {
                assertEquals(role.get(row.id()), row.myRole());
                assertEquals(1, row.recentLoginCount());
                assertEquals(groups.getFirst().getId().equals(row.id()) ? size + 1 : 2, row.memberCount());
            }
        });
        measure("detail", 3, () -> {
            var details = teamController.getTeam(groups.getFirst().getId(), req).getData();
            assertEquals(size + 1, details.members().size());
        });
        measure("invites", 5, () -> {
            var list = teamController.myInvitations(invited).getData();
            assertEquals(size, list.size());
            for (var row : list) {
                assertEquals(owner.getUsername(), row.inviterName());
                assertEquals(pending.getUsername(), row.inviteeName());
                assertTrue(role.containsKey(row.teamId()));
            }
        });
    }

    @Test
    void overview_countsTeamsHostsAndOccupiedHosts() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);
        Host h = host(t, alice);
        collaborationService.tryLock(ResourceType.HOST, h.getId(),
                bob.getId(), bob.getUsername(), "正在诊断");

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, alice.getUsername());
        TeamController.TeamOverviewView view = teamController.overview(req).getData();

        assertEquals(1, view.teamCount());
        assertEquals(2, view.memberCount());
        assertEquals(1, view.hostCount());
        assertEquals(1, view.occupiedCount());
    }

    @Test
    void defaultTeam_isPersistedWithNarrowUpdate() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);

        userRepo.updateDefaultTeam(bob.getId(), t.getId());

        assertEquals(t.getId(), userRepo.findById(bob.getId()).orElseThrow().getDefaultTeamId());
    }

    @Test
    void dissolutionRequiresNoAssetsOrUnfinishedApprovalsAndPreservesHistory() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);
        userRepo.updateDefaultTeam(bob.getId(), t.getId());
        Host h = host(t, alice);
        TeamApproval approval = new TeamApproval();
        approval.setTeamId(t.getId()); approval.setApplicantId(bob.getId());
        approval.setApplicantName(bob.getUsername()); approval.setHostId(h.getId());
        approval.setHostName(h.getName()); approval.setCommand("uptime"); approval.setReason("检查");
        approval = approvalRepo.save(approval);
        Long approvalId = approval.getId();
        var invitation = teamService.inviteMember(t.getId(), user("charlie").getId(), TeamRole.READONLY, alice.getId());

        var dependencies = teamService.dissolutionDependencies(t.getId(), alice.getId());
        assertEquals(h.getId(), dependencies.hostItems().getFirst().id());
        assertEquals(approvalId, dependencies.approvalItems().getFirst().id());
        assertThrows(BizException.class, () -> teamService.dissolutionDependencies(t.getId(), bob.getId()));

        BizException blocked = assertThrows(BizException.class, () -> teamService.deleteTeam(t.getId(), alice.getId()));
        assertTrue(blocked.getMessage().contains("主机"));
        assertTrue(blocked.getMessage().contains("申请"));
        h.setTeamId(null); hostRepo.saveAndFlush(h);
        assertThrows(BizException.class, () -> teamService.deleteTeam(t.getId(), alice.getId()));
        approval.setStatus(TeamApproval.STATUS_APPROVED); approvalRepo.saveAndFlush(approval);
        teamService.deleteTeam(t.getId(), alice.getId());

        assertTrue(teamService.getUserTeams(bob.getId()).isEmpty());
        assertTrue(teamService.getUserRoleInTeam(t.getId(), bob.getId()).isEmpty());
        assertEquals(null, userRepo.findById(bob.getId()).orElseThrow().getDefaultTeamId());
        assertTrue(approvalRepo.findById(approvalId).isPresent());
        assertEquals(TeamInvitation.STATUS_CANCELED, invitationRepo.findById(invitation.getId()).orElseThrow().getStatus());
    }

    @Test
    void removalClearsOnlyTheRemovedTeamsDefault() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.OPERATOR);
        userRepo.updateDefaultTeam(bob.getId(), t.getId());
        teamService.removeMember(t.getId(), bob.getId(), alice.getId());
        assertEquals(null, userRepo.findById(bob.getId()).orElseThrow().getDefaultTeamId());
    }
}
