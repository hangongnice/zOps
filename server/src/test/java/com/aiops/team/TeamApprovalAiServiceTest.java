package com.aiops.team;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmClient.LlmException;
import com.aiops.llm.LlmConfigService;
import com.aiops.notice.AppNotice;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import com.aiops.vm.TeamVmQuotaRequest;
import com.aiops.vm.TeamVmQuotaRequestRepository;
import com.aiops.vm.VmQuotaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 团队审批中心 AI 联动引擎、自定义放行规定与自动化定时审批单元测试。 */
class TeamApprovalAiServiceTest {

    private TeamApprovalAiPolicyRepository policyRepo;
    private TeamApprovalAiReviewRepository reviewRepo;
    private TeamApprovalRepository approvalRepo;
    private TeamApprovalService approvalService;
    private TeamService teamService;
    private TeamMemberRepository memberRepo;
    private HostService hostService;
    private LlmClient llm;
    private LlmConfigService llmConfig;
    private IdentityPolicy identity;
    private UserRepositories.UserRepo userRepo;
    private NoticeService notices;
    private AuditQueryService audit;
    private TeamVmQuotaRequestRepository vmQuotaRequestRepo;
    private VmQuotaService vmQuotaService;
    private TeamApprovalAiService service;

    private final List<TeamApprovalAiReview> reviewStore = new ArrayList<>();
    private final AtomicLong reviewIdGen = new AtomicLong(1);
    private TeamApprovalAiPolicy savedPolicy;

    private SysUser leader;
    private SysUser operator;
    private Host host;

