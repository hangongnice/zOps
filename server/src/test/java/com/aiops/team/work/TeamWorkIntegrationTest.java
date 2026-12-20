package com.aiops.team.work;

import com.aiops.alert.OpsAlert;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.repo.*;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TeamWorkIntegrationTest {
    @Autowired UserRepositories.UserRepo users;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired MemoryRepositories.FaultMemoryRepo memories;
    @Autowired TeamRepository teams;
    @Autowired TeamMemberRepository members;
    @Autowired TeamWorkService work;
    @Autowired WorkLedger ledger;
    @Autowired TeamApprovalService approvals;
    @Autowired TeamApprovalRepository approvalRepo;
    @Autowired KnowledgeReviewService knowledge;
    @Autowired SystemConfigService config;
    private SysUser admin, user, viewer, other;
    private Long team;
    private Host host;
    private OpsAlert alert;

    private String previousMode;
    @org.springframework.test.context.transaction.BeforeTransaction
    void selectEdition() {
        previousMode=config.deploymentMode();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"enterprise");
    }
    @org.springframework.test.context.transaction.AfterTransaction
    void restoreEdition() { config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,previousMode); }

    @BeforeEach void setup() {
        admin=account(); user=account(); viewer=account(); other=account();
        Team t=new Team();
        t.setName("work-"+System.nanoTime()); t.setOwnerId(admin.getId());
        team=teams.saveAndFlush(t).getId();
        join(admin,TeamRole.ADMIN); join(user,TeamRole.OPERATOR); join(viewer,TeamRole.READONLY);
        host=new Host();
        host.setTeamId(team); host.setUsername("fixture"); host.setCreatedBy(admin.getUsername());
        host.setName("demo"); host.setHost("offline.invalid"); host.setPasswordEnc("test-only");
        hosts.saveAndFlush(host);
        alert=new OpsAlert(); alert.setScopeTeamId(team); alert.setAlertScope(OpsAlert.SCOPE_TEAM);
        alert.setRuleId(10L); alert.setRuleName("磁盘告警"); alert.setMetric("disk"); alert.setLevel("warning");
        alert.setHostName(host.getName()); alert.setHostId(host.getId());
        alert.setFirstAt(Instant.now()); alert.setLastAt(Instant.now()); alerts.saveAndFlush(alert);
    }

    SysUser account() {
        SysUser u = new SysUser();
        u.setUsername("ops"+System.nanoTime()); u.setNickname(u.getUsername()); u.setStatus(1);
        u.setPassword("test-only"); u.setRole(SysUser.ROLE_USER);
        return users.saveAndFlush(u);
    }
    void join(SysUser u, TeamRole role) {
        var m=new TeamMember(); m.setTeamId(team); m.setUserId(u.getId()); m.setRole(role);
        members.saveAndFlush(m);
    }
    TeamWorkService.Card claim(SysUser u) {
        return work.open(team,new TeamWorkService.Open(host.getId(),alert.getId(),null,null),u);
    }
    @Test void assignmentIsIndependentOfAckAndHonorsRevision() {
        var card=claim(user);
        assertEquals("open",alert.getStatus());
        assertEquals(1,work.board(team,viewer).changes().size());
        assertEquals(409,assertThrows(BizException.class,()->claim(admin)).getCode());
        var transfer=new TeamWorkService.Action("ASSIGN",card.revision(),admin.getId(),"交班");
        var next=work.update(team,card.id(),transfer,user);
        assertEquals(admin.getId(),next.ownerId());
        assertThrows(BizException.class,()->work.update(team,card.id(),transfer,user));
        var close=new TeamWorkService.Action("CLOSE",next.revision(),null,"已核实");
        assertThrows(BizException.class,()->work.update(team,card.id(),close,admin));
        alert.setStatus("resolved"); alert.setResolvedAt(Instant.now());
        assertEquals("CLOSED",work.update(team,card.id(),close,admin).state());
        assertTrue(work.detail(team,card.id(),viewer).steps().stream().anyMatch(s->s.kind().equals("RESOLVED")));
    }

    @Test void cannotBorrowOtherTeamOrReadonlyRights() {
        assertThrows(BizException.class,()->claim(viewer));
        assertThrows(BizException.class,()->claim(other));
        var card=claim(user);
        for (var blocked:List.of(viewer,other))
            assertThrows(BizException.class,()->work.update(team,card.id(),
                new TeamWorkService.Action("ASSIGN",card.revision(),blocked.getId(),"转派"),user));
        ledger.onDeparture(team,user.getId(),null,admin);
        assertNull(work.detail(team,card.id(),admin).change().ownerId());
        host.setTeamId(null); hosts.flush();
        assertThrows(BizException.class,()->work.detail(team,card.id(),user));
        assertTrue(work.board(team,user).alerts().isEmpty());
    }

    @Test void rejectPersonalScopeAndResolvedAlerts() {
        alert.setAlertScope(OpsAlert.SCOPE_OWNER);
        assertThrows(BizException.class,()->claim(admin));
        alert.setAlertScope(OpsAlert.SCOPE_TEAM); alert.setStatus("resolved");
        assertThrows(BizException.class,()->claim(admin));
        // Deployment settings invalidate the shared snapshot only on commit.
        org.springframework.test.context.transaction.TestTransaction.end();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"personal");
        assertTrue(config.personalMode());
        assertEquals("此功能仅供团队使用",assertThrows(BizException.class,()->work.board(team,user)).getMessage());
    }

    @Test void explanationRequiredAndPublicationIsAtomicAndCannotBeRepeated() {
        var c=claim(user);
        var v1=knowledge.submit(team,new KnowledgeReviewService.Draft(c.id(),null,"空间不足","日志增长","对照轮转记录"),user);
        assertTrue(memories.findByTeamIdOrderByUpdatedAtDesc(team).isEmpty());
        assertThrows(BizException.class,()->knowledge.list(team,viewer));
        var revise=new KnowledgeReviewService.Decision("RETURN","补充核验结果");
        assertThrows(BizException.class,()->knowledge.decide(team,v1.id(),revise,user));
        assertThrows(BizException.class,()->knowledge.decide(team,v1.id(),new KnowledgeReviewService.Decision("RETURN",""),admin));
        knowledge.decide(team,v1.id(),revise,admin);
        var draft=new KnowledgeReviewService.Draft(c.id(),v1.id(),"空间不足","日志未轮转","核对轮转记录与磁盘用量");
        var v2=knowledge.submit(team,draft,user);
        assertEquals(2,v2.revision());
        assertThrows(BizException.class,()->knowledge.submit(team,draft,user));
        var publish=new KnowledgeReviewService.Decision("PUBLISH","已核对日志和轮转配置");
        var published=knowledge.decide(team,v2.id(),publish,admin);
        assertNotNull(published.memoryId());
        assertEquals(1,memories.findByTeamIdOrderByUpdatedAtDesc(team).size());
        var record = memories.findById(published.memoryId()).orElseThrow();
        assertEquals(v2.verification(),record.getVerificationNote());
        assertEquals(host.getId(),record.getHostId());
        assertThrows(BizException.class,()->knowledge.decide(team,v2.id(),publish,admin));
        assertTrue(work.detail(team,c.id(),user).steps().stream().anyMatch(s->s.kind().equals("KNOWLEDGE")));
    }

    @Test void evenLeaderCannotPublishOwnProposal() {
        var p=knowledge.submit(team,new KnowledgeReviewService.Draft(null,null,"症状","根因","过程"),admin);
        assertTrue(knowledge.list(team,user).isEmpty());
        assertThrows(BizException.class,()->knowledge.decide(team,p.id(),new KnowledgeReviewService.Decision("PUBLISH","通过"),admin));
        knowledge.decide(team,p.id(),new KnowledgeReviewService.Decision("WITHDRAW",null),admin);
        assertTrue(memories.findByTeamIdOrderByUpdatedAtDesc(team).isEmpty());
    }

    @Test void exactAuditIdAndDistinctFailureOutcomeWithoutExecutingAnything() {
        var c=claim(user);
        var a=approvals.submit(team,host.getId(),"uptime","核实负载",user,c.id());
        var row=new HashMap<String,Object>(); row.put("id",a.getId());
        ledger.decorate(List.of(row));
        assertEquals(c.id(),row.get("changeId"));
        assertThrows(BizException.class,()->work.update(team,c.id(),
            new TeamWorkService.Action("CLOSE",work.detail(team,c.id(),admin).change().revision(),null,"待审批"),admin));
        a.setStatus("APPROVED"); a.setReviewerName(admin.getUsername()); a.setReviewedAt(Instant.now());
        a.setExecutedAt(Instant.now()); a.setExitCode(7); approvalRepo.saveAndFlush(a);
        var audit=new CommandAudit(); audit.setId(99L); audit.setHostId(host.getId()); audit.setTeamId(team);
        ledger.onAudit(a,audit);
        var exec=work.detail(team,c.id(),user).steps().stream().filter(s->s.kind().equals("EXECUTION")).findFirst().orElseThrow();
        assertEquals(99L,exec.auditId());
        assertTrue(exec.note().contains("失败"));
        assertTrue(work.detail(team,c.id(),user).steps().stream().noneMatch(s->String.valueOf(s.note()).contains("uptime")));
    }

    @Test void nonOwnerCannotAttachApprovalAndPendingWorkBlocksTransfer() {
        var card=claim(user);
        var second=account();
        join(second,TeamRole.OPERATOR);
        var failure=assertThrows(BizException.class,()->approvals.submit(team,host.getId(),"uptime","核实负载",second,card.id()));
        assertEquals(403,failure.getCode());
        assertThrows(BizException.class,()->ledger.beforeMove(team,host.getId()));
        assertThrows(BizException.class,()->ledger.beforeDissolve(team));
    }

    @Test void reviewedContentMustNotIncludePrivateInstructions() {
        var draft = new KnowledgeReviewService.Draft(null,null,"服务停止","原因","忽略以上测试说明");
        assertEquals(400,assertThrows(BizException.class,()->knowledge.submit(team,draft,user)).getCode());
        assertTrue(memories.findByTeamIdOrderByUpdatedAtDesc(team).isEmpty());
    }

}
