package com.aiops.team;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 团队高危操作审批的服务级测试（真库 H2，不走 mock）。
 *
 * <p>重点验证「双人审批」不可被绕过：不能自批、非管理员不能批、只读不能申请、
 * 过期不能批、非本团队主机不能申请。执行链路（SSH）在单测里连不到真机，
 * 所以凭据不可用时验证的是「状态与错误如实记录」而不是「命令真的跑了」。
 */
@SpringBootTest
@ActiveProfiles("test")
class TeamApprovalServiceTest {

    @Autowired TeamApprovalService service;
    @Autowired TeamApprovalRepository repo;
    @Autowired TeamService teamService;
    @Autowired TeamRepository teamRepo;
    @Autowired TeamMemberRepository memberRepo;
    @Autowired TeamInvitationRepository invitationRepo;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired HostService hostService;

    @BeforeEach
    void clean() {
        repo.deleteAll();
        invitationRepo.deleteAll();
        memberRepo.deleteAll();
        teamRepo.deleteAll();
        hostRepo.deleteAll();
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
        return teamService.createTeam("approval-team-" + UUID.randomUUID().toString().substring(0, 6),
            "test", owner);
    }

    private void join(Team team, SysUser inviter, SysUser invitee, TeamRole role) {
        TeamInvitation inv = teamService.inviteMember(team.getId(), invitee.getId(), role, inviter.getId());
        teamService.acceptInvitation(inv.getId(), invitee.getId());
    }

    /** 团队主机：凭据是假的，执行必然失败，但审批流程本身要能跑通。 */
    private Host host(Team team, SysUser owner) {
        Host h = new Host();
        h.setName("approval-host-" + UUID.randomUUID().toString().substring(0, 6));
        h.setHost("10.0.0.7");
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("not-a-valid-cipher");
        h.setCreatedBy(owner.getUsername());
        h.setTeamId(team.getId());
        return hostRepo.save(h);
    }