    @BeforeEach
    void setUp() {
        policyRepo = mock(TeamApprovalAiPolicyRepository.class);
        reviewRepo = mock(TeamApprovalAiReviewRepository.class);
        approvalRepo = mock(TeamApprovalRepository.class);
        approvalService = mock(TeamApprovalService.class);
        teamService = mock(TeamService.class);
        memberRepo = mock(TeamMemberRepository.class);
        hostService = mock(HostService.class);
        llm = mock(LlmClient.class);
        llmConfig = mock(LlmConfigService.class);
        identity = mock(IdentityPolicy.class);
        userRepo = mock(UserRepositories.UserRepo.class);
        notices = mock(NoticeService.class);
        audit = mock(AuditQueryService.class);
        vmQuotaRequestRepo = mock(TeamVmQuotaRequestRepository.class);
        vmQuotaService = mock(VmQuotaService.class);

        reviewStore.clear();
        savedPolicy = null;

        leader = new SysUser();
        leader.setId(1L);
        leader.setUsername("leader");
        leader.setRole(SysUser.ROLE_USER);
        leader.setStatus(1);

        operator = new SysUser();
        operator.setId(2L);
        operator.setUsername("ops-member");
        operator.setRole(SysUser.ROLE_USER);
        operator.setStatus(1);

        host = new Host();
        host.setId(10L);
        host.setTeamId(100L);
        host.setName("staging-web-01");
        host.setEnv("staging");

        Team team = new Team();
        team.setId(100L);
        team.setName("核心运维组");

        TeamMember leaderMem = new TeamMember();
        leaderMem.setTeamId(100L);
        leaderMem.setUserId(1L);
        leaderMem.setRole(TeamRole.ADMIN);

        when(teamService.getTeam(100L)).thenReturn(Optional.of(team));
        when(teamService.lockActiveTeam(100L)).thenReturn(team);
        when(teamService.getUserRoleInTeam(100L, 1L)).thenReturn(Optional.of(TeamRole.ADMIN));
        when(teamService.getUserRoleInTeam(100L, 2L)).thenReturn(Optional.of(TeamRole.OPERATOR));
        when(teamService.isTeamAdmin(100L, 1L)).thenReturn(true);
        when(memberRepo.findByTeamId(100L)).thenReturn(List.of(leaderMem));
        when(userRepo.findById(1L)).thenReturn(Optional.of(leader));
        when(hostService.require(10L)).thenReturn(host);
        when(llmConfig.hasKey()).thenReturn(true);

        when(policyRepo.findByTeamId(100L)).thenAnswer(inv -> Optional.ofNullable(savedPolicy));
        org.mockito.stubbing.Answer<TeamApprovalAiPolicy> savePolicy = inv -> {
            TeamApprovalAiPolicy p = inv.getArgument(0);
            if (p.getId() == null) p.setId(50L);
            if (p.getCreatedAt() == null) p.setCreatedAt(Instant.now().minusSeconds(600));
            if (p.getUpdatedAt() == null) p.setUpdatedAt(Instant.now());
            savedPolicy = p;
            return p;
        };
        when(policyRepo.save(any(TeamApprovalAiPolicy.class))).thenAnswer(savePolicy);
        when(policyRepo.saveAndFlush(any(TeamApprovalAiPolicy.class))).thenAnswer(savePolicy);

        when(policyRepo.countResults(anyLong(), anyInt(), anyInt())).thenAnswer(inv -> {
            savedPolicy.setTotalAutoApproved(savedPolicy.getTotalAutoApproved() + (int) inv.getArgument(1));
            savedPolicy.setTotalEscalated(savedPolicy.getTotalEscalated() + (int) inv.getArgument(2));
            return 1;
        });
        when(policyRepo.finishScan(anyLong(), anyLong(), any(), anyString())).thenAnswer(inv -> {
            savedPolicy.setLastRunAt(inv.getArgument(2));
            savedPolicy.setLastRunSummary(inv.getArgument(3));
            savedPolicy.setUpdatedAt(Instant.now());
            return 1;
        });

        when(reviewRepo.save(any(TeamApprovalAiReview.class))).thenAnswer(inv -> {
            TeamApprovalAiReview r = inv.getArgument(0);
            if (r.getId() == null) r.setId(reviewIdGen.getAndIncrement());
            if (r.getCreatedAt() == null) r.setCreatedAt(Instant.now());
            reviewStore.add(0, r);
            return r;
        });
        when(reviewRepo.findTopByTargetTypeAndTargetIdOrderByCreatedAtDesc(anyString(), anyLong()))
            .thenAnswer(inv -> reviewStore.stream()
                .filter(r -> r.getTargetType().equals(inv.getArgument(0)) && r.getTargetId().equals(inv.getArgument(1)))
                .findFirst());

        service = new TeamApprovalAiService(
            policyRepo, reviewRepo, approvalRepo, approvalService, teamService,
            memberRepo, hostService, new CommandGuard(), llm, llmConfig, identity,
            userRepo, notices, audit, new ObjectMapper());
        service.setVmQuotaSupport(vmQuotaRequestRepo, vmQuotaService);
    }

    private TeamApproval pendingCmd(Long id, Long applicantId, String cmd, String risk) {
        TeamApproval a = new TeamApproval();
        a.setId(id);
        a.setTeamId(100L);
        a.setApplicantId(applicantId);
        a.setApplicantName(applicantId.equals(1L) ? "leader" : "ops-member");
        a.setHostId(10L);
        a.setHostName("staging-web-01");
        a.setCommand(cmd);
        a.setReason("配置更新后需要平滑重载服务");
        a.setRisk(risk);
        a.setStatus(TeamApproval.STATUS_PENDING);
        a.setExpiresAt(Instant.now().plusSeconds(3600));
        return a;
    }

