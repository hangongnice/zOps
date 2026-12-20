package com.aiops.notice;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.Team;
import com.aiops.team.TeamRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:notice_scope;MODE=MySQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TeamNoticeScopeIntegrationTest {
    @Autowired NoticeService notices;
    @Autowired TeamService teams;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.NoticeRepo repo;
    @Autowired SystemConfigService config;
    @Autowired TeamRepository teamRepo;

    @Autowired TeamInboxController inbox;

    private org.springframework.mock.web.MockHttpServletRequest request(SysUser u) {
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setAttribute(com.aiops.security.AuthInterceptor.ATTR_USER, u);
        return req;
    }

    @Test
    void receiptsSurvivePersonalRemovalButNotRejoining() throws Exception {
        var owner=user("boss");
        var member=user("operator");
        long team=joinTeam(owner,member).getId();
        var admin=request(owner);
        var me=request(member);
        var draft=new TeamInboxController.Draft("窗口","维护",true,List.of(member.getId()),"receipt-01");
        assertThrows(com.aiops.common.BizException.class,()->inbox.publish(team,draft,me));
        var posted=inbox.publish(team,draft,admin).getData();
        assertEquals(posted,inbox.publish(team,draft,admin).getData());
        assertEquals(1,inbox.tasks(team,"POST",null,me).getData().total());
        var message=notices.list(member.getId()).getFirst();
        notices.markAllRead(member.getId());
        assertNull(inbox.receipts(team,posted.id(),admin).getData().getFirst().openedAt());
        notices.deleteForUser(member.getId(),message.getId());
        assertEquals(1,inbox.tasks(team,null,null,me).getData().total());
        assertFalse(inbox.respond(team,posted.id(),"open",me).getData().confirmed());
        assertTrue(inbox.respond(team,posted.id(),"confirm",me).getData().confirmed());
        var receipt=inbox.receipts(team,posted.id(),admin).getData();
        inbox.respond(team,posted.id(),"confirm",me);
        assertEquals(receipt,inbox.receipts(team,posted.id(),admin).getData());
        assertEquals(0,inbox.tasks(team,null,null,me).getData().total());
        var next=inbox.publish(team,new TeamInboxController.Draft("窗口2","维护",true,null,"receipt-02"),admin).getData();
        teams.removeMember(team,member.getId(),owner.getId());
        var invitation=teams.inviteMember(team,member.getId(),TeamRole.OPERATOR,owner.getId());
        assertEquals(1,inbox.tasks(null,"INVITE",null,me).getData().total());
        teams.acceptInvitation(invitation.getId(),member.getId());
        assertThrows(com.aiops.common.BizException.class,()->inbox.respond(team,next.id(),"confirm",me));
        assertTrue(notices.list(member.getId()).isEmpty());
        inbox.revoke(team,next.id(),admin);
        assertThrows(com.aiops.common.BizException.class,()->inbox.respond(team,next.id(),"confirm",admin));
    }

    @Test
    void filterPrecedesPaginationAndMarkingUsesSnapshot() {
        var owner=user("owner");
        var member=user("reader");
        long team=joinTeam(owner,member).getId();
        notices.pushTeamText(member.getId(),team,"target%_","msg","TEAM_WORK");
        for(int i=0;i<55;i++) notices.pushText(member.getId(),"targetX"+i,"msg","SYSTEM");
        var filter=new InboxFilter(team,null,"work",true,"%_");
        var page=notices.filtered(member.getId(),filter,null);
        assertEquals(1,page.size());
        notices.pushTeamText(member.getId(),team,"target%_","msg","TEAM_WORK");
        assertEquals(1,notices.readMatching(member.getId(),filter,page.getFirst().getId()));
        assertEquals(1,notices.matched(member.getId(),filter,Long.MAX_VALUE));
        assertEquals(56,notices.unread(member.getId()));
    }

    @BeforeEach
    void teamMode() {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
    }

    private SysUser user(String name) {
        SysUser u = new SysUser(); u.setUsername(name + UUID.randomUUID().toString().substring(0, 8));
        u.setPassword("x"); u.setRole(SysUser.ROLE_USER); u.setStatus(1);
        return users.save(u);
    }

    private Team joinTeam(SysUser owner, SysUser member) {
        var team = teams.createTeam("notice-" + UUID.randomUUID(), "", owner);
        var invitation = teams.inviteMember(team.getId(), member.getId(), TeamRole.OPERATOR, owner.getId());
        teams.acceptInvitation(invitation.getId(), member.getId());
        return team;
    }

    private AppNotice history(SysUser user, String title, String type) {
        AppNotice notice = new AppNotice();
        notice.setUserId(user.getId());
        notice.setTitle(title);
        notice.setContent("历史消息");
        notice.setType(type);
        return repo.save(notice);
    }

    private void assertVisible(SysUser user, String... titles) {
        Set<String> expected = Set.of(titles);
        List<List<AppNotice>> results = List.of(
            notices.list(user.getId()),
            notices.page(user.getId(), null, 50),
            notices.listForUser(user.getId(), null, 50),
            notices.listForUser(user.getId(), 0, 50)
        );
        for (List<AppNotice> rows : results) {
            assertEquals(expected, Set.copyOf(rows.stream().map(AppNotice::getTitle).toList()));
        }
        assertEquals(expected.size(), notices.unread(user.getId()));
    }

    @Test
    void teamNoticesAndUnreadCountsFollowMembership() {
        SysUser owner = user("owner"), member = user("member");
        var team = teams.createTeam("notice-" + UUID.randomUUID(), "", owner);
        var invitation = teams.inviteMember(team.getId(), member.getId(), TeamRole.OPERATOR, owner.getId());
        teams.acceptInvitation(invitation.getId(), member.getId());
        notices.pushTeamText(member.getId(), team.getId(), "团队审批", "命令详情", AppNotice.TYPE_TEAM_APPROVAL);
        history(member, "旧审批", AppNotice.TYPE_TEAM_APPROVAL);
        notices.pushText(member.getId(), "旧告警", "无法确认范围的历史内容", "alert");
        notices.pushText(member.getId(), "个人消息", "个人内容", "SYSTEM");
        assertEquals(2, notices.unread(member.getId()));
        assertEquals(2, notices.listForUser(member.getId(), null, 50).size());
        teams.removeMember(team.getId(), member.getId(), owner.getId());
        assertEquals(1, notices.unread(member.getId()));
        assertEquals("个人消息", notices.listForUser(member.getId(), null, 50).getFirst().getTitle());
    }

    @Test
    void personalModeHidesHistoricalDeployMessagesAndTheirUnreadCount() {
        SysUser owner = user("owner"), member = user("member");
        joinTeam(owner, member);
        var oldGrant = history(member, "部署权限已批准", AppNotice.TYPE_DEPLOY_GRANT);
        notices.pushText(member.getId(), "个人巡检通知", "巡检结果", "SYSTEM");
        assertVisible(member, "部署权限已批准", "个人巡检通知");

        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        assertVisible(member, "个人巡检通知");
        assertEquals(0, repo.findById(oldGrant.getId()).orElseThrow().getRead());

        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        assertVisible(member, "部署权限已批准", "个人巡检通知");
    }

    @Test
    void historicalDeployMessagesRequireMembershipInAnActiveTeam() {
        SysUser owner = user("owner"), member = user("member");
        history(member, "部署权限已批准", AppNotice.TYPE_DEPLOY_GRANT);
        notices.pushText(member.getId(), "个人消息", "个人内容", "SYSTEM");
        assertVisible(member, "个人消息");

        var team = joinTeam(owner, member);
        assertVisible(member, "部署权限已批准", "个人消息");
        teams.removeMember(team.getId(), member.getId(), owner.getId());
        assertVisible(member, "个人消息");

        var invitation = teams.inviteMember(team.getId(), member.getId(), TeamRole.OPERATOR, owner.getId());
        teams.acceptInvitation(invitation.getId(), member.getId());
        team.setDissolvedAt(Instant.now());
        teamRepo.save(team);
        assertVisible(member, "个人消息");
    }

    @Test
    void approvalMessagesAreOnlySentToCurrentTeamMembersInTeamMode() {
        SysUser owner = user("owner"), member = user("member"), outsider = user("outsider");
        var team = joinTeam(owner, member);
        notices.pushText(outsider.getId(), "部署权限已批准", "永久", AppNotice.TYPE_DEPLOY_GRANT);
        assertTrue(repo.findTop50ByUserIdOrderByCreatedAtDesc(outsider.getId()).isEmpty());

        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        notices.pushText(member.getId(), "部署权限已批准", "永久", AppNotice.TYPE_DEPLOY_GRANT);
        notices.pushTeamText(member.getId(), team.getId(), "团队审批", "命令", AppNotice.TYPE_TEAM_APPROVAL);
        assertTrue(repo.findTop50ByUserIdOrderByCreatedAtDesc(member.getId()).isEmpty());

        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        notices.pushText(member.getId(), "部署权限已批准", "永久", AppNotice.TYPE_DEPLOY_GRANT);
        notices.pushTeamText(member.getId(), team.getId(), "团队审批", "命令", AppNotice.TYPE_TEAM_APPROVAL);
        assertVisible(member, "部署权限已批准", "团队审批");

        teams.createTeam("other-" + UUID.randomUUID(), "", outsider);
        notices.pushTeamText(outsider.getId(), team.getId(), "其他团队审批", "命令", AppNotice.TYPE_TEAM_APPROVAL);
        notices.pushText(member.getId(), "无团队归属的新审批", "命令", AppNotice.TYPE_TEAM_APPROVAL);
        assertTrue(repo.findTop50ByUserIdOrderByCreatedAtDesc(outsider.getId()).isEmpty());

        teams.removeMember(team.getId(), member.getId(), owner.getId());
        notices.pushText(member.getId(), "新部署授权", "永久", AppNotice.TYPE_DEPLOY_GRANT);
        notices.pushTeamText(member.getId(), team.getId(), "新团队审批", "命令", AppNotice.TYPE_TEAM_APPROVAL);
        assertEquals(2, repo.findTop50ByUserIdOrderByCreatedAtDesc(member.getId()).size());
        assertVisible(member);
    }
}