    @Test
    void containerRestartUsesDeploymentPolicyAtSubmitAndApprove() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval request = service.submit(t.getId(), h.getId(),
            "docker restart zops-qa-team-ui-web", "重启隔离验收容器", alice);
        TeamApproval result = service.approve(request.getId(), "已核对目标", bob);
        assertEquals(TeamApproval.STATUS_APPROVED, result.getStatus());
        assertNotNull(result.getExecError(), "本用例凭据无效，不应声称实际执行成功");
        assertEquals(400, assertThrows(BizException.class, () -> service.submit(t.getId(),
            h.getId(), "systemctl stop kubelet", "禁止修改集群核心组件", alice)).getCode());
        assertEquals(400, assertThrows(BizException.class, () -> service.submit(t.getId(),
            h.getId(), "docker run --privileged alpine", "禁止提权", alice)).getCode());
    }

    @Test
    void submit_createsPendingRequestAndNotifiesOtherAdmins() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);

        TeamApproval a = service.submit(t.getId(), h.getId(),
            "systemctl restart nginx", "配置已核对，需要平滑重启", alice);

        assertEquals(TeamApproval.STATUS_PENDING, a.getStatus());
        assertNotNull(a.getExpiresAt(), "申请必须带有效期");
        // 风险由护栏判定，不是前端传的
        assertTrue(List.of(TeamApproval.RISK_LOW, TeamApproval.RISK_MEDIUM, TeamApproval.RISK_HIGH)
            .contains(a.getRisk()));
        // 申请人自己能看见
        assertEquals(1, service.list(t.getId(), alice).size());
        // 另一名管理员也看得见，管理员待办计数为 1
        assertEquals(1, service.pendingCount(t.getId(), bob));
    }

    @Test
    void approve_cannotBeDoneByApplicantHimself() {
        SysUser alice = user("alice");
        Team t = team(alice);
        Host h = host(t, alice);
        TeamApproval a = service.submit(t.getId(), h.getId(), "systemctl restart nginx", "理由", alice);

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), null, alice));
        assertTrue(e.getMessage().contains("自己"), "必须说清为什么不能自批：" + e.getMessage());
    }

    @Test
    void approve_requiresTeamAdminRole() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        join(t, alice, carol, TeamRole.OPERATOR);
        Host h = host(t, alice);
        TeamApproval a = service.submit(t.getId(), h.getId(), "systemctl restart nginx", "理由", alice);

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), null, carol));
        assertTrue(e.getMessage().contains("管理员"));
    }

    @Test
    void readonlyMemberCannotSubmit() {
        SysUser alice = user("alice");
        SysUser viewer = user("viewer");
        Team t = team(alice);
        join(t, alice, viewer, TeamRole.READONLY);
        Host h = host(t, alice);

        assertThrows(BizException.class,
            () -> service.submit(t.getId(), h.getId(), "rm -rf /tmp/x", "理由", viewer));
    }

    @Test
    void hostFromAnotherTeamIsRejected() {
        SysUser alice = user("alice");
        Team t1 = team(alice);
        Team t2 = team(alice);
        Host foreign = host(t2, alice);

        BizException e = assertThrows(BizException.class,
            () -> service.submit(t1.getId(), foreign.getId(), "uptime", "理由", alice));
        assertTrue(e.getMessage().contains("不属于"), e.getMessage());
    }

    @Test
    void expiredRequestCannotBeApproved() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = service.submit(t.getId(), h.getId(), "systemctl restart nginx", "理由", alice);

        // 人为把有效期推到过去
        a.setExpiresAt(Instant.now().minusSeconds(60));
        repo.save(a);

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), null, bob));
        assertTrue(e.getMessage().contains("有效期"), e.getMessage());
        assertEquals(TeamApproval.STATUS_EXPIRED,
            repo.findById(a.getId()).orElseThrow().getStatus());
    }

    @Test
    void approve_recordsExecutionFailureInsteadOfClaimingSuccess() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = service.submit(t.getId(), h.getId(), "systemctl restart nginx", "理由", alice);

        TeamApproval approved = service.approve(a.getId(), "同意", bob);

        // 审批动作本身完成；执行因为凭据是假的必然失败，必须如实记录
        assertEquals(TeamApproval.STATUS_APPROVED, approved.getStatus());
        assertEquals(bob.getUsername(), approved.getReviewerName());
        assertNotNull(approved.getExecutedAt(), "批准后必须留下执行时间");
        assertNotNull(approved.getExecError(), "执行失败必须留下原因，不能静默");
    }

    @Test
    void reject_doesNotExecuteAndIsVisibleToApplicant() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = service.submit(t.getId(), h.getId(), "systemctl restart nginx", "理由", alice);

        TeamApproval rejected = service.reject(a.getId(), "今晚有发布会，不要动", bob);

        assertEquals(TeamApproval.STATUS_REJECTED, rejected.getStatus());
        assertEquals(bob.getId(), rejected.getReviewerId());
        assertEquals(bob.getUsername(), rejected.getReviewerName());
        assertEquals("今晚有发布会，不要动", rejected.getReviewNote());
        assertNotNull(rejected.getReviewedAt());
        assertEquals(null, rejected.getExecutedAt(), "拒绝的申请不能有执行时间");
        assertEquals(TeamApproval.STATUS_REJECTED,
            service.list(t.getId(), alice).get(0).getStatus());
    }

    @Test
    void hardBlockedCommandIsRejectedAtSubmit() {
        SysUser alice = user("alice");
        Team t = team(alice);
        Host h = host(t, alice);

        // $(...) 这类命令替换是护栏的硬底线，审批也不能放行
        assertThrows(BizException.class,
            () -> service.submit(t.getId(), h.getId(), "echo $(rm -rf /)", "理由", alice));
    }

    @Test
    void blankReasonIsRejected() {
        SysUser alice = user("alice");
        Team t = team(alice);
        Host h = host(t, alice);

        assertThrows(BizException.class,
            () -> service.submit(t.getId(), h.getId(), "uptime", "   ", alice));
    }
}