    @Test
    void savePolicy_requiresAdminAndValidatesCronAndActiveHours() {
        var req = new TeamApprovalAiService.PolicyUpdate(
            true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE",
            "*/5 * * * *", "9-18", "MEDIUM",
            "测试环境重启容器允许放行", "docker restart *", "rm -rf",
            List.of(10L), true, "单人不超过4台", true, true);

        // 非管理员拒绝
        assertEquals(403, assertThrows(BizException.class,
            () -> service.savePolicy(100L, req, operator)).getCode());

        // 合法配置保存成功并记录授权组长
        TeamApprovalAiPolicy p = service.savePolicy(100L, req, leader);
        assertTrue(p.isEnabled());
        assertEquals("0 */5 * * * *", p.getScheduleCron());
        assertEquals("9-18", p.getActiveHours());
        assertEquals(1L, p.getDelegateAdminId());
        assertEquals("leader", p.getDelegateAdminName());
        assertEquals("10", p.getAllowedHostIds());

        // 非法 Cron 拒绝
        var badCron = new TeamApprovalAiService.PolicyUpdate(
            true, null, null, "not-a-cron", null, null,
            null, null, null, null, null, null, null, null);
        assertEquals(400, assertThrows(BizException.class,
            () -> service.savePolicy(100L, badCron, leader)).getCode());
    }

