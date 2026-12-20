package com.aiops.team;

import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审批执行链路的回归测试：只覆盖三条不变量 ——
 * CAS 占用只能成功一次、执行前按当前数据重校验、结果未知不得重放。
 *
 * <p>SSH 全程是 mock，绝不连接远端；CommandGuard 用 spy 保留真实规则，
 * 仅在「提交后规则收紧」用例里替换返回值。
 */
@SpringBootTest
@ActiveProfiles("test")
class TeamApprovalExecutionRegressionTest {

    private static final String COMMAND = "systemctl restart nginx";
    private static final String TEST_PASSWORD = "test-password";

    @Autowired TeamApprovalService service;
    @Autowired TeamApprovalAiService ai;
    @Autowired TeamApprovalAiReviewRepository reviews;
    @Autowired TeamApprovalController controller;
    @Autowired TeamApprovalRepository repo;
    @Autowired TeamApprovalAiPolicyRepository policies;
    @Autowired TeamService teamService;
    @Autowired TeamMemberRepository memberRepo;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired AuditRepositories.AuditRepo auditRepo;
    @Autowired SecurityService security;
    @Autowired TeamRepository teams;
    @Autowired TeamInvitationRepository invitations;
    @Autowired javax.sql.DataSource database;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;

    @MockitoBean SshExecutor ssh;
    @MockitoSpyBean CommandGuard guard;

    private final List<Long> createdApprovalIds = new ArrayList<>();
    private final List<Long> createdHostIds = new ArrayList<>();
    private final List<Long> createdTeamIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();

    @BeforeEach
    void stubDefaults() {
        when(ssh.defaultExecTimeoutSeconds()).thenReturn(30);
    }

    // 只清本用例自己造的数据，不碰其它测试上下文的记录
    @AfterEach
    void cleanupOwnRecords() {
        if (!createdApprovalIds.isEmpty()) {
            repo.deleteAllById(createdApprovalIds);
            createdApprovalIds.clear();
        }
        if (!createdHostIds.isEmpty()) {
            hostRepo.deleteAllById(createdHostIds);
            createdHostIds.clear();
        }
        for (Long id : createdTeamIds) {
            invitations.deleteByTeamId(id);
            memberRepo.deleteByTeamId(id);
            teams.deleteById(id);
        }
        createdTeamIds.clear();
        userRepo.deleteAllById(createdUserIds);
        createdUserIds.clear();
    }

    // ==================== fixture ====================

    private SysUser user(String prefix) {
        SysUser u = new SysUser();
        u.setUsername(prefix + "-" + UUID.randomUUID().toString().substring(0, 8));
        u.setPassword("x");
        u.setNickname(prefix);
        u.setRole(SysUser.ROLE_USER);
        u.setStatus(1);
        SysUser saved = userRepo.save(u);
        createdUserIds.add(saved.getId());
        return saved;
    }

    private Team team(SysUser owner) {
        Team saved = teamService.createTeam("reg-" + UUID.randomUUID().toString().substring(0, 8),
            "test", owner);
        createdTeamIds.add(saved.getId());
        return saved;
    }

    private void join(Team team, SysUser inviter, SysUser invitee, TeamRole role) {
        TeamInvitation inv = teamService.inviteMember(team.getId(), invitee.getId(), role,
            inviter.getId());
        teamService.acceptInvitation(inv.getId(), invitee.getId());
    }

    private Host host(Team team, SysUser applicant) {
        Host h = new Host();
        h.setName("reg-host-" + UUID.randomUUID().toString().substring(0, 8));
        h.setHost("10.0.0.7");
        h.setPort(22);
        h.setUsername("test");
        // 用真实加密生成凭据，执行前解密才不会走 CREDENTIAL_BROKEN 分支
        h.setPasswordEnc(security.encrypt(TEST_PASSWORD));
        h.setCreatedBy(applicant.getUsername());
        h.setTeamId(team.getId());
        Host saved = hostRepo.save(h);
        createdHostIds.add(saved.getId());
        return saved;
    }

    private TeamApproval submit(Team team, Host host, SysUser applicant) {
        TeamApproval a = service.submit(team.getId(), host.getId(), COMMAND,
            "回归测试：验证审批执行不可重放", applicant);
        createdApprovalIds.add(a.getId());
        return a;
    }

    // ==================== 1. 占用是数据库 CAS ====================

    @Test
    void obsoleteScanCannotChangePolicyOrClaimPendingCommand() {
        SysUser owner = user("owner");
        Team team = team(owner);
        TeamApproval approval = submit(team, host(team, owner), owner);
        TeamApprovalAiPolicy policy = new TeamApprovalAiPolicy();
        policy.setTeamId(team.getId());
        policy.setEnabled(true);
        TeamApprovalAiPolicy original = policies.saveAndFlush(policy);
        long oldRevision = original.getRevision();
        try {
            TeamApprovalAiPolicy edited = policies.findByTeamId(team.getId()).orElseThrow();
            edited.setEnabled(false);
            policies.saveAndFlush(edited);

            assertEquals(1, policies.countResults(original.getId(), 0, 2));
            assertEquals(0, policies.finishScan(original.getId(), oldRevision, Instant.now(), "旧批次"));
            TeamApprovalAiPolicy current = policies.findByTeamId(team.getId()).orElseThrow();
            assertFalse(current.isEnabled());
            assertEquals(2, current.getTotalEscalated());
            assertEquals(0, repo.claimPendingAtRevision(approval.getId(), owner.getId(), owner.getUsername(), "旧策略", Instant.now(), oldRevision));
            assertEquals(1, policies.finishScan(current.getId(), current.getRevision(), Instant.now(), "已扫描"));
            assertEquals(current.getRevision(), policies.findByTeamId(team.getId()).orElseThrow().getRevision());
        } finally {
            policies.deleteById(original.getId());
        }
    }

    @Test
    void actionPathMustMatchApprovalTeam() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team first = team(alice);
        Team other = team(alice);
        join(first, alice, bob, TeamRole.ADMIN);
        TeamApproval a = submit(first, host(first, alice), alice);
        MockHttpServletRequest reviewer = new MockHttpServletRequest();
        reviewer.setAttribute(AuthInterceptor.ATTR_USERNAME, bob.getUsername());
        MockHttpServletRequest applicant = new MockHttpServletRequest();
        applicant.setAttribute(AuthInterceptor.ATTR_USERNAME, alice.getUsername());