    @Test
    void blockPattern_hardStopsAndNotifiesLeaderWithoutCallingLlm() {
        service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE",
            "0 */5 * * * *", "0-24", "HIGH",
            "常规放行", "", "rm -rf\nreboot", List.of(), false, "", true, true), leader);

        TeamApproval a = pendingCmd(11L, 2L, "rm -rf /opt/old-data", TeamApproval.RISK_HIGH);
        when(approvalRepo.findById(11L)).thenReturn(Optional.of(a));

        var outcome = service.reviewCommand(100L, 11L, true, leader);
        assertEquals(TeamApprovalAiReview.DECISION_ESCALATE, outcome.review().getDecision());
        assertEquals(TeamApprovalAiReview.ACTION_ESCALATED_TO_LEADER, outcome.review().getActionTaken());
        assertTrue(outcome.review().getReason().contains("rm -rf"));
        verifyNoInteractions(llm);
        verify(approvalService, never()).approve(anyLong(), any(), any(), anyLong());
        verify(notices).pushTeamText(eq(1L), eq(100L), contains("已暂停"), contains("rm -rf"), eq(AppNotice.TYPE_TEAM_APPROVAL), eq("AI_REVIEW"), eq("COMMAND"), anyLong(), isNull());
    }

    @Test
    void ruleOnlyMode_autoApprovesWhitelistedAndEscalatesUnmatched() {
        service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "RULE_ONLY", "AUTO_APPROVE_AND_ESCALATE",
            "0 */5 * * * *", "0-24", "MEDIUM",
            "", "nginx -t && systemctl reload nginx\ndocker restart *", "rm -rf",
            List.of(), false, "", true, true), leader);

        TeamApproval okCmd = pendingCmd(12L, 2L, "docker restart app-api", TeamApproval.RISK_MEDIUM);
        TeamApproval otherCmd = pendingCmd(13L, 2L, "systemctl stop nginx", TeamApproval.RISK_MEDIUM);
        when(approvalRepo.findById(12L)).thenReturn(Optional.of(okCmd));
        when(approvalRepo.findById(13L)).thenReturn(Optional.of(otherCmd));
        when(approvalService.approve(eq(12L), anyString(), eq(leader), anyLong())).thenAnswer(inv -> {
            okCmd.setStatus(TeamApproval.STATUS_APPROVED);
            return okCmd;
        });

        var r1 = service.reviewCommand(100L, 12L, true, leader);
        assertEquals(TeamApprovalAiReview.ACTION_AUTO_APPROVED, r1.review().getActionTaken());
        verify(approvalService).approve(eq(12L), contains("AI联动审批"), eq(leader), anyLong());

        var r2 = service.reviewCommand(100L, 13L, true, leader);
        assertEquals(TeamApprovalAiReview.ACTION_ESCALATED_TO_LEADER, r2.review().getActionTaken());
        verify(approvalService, never()).approve(eq(13L), any(), any(), anyLong());
        verifyNoInteractions(llm);
    }

    @Test
    void aiWithPolicy_autoApprovesWhenLlmApproves_andFailClosesWhenLlmFails() {
        service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE",
            "0 */5 * * * *", "0-24", "MEDIUM",
            "允许重载 nginx", "nginx -t && systemctl reload nginx\nsystemctl restart redis", "", List.of(), false, "", true, true), leader);

        TeamApproval a1 = pendingCmd(21L, 2L, "nginx -t && systemctl reload nginx", TeamApproval.RISK_MEDIUM);
        TeamApproval a2 = pendingCmd(22L, 2L, "systemctl restart redis", TeamApproval.RISK_MEDIUM);
        when(approvalRepo.findById(21L)).thenReturn(Optional.of(a1));
        when(approvalRepo.findById(22L)).thenReturn(Optional.of(a2));
        when(approvalService.approve(eq(21L), anyString(), eq(leader), anyLong())).thenAnswer(inv -> {
            a1.setStatus(TeamApproval.STATUS_APPROVED);
            return a1;
        });

        when(llm.chat(anyList()))
            .thenReturn("{\"decision\":\"approve\",\"risk\":\"LOW\",\"matchedRule\":\"允许重载 nginx\",\"reason\":\"先校验配置再平滑重载，风险可控\",\"suggestion\":\"关注 reload 状态\"}")
            .thenThrow(new LlmException(LlmException.Kind.TRANSIENT, "timeout"));

        var okOutcome = service.reviewCommand(100L, 21L, true, leader);
        assertEquals(TeamApprovalAiReview.ACTION_AUTO_APPROVED, okOutcome.review().getActionTaken());
        verify(approvalService).approve(eq(21L), contains("先校验配置再平滑重载"), eq(leader), anyLong());

        var failOutcome = service.reviewCommand(100L, 22L, true, leader);
        assertEquals(TeamApprovalAiReview.ACTION_ESCALATED_TO_LEADER, failOutcome.review().getActionTaken());
        assertEquals("UNKNOWN", failOutcome.review().getAiRisk());
        verify(approvalService, never()).approve(eq(22L), any(), any(), anyLong());
        verify(notices).pushTeamText(eq(1L), eq(100L), contains("已暂停"), contains("调用失败"), eq(AppNotice.TYPE_TEAM_APPROVAL), eq("AI_REVIEW"), eq("COMMAND"), anyLong(), isNull());
    }

    @Test
    void scheduledRun_handlesAutoApproveEscalationSelfConflictAndDeduplication() {
        TeamApprovalAiPolicy policy = service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "RULE_ONLY", "AUTO_APPROVE_AND_ESCALATE",
            "0 */1 * * * *", "0-24", "MEDIUM",
            "", "nginx -t && systemctl reload nginx", "", List.of(), false, "", true, true), leader);
        policy.setLastRunAt(Instant.now().minusSeconds(120));
        policy.setCreatedAt(Instant.now().minusSeconds(600));
        policy.setUpdatedAt(Instant.now().minusSeconds(120));

        TeamApproval good = pendingCmd(31L, 2L, "nginx -t && systemctl reload nginx", TeamApproval.RISK_MEDIUM);
        TeamApproval selfOwned = pendingCmd(32L, 1L, "nginx -t && systemctl reload nginx", TeamApproval.RISK_MEDIUM);
        when(approvalRepo.findByTeamIdAndStatusOrderByCreatedAtDesc(100L, TeamApproval.STATUS_PENDING))
            .thenReturn(List.of(good, selfOwned))
            .thenReturn(List.of(selfOwned));
        when(approvalService.approve(eq(31L), anyString(), eq(leader), anyLong())).thenReturn(good);

        // 第 1 次定时运行：#31 自动放行，#32 因申请人与代理组长同人被暂停反馈
        service.runScheduledTeam(100L);
        verify(approvalService, times(1)).approve(eq(31L), anyString(), eq(leader), anyLong());
        verify(approvalService, never()).approve(eq(32L), any(), any(), anyLong());
        assertEquals(1, savedPolicy.getTotalAutoApproved());
        assertEquals(1, savedPolicy.getTotalEscalated());
        assertTrue(savedPolicy.getLastRunSummary().contains("自动放行 1 条"));
        assertTrue(savedPolicy.getLastRunSummary().contains("暂停反馈组长 1 条"));

        // 第 2 次定时运行：#32 已针对当前策略版本暂停反馈过，应跳过不再重复通知
        savedPolicy.setLastRunAt(Instant.now().minusSeconds(120));
        service.runScheduledTeam(100L);
        assertTrue(savedPolicy.getLastRunSummary().contains("无新增待审单"));
    }

    @Test
    void changingPolicyDuringEvaluationStopsExecution() {
        service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE", "0 */5 * * * *", "0-24", "MEDIUM",
            "按规则评估", "nginx -t", "", List.of(), false, "", false, false), leader);
        TeamApproval command = pendingCmd(35L, 2L, "nginx -t", TeamApproval.RISK_LOW);
        when(approvalRepo.findById(35L)).thenReturn(Optional.of(command));
        when(llm.chat(anyList())).thenAnswer(inv -> {
            TeamApprovalAiPolicy replacement = new TeamApprovalAiPolicy();
            replacement.setId(savedPolicy.getId());
            replacement.setTeamId(100L);
            replacement.setEnabled(false);
            replacement.onUpdate();
            savedPolicy = replacement;
            return "{\"decision\":\"approve\",\"risk\":\"LOW\",\"reason\":\"ok\"}";
        });
        var review = service.reviewCommand(100L, 35L, true, leader).review();
        assertEquals(TeamApprovalAiReview.ACTION_FAILED, review.getActionTaken());
        assertTrue(review.getReason().contains("审批策略已更改"));
        verifyNoInteractions(approvalService);
    }

    @Test
    void vmQuotaAiReview_approvesWithinRulesAndEscalatesExcessiveRequest() {
        service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
            true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE",
            "0 */5 * * * *", "0-24", "MEDIUM",
            "", "", "", List.of(), true, "不超过4台8核允许自动放行", true, true), leader);

        TeamVmQuotaRequest req = new TeamVmQuotaRequest();
        req.setId(41L);
        req.setTeamId(100L);
        req.setApplicantId(2L);
        req.setApplicantName("ops-member");
        req.setCurrentVms(1);
        req.setCurrentVcpus(2);
        req.setCurrentMemoryMb(2048);
        req.setCurrentDiskGb(40);
        req.setRequestedVms(3);
        req.setRequestedVcpus(6);
        req.setRequestedMemoryMb(8192);
        req.setRequestedDiskGb(120);
        req.setReason("联调压测环境需要扩容 2 台虚拟机");
        req.setStatus(TeamVmQuotaRequest.STATUS_PENDING);
        when(vmQuotaRequestRepo.findById(41L)).thenReturn(Optional.of(req));
        when(llm.chat(anyList())).thenReturn(
            "{\"decision\":\"approve\",\"risk\":\"LOW\",\"matchedRule\":\"不超过4台8核\",\"reason\":\"申请配额在组长规定上限内且理由充分\",\"suggestion\":\"生效后跟踪宿主机余量\"}");
        when(vmQuotaService.approveRequest(eq(100L), eq(41L), anyString(), eq(leader), any(Runnable.class))).thenAnswer(inv -> {
            req.setStatus(TeamVmQuotaRequest.STATUS_APPROVED);
            return req;
        });

        var out = service.reviewVmQuota(100L, 41L, true, leader);
        assertEquals(TeamApprovalAiReview.ACTION_AUTO_APPROVED, out.review().getActionTaken());
        verify(vmQuotaService).approveRequest(eq(100L), eq(41L), contains("AI联动审批"), eq(leader), any(Runnable.class));
    }

    @Test
    void activeHours_supportsDaytimeAndOvernightWindow() {
        assertTrue(TeamApprovalAiService.isWithinActiveHours("0-24", ZonedDateTime.parse("2026-12-01T03:00:00+08:00")));
        assertTrue(TeamApprovalAiService.isWithinActiveHours("9-18", ZonedDateTime.parse("2026-12-01T14:00:00+08:00")));
        assertFalse(TeamApprovalAiService.isWithinActiveHours("9-18", ZonedDateTime.parse("2026-12-01T21:00:00+08:00")));
        assertTrue(TeamApprovalAiService.isWithinActiveHours("22-6", ZonedDateTime.parse("2026-12-01T23:30:00+08:00")));
        assertTrue(TeamApprovalAiService.isWithinActiveHours("22-6", ZonedDateTime.parse("2026-12-01T02:15:00+08:00")));
        assertFalse(TeamApprovalAiService.isWithinActiveHours("22-6", ZonedDateTime.parse("2026-12-01T12:00:00+08:00")));
    }

    @Test
    void allowRequiresTheEntireCommandButPauseStillMatchesFragments() {
        String exact = "status sample";
        assertEquals(exact, TeamApprovalAiService.firstAllowPattern("status  sample", exact));
        assertEquals("status *", TeamApprovalAiService.firstAllowPattern("status sample-1", "status *"));
        assertEquals("status sample && status other",
                TeamApprovalAiService.firstAllowPattern("status sample && status other", "status sample && status other"));
        for (String other : List.of("prefix status sample", "status sample extra", "status Sample",
                "status sample\nstatus other", "status sample && status other", "status sample # note")) {
            assertNull(TeamApprovalAiService.firstAllowPattern(other, exact));
            assertNotNull(TeamApprovalAiService.firstPausePattern(other, exact));
        }
        assertNull(TeamApprovalAiService.firstAllowPattern(exact, "*"));
        assertNull(TeamApprovalAiService.firstAllowPattern("status sample extra", "status *"));
        assertNull(TeamApprovalAiService.firstAllowPattern("status sample", "status s*"));
    }

    @Test
    void adviceAloneCannotExecuteAndPreviewDoesNotWrite() {
        var policy = service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
                true, "AI_WITH_POLICY", "AUTO_APPROVE_AND_ESCALATE", "0 */5 * * * *", "0-24", "MEDIUM",
                "需要核对", "nginx", "", List.of(), false, "", false, false), leader);
        TeamApproval cmd = pendingCmd(61L, 2L, "nginx -t", TeamApproval.RISK_LOW);
        when(approvalRepo.findByTeamIdAndStatusOrderByCreatedAtDesc(100L,TeamApproval.STATUS_PENDING))
                .thenReturn(List.of(cmd));
        assertEquals(1,service.countLegacyOnlyMatches(policy,leader));
        assertEquals("nginx",policy.getAllowPatterns());
        verifyNoInteractions(llm, approvalService);
        when(approvalRepo.findById(61L)).thenReturn(Optional.of(cmd));
        when(llm.chat(anyList())).thenReturn("{\"decision\":\"approve\",\"risk\":\"LOW\",\"reason\":\"ok\"}");
        var result = service.reviewCommand(100L,61L,true,leader);
        assertEquals(TeamApprovalAiReview.ACTION_ESCALATED_TO_LEADER,result.review().getActionTaken());
        verifyNoInteractions(approvalService);
    }

    @Test
    void pauseTakesPrecedenceEvenWhenFullAllowRuleMatches() {
        var policy = service.savePolicy(100L, new TeamApprovalAiService.PolicyUpdate(
                true, "RULE_ONLY", "AUTO_APPROVE_AND_ESCALATE", "0 */5 * * * *", "0-24", "MEDIUM",
                "", "nginx -t", "nginx", List.of(), false, "", false, false), leader);
        var result = service.evaluateCommand(pendingCmd(62L,2L,"nginx -t",TeamApproval.RISK_LOW),policy,leader);
        assertEquals(TeamApprovalAiReview.DECISION_ESCALATE, result.decision());
        assertTrue(result.matchedRule().contains("暂停"));
        verifyNoInteractions(llm,approvalService);
    }
}