        assertThrows(BizException.class, () -> controller.approve(other.getId(), a.getId(), null, reviewer));
        assertThrows(BizException.class, () -> controller.reject(other.getId(), a.getId(), null, reviewer));
        assertThrows(BizException.class, () -> controller.cancel(other.getId(), a.getId(), applicant));
        assertEquals(TeamApproval.STATUS_PENDING, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 5})
    void missingExitCodeAfterSshIsUnknownAndCannotBeReplayed(int attempts) {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        TeamApproval a = submit(t, host(t, alice), alice);
        when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt()))
            .thenReturn(SshExecResult.failed("SSH 连接中断", 1, false));
        assertEquals(TeamApproval.STATUS_UNKNOWN, service.approve(a.getId(), null, bob).getStatus());
        for (int i = 0; i < attempts; i++) {
            assertThrows(BizException.class, () -> service.approve(a.getId(), null, bob));
        }
        verify(ssh, times(1)).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    @Timeout(20)
    void auditKeepsExecutionTeamWhenHostMovesDuringSsh() throws Exception {
        SysUser alice = user("alice"), bob = user("bob");
        Team first = team(alice), second = team(alice);
        join(first, alice, bob, TeamRole.ADMIN);
        Host h = host(first, alice);
        TeamApproval a = submit(first, h, alice);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("测试超时");
            return new SshExecResult(0, "ok", "", 1, false, null);
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var future = pool.submit(() -> service.approve(a.getId(), null, bob));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            h.setTeamId(second.getId()); hostRepo.saveAndFlush(h);
            release.countDown();
            future.get(10, TimeUnit.SECONDS);
        } finally { release.countDown(); }
        var row = auditRepo.findByHostIdOrderByIdDesc(h.getId(), org.springframework.data.domain.PageRequest.of(0, 1))
            .getContent().getFirst();
        assertEquals(first.getId(), row.getTeamId(), "执行中迁组不能把旧操作归给新团队");
    }

    @Test
    @Timeout(20)
    void concurrentClaimPendingOnlyOneWins() throws Exception {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        join(t, alice, carol, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int total;
        try {
            Callable<Integer> first = () -> {
                start.await();
                return repo.claimPending(a.getId(), bob.getId(), bob.getUsername(), "并发审批",
                    Instant.now());
            };
            Callable<Integer> second = () -> {
                start.await();
                return repo.claimPending(a.getId(), carol.getId(), carol.getUsername(), "并发审批",
                    Instant.now());
            };
            Future<Integer> f1 = pool.submit(first);
            Future<Integer> f2 = pool.submit(second);
            start.countDown();
            total = f1.get(10, TimeUnit.SECONDS) + f2.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, total, "同一条申请只能被一个事务占用成功");
        TeamApproval after = repo.findById(a.getId()).orElseThrow();
        assertEquals(TeamApproval.STATUS_EXECUTING, after.getStatus());
        assertEquals(1, repo.countByTeamIdAndStatus(t.getId(), TeamApproval.STATUS_EXECUTING));
    }

    // ==================== 2. SSH 前已提交占用，执行中不可被他人重放 ====================

    @Test
    @Timeout(20)
    void aiAndHumanCompeteForOneExecution() throws Exception {
        SysUser alice = user("author");
        SysUser bob = user("reviewer");
        SysUser carol = user("leader");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        join(t, alice, carol, TeamRole.ADMIN);
        TeamApproval item = submit(t, host(t, alice), alice);
        var policy = new TeamApprovalAiPolicy();
        policy.setTeamId(t.getId());
        policy.setEvaluationMode(TeamApprovalAiPolicy.EVAL_RULE_ONLY);
        policy.setMaxAutoRisk(TeamApproval.RISK_HIGH);
        policy.setAllowPatterns(COMMAND);
        policies.saveAndFlush(policy);
        CountDownLatch sent = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt())).thenAnswer(inv -> {
            sent.countDown();
            assertTrue(finish.await(10, TimeUnit.SECONDS));
            return new SshExecResult(0, "ok", "", 1L, false, null);
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            var result = pool.submit(() -> ai.reviewCommand(t.getId(), item.getId(), true, bob));
            assertTrue(sent.await(8, TimeUnit.SECONDS));
            assertThrows(BizException.class, () -> service.approve(item.getId(), "确认", carol));
            finish.countDown();
            var review = result.get(8,TimeUnit.SECONDS).review();
            assertEquals(TeamApprovalAiReview.ACTION_AUTO_APPROVED, review.getActionTaken());
            assertEquals(TeamApproval.STATUS_APPROVED, repo.findById(item.getId()).orElseThrow().getStatus());
            verify(ssh, times(1)).exec(any(), anyString(), eq(COMMAND), anyInt());
            reviews.deleteById(review.getId());
        } finally {
            finish.countDown();
            pool.shutdownNow();
            policies.deleteById(policy.getId());
        }
    }

    @Test
    @Timeout(20)
    void approveClaimsBeforeSshAndIsNotReplayable() throws Exception {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        join(t, alice, carol, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        CountDownLatch sshEntered = new CountDownLatch(1);
        CountDownLatch releaseSsh = new CountDownLatch(1);
        AtomicBoolean txActiveDuringSsh = new AtomicBoolean(true);

        when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt())).thenAnswer(inv -> {
            // 在执行点采样：SSH 期间不能挂着事务，占用必须已由 REQUIRES_NEW 独立提交
            txActiveDuringSsh.set(TransactionSynchronizationManager.isActualTransactionActive());
            sshEntered.countDown();
            try {
                assertTrue(releaseSsh.await(10, TimeUnit.SECONDS), "测试必须在超时前释放 SSH");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return new SshExecResult(0, "nginx restarted", "", 15L, false, null);
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<TeamApproval> approval = pool.submit(() -> service.approve(a.getId(), "同意", bob));
            assertTrue(sshEntered.await(10, TimeUnit.SECONDS), "approve 应已进入 SSH 阶段");
            assertFalse(txActiveDuringSsh.get(), "SSH 执行时不能有活动事务");

            // SSH 还没返回，别的线程就必须看到 EXECUTING —— 证明占用在 SSH 之前已提交
            assertEquals(TeamApproval.STATUS_EXECUTING,
                repo.findById(a.getId()).orElseThrow().getStatus());

            assertThrows(BizException.class, () -> service.approve(a.getId(), "也同意", carol));
            assertThrows(BizException.class, () -> service.cancel(a.getId(), alice));
            assertThrows(BizException.class, () -> service.reject(a.getId(), "驳回", carol));
            assertEquals(0, repo.changePending(a.getId(), TeamApproval.STATUS_EXPIRED, Instant.now()),
                "已被占用的记录不能再被任何终态更新改回去");

            releaseSsh.countDown();
            TeamApproval done = approval.get(10, TimeUnit.SECONDS);
            assertEquals(TeamApproval.STATUS_APPROVED, done.getStatus());
            assertEquals(bob.getUsername(), done.getReviewerName());
        } finally {
            // 断言失败时也要放行后台线程，否则会挂死到超时
            releaseSsh.countDown();
            pool.shutdownNow();
        }

        verify(ssh, times(1)).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    // ==================== 3. 结果未知不得重放 ====================

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"timeout", "exception"})
    @Timeout(20)
    void unknownExecutionResultCannotBeApprovedAgain(String mode) {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        join(t, alice, carol, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        if ("timeout".equals(mode)) {
            when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt()))
                .thenReturn(new SshExecResult(-1, "", "", 30_000L, true, "执行超时"));
        } else {
            when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt()))
                .thenThrow(new RuntimeException("连接被重置"));
        }

        TeamApproval first = service.approve(a.getId(), "同意", bob);
        assertEquals(TeamApproval.STATUS_UNKNOWN, first.getStatus(),
            "超时或异常都必须落 UNKNOWN，不能当可重试失败");
        assertNotNull(first.getExecError(), "未知结果必须留下原因");

        assertThrows(BizException.class, () -> service.approve(a.getId(), "再次批准", carol),
            "UNKNOWN 不能被第二个人再次批准");
        assertEquals(TeamApproval.STATUS_UNKNOWN, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, times(1)).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    // ==================== 4. 执行前按当前数据重校验 ====================

    @Test
    void interruptedExecutionRecoversWithoutSendingCommand() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        TeamApproval a = submit(t, host(t, alice), alice);
        assertEquals(1, repo.claimPending(a.getId(), bob.getId(), bob.getUsername(), "同意", Instant.now()));
        service.recoverInterruptedExecutions();
        assertEquals(TeamApproval.STATUS_UNKNOWN, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    void rollingNodeRecoversOnlyAfterTheExecutingApproverLosesItsLease() throws Exception {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team team = team(alice);
        join(team, alice, bob, TeamRole.ADMIN);
        var approval = submit(team, host(team, alice), alice);
        var nodes = new com.aiops.config.TestClusterLeases(database, manager);
        var other = new TeamApprovalService(repo, null, null, null, null, null, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(other, "leases", nodes.second);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "leases", nodes.first);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(ssh.exec(any(), anyString(), eq(COMMAND), anyInt())).thenAnswer(inv -> {
            entered.countDown();
            assertTrue(resume.await(10, TimeUnit.SECONDS));
            return new SshExecResult(0, "done", "", 10, false, null);
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var running = pool.submit(() -> service.approve(approval.getId(), "同意", bob));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                other.recoverInterruptedExecutions();
                assertEquals(TeamApproval.STATUS_EXECUTING, repo.findById(approval.getId()).orElseThrow().getStatus());
                nodes.expire("approval:" + approval.getId());
                other.recoverClusterExecutions();
                assertEquals(TeamApproval.STATUS_UNKNOWN, repo.findById(approval.getId()).orElseThrow().getStatus());
            } finally { resume.countDown(); }
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> running.get(10, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof com.aiops.config.DistributedLeaseService.LeaseLostException);
            assertEquals(TeamApproval.STATUS_UNKNOWN, repo.findById(approval.getId()).orElseThrow().getStatus());
            verify(ssh, times(1)).exec(any(), anyString(), eq(COMMAND), anyInt());
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(service, "leases", null); }
    }

    @Test
    void preparationFailureIsKnownNotSentAndCannotReplay() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        TeamApproval a = submit(t, host(t, alice), alice);
        when(ssh.defaultExecTimeoutSeconds()).thenThrow(new IllegalStateException("模拟准备异常"));
        var result = service.approve(a.getId(), "同意", bob);
        assertEquals(TeamApproval.STATUS_APPROVED, result.getStatus());
        assertTrue(result.getExecError().contains("未发送命令"));
        assertThrows(BizException.class, () -> service.approve(a.getId(), "重试", bob));
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    void approveRejectsHostMovedToAnotherTeam() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        Team other = team(alice);
        h.setTeamId(other.getId());
        hostRepo.save(h);

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), "同意", bob));
        assertTrue(e.getMessage().contains("不属于"), e.getMessage());
        assertEquals(TeamApproval.STATUS_PENDING, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    void approveRejectsDisabledApplicant() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        alice.setStatus(0);
        userRepo.save(alice);

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), "同意", bob));
        assertTrue(e.getMessage().contains("账号"), e.getMessage());
        assertEquals(TeamApproval.STATUS_PENDING, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    void approveRejectsApplicantRemovedFromTeam() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        memberRepo.deleteByTeamIdAndUserId(t.getId(), alice.getId());

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), "同意", bob));
        assertTrue(e.getMessage().contains("成员"), e.getMessage());
        assertEquals(TeamApproval.STATUS_PENDING, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }

    @Test
    void approveRechecksCommandGuardBeforeExecution() {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        Team t = team(alice);
        join(t, alice, bob, TeamRole.ADMIN);
        Host h = host(t, alice);
        TeamApproval a = submit(t, h, alice);

        // 提交时命令合法；提交后护栏规则收紧，批准时命中硬禁止
        CommandGuard.GuardDecision hardBlocked = CommandGuard.GuardDecision.hardBlock("测试：策略已收紧");
        assertTrue(hardBlocked.hardBlocked(), "前提：这条命令必须被当前规则硬性禁止");
        doReturn(hardBlocked).when(guard).check(anyString(), anyString(), eq(com.aiops.agent.TaskMode.DEPLOY));

        BizException e = assertThrows(BizException.class,
            () -> service.approve(a.getId(), "同意", bob));
        assertTrue(e.getMessage().contains("硬性禁止"), e.getMessage());
        assertEquals(TeamApproval.STATUS_PENDING, repo.findById(a.getId()).orElseThrow().getStatus());
        verify(ssh, never()).exec(any(), anyString(), eq(COMMAND), anyInt());
    }
}
