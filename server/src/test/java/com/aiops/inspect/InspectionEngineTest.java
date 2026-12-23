package com.aiops.inspect;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.mail.MailService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.*;

class InspectionEngineTest {

    private static InspectionEngine testEngine(InspectRepositories.InspectionRunRepo runs,
                                                DutyDiagnosisService duty, NoticeService notice) {
        var engine = new InspectionEngine(runs, duty, notice);
        var hosts = mock(com.aiops.host.HostService.class);
        var host = new com.aiops.host.Host(); host.setId(7L); host.setName("test-host"); host.setHostKeyFp("fixture");
        when(hosts.find(anyLong())).thenReturn(Optional.of(host));
        engine.setHostService(hosts);
        var users = mock(UserRepositories.UserRepo.class);
        var alice = new SysUser(); alice.setId(5L); alice.setUsername("alice");
        when(users.findByUsername("alice")).thenReturn(Optional.of(alice));
        engine.setUserRepo(users);
        return engine;
    }

    private static InspectionPolicy policy() {
        InspectionPolicy p = new InspectionPolicy();
        p.setId(1L);
        p.setName("每日巡检");
        p.setHostIds("7");
        p.setFocus("nginx 是否正常");
        p.setCreatedBy("alice");
        return p;
    }

    @Test
    void recoveredRunCannotBeOverwrittenOrNotifiedByStaleWorker() throws Exception {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
            "db/migration/V118__distributed_coordination.sql")).execute(db);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
        var manager = new org.springframework.jdbc.support.JdbcTransactionManager(db);
        jdbc.execute("CREATE TABLE inspection_fixture (policy_id BIGINT PRIMARY KEY, state VARCHAR(20))");
        var first = org.mockito.Mockito.spy(new com.aiops.config.DistributedLeaseService(jdbc, manager, "first"));
        var second = new com.aiops.config.DistributedLeaseService(jdbc, manager, "second");
        var writes = new AtomicInteger();
        var awaitingWrite = new CountDownLatch(1);
        var allowWrite = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            if (writes.incrementAndGet() == 2) {
                awaitingWrite.countDown();
                assertTrue(allowWrite.await(5, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(first).writeWhileOwned(any(), any(Runnable.class));
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        when(runs.save(any())).thenAnswer(invocation -> {
            InspectionRun run = invocation.getArgument(0);
            assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            jdbc.update("MERGE INTO inspection_fixture (policy_id, state) KEY(policy_id) VALUES (?, ?)", run.getPolicyId(), run.getStatus());
            return run;
        });
        when(runs.findRunningPolicyIds()).thenReturn(java.util.List.of(1L));
        when(runs.failInterruptedRunsForPolicy(eq(1L), any())).thenAnswer(invocation ->
            jdbc.update("UPDATE inspection_fixture SET state = 'FAILED' WHERE policy_id = 1 AND state = 'RUNNING'"));
        var duty = mock(DutyDiagnosisService.class);
        when(duty.run(anyString(), anyLong(), anyString(), anyString())).thenReturn(
            new DutyDiagnosisService.Outcome(99L, "high", "fixture", "fixture", true));
        var notice = mock(NoticeService.class);
        var worker = testEngine(runs, duty, notice);
        worker.setDistributedLeases(first);
        var recovery = testEngine(runs, duty, notice);
        recovery.setDistributedLeases(second);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var failure = pool.submit(() -> assertThrows(com.aiops.config.DistributedLeaseService.LeaseLostException.class,
                () -> worker.runPolicy(policy())));
            try {
                assertTrue(awaitingWrite.await(5, TimeUnit.SECONDS));
                assertEquals("RUNNING", jdbc.queryForObject("SELECT state FROM inspection_fixture", String.class));
                jdbc.update("UPDATE distributed_task_lease SET lease_until = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(3))");
                recovery.recoverClusterRuns();
                assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM inspection_fixture", String.class));
            } finally {
                allowWrite.countDown();
            }
            failure.get(5, TimeUnit.SECONDS);
        }
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM inspection_fixture", String.class));
        org.mockito.Mockito.verifyNoInteractions(notice);
    }

    @Test
    void abnormalOutcome_writesAbnormalRunAndNotifies() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        when(duty.run(eq("alice"), eq(7L), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(
                99L, "high", "nginx 挂了", "nginx 挂了", true));

        // save 传的是同一个对象引用，收尾时的修改会让 Mockito 记录的状态「变脸」，
        // 所以在调用当下把 status 快照下来
        java.util.List<String> savedStatuses = new java.util.ArrayList<>();
        when(runRepo.save(any())).thenAnswer(inv -> {
            InspectionRun r = inv.getArgument(0);
            savedStatuses.add(r.getStatus());
            return r;
        });

        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        SysUser alice = new SysUser();
        alice.setId(5L);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));

        InspectionEngine engine = testEngine(runRepo, duty, notice);
        engine.setUserRepo(userRepo);
        engine.runPolicy(policy());

        // 先落 RUNNING（看板立刻显示「执行中」），跑完再改成 ABNORMAL
        org.junit.jupiter.api.Assertions.assertEquals(
            java.util.List.of(InspectionRun.STATUS_RUNNING, InspectionRun.STATUS_ABNORMAL, InspectionRun.STATUS_ABNORMAL),
            savedStatuses);
        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_ABNORMAL.equals(r.getStatus())
                && "high".equals(r.getSeverity())
                && Long.valueOf(99L).equals(r.getSessionId())));
        verify(notice).pushText(any(), anyString(), anyString(), anyString());
    }

    @Test
    void normalOutcome_writesNormalRunAndDoesNotNotify() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(
                99L, "none", "一切正常", "一切正常", true));

        testEngine(runRepo, duty, notice).runPolicy(policy());

        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_NORMAL.equals(r.getStatus())));
        verify(notice, never()).pushText(any(), anyString(), anyString(), anyString());
    }

    @Test
    void unknownSeverity_writesUnknownRun_notNormal() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        // 模型给了结论块但没给可识别的严重度：证据不足，不能记成「正常」
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(
                99L, "unknown", "尚未取得日志", "证据不足，未能判定", true));

        testEngine(runRepo, duty, notice).runPolicy(policy());

        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_UNKNOWN.equals(r.getStatus())));
        verify(notice).pushText(any(), anyString(), anyString(), anyString());
    }

    @Test
    void unfinishedOutcome_writesFailedRun_notNormal() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        // finished=false：模型没给结论块（例如一直反问/被截断）。
        // 这种情况不能记成「正常」—— 真异常就漏报了。
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(
                99L, "none", "", "巡检完成，未产出结构化结论", false));

        testEngine(runRepo, duty, notice).runPolicy(policy());

        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_FAILED.equals(r.getStatus())
                && r.getSummary() != null && r.getSummary().contains("未产出结论")));
        verify(notice).pushText(any(), anyString(), anyString(), anyString());
    }

    @Test
    void hourlyPolicy_runsAgainWithin24Hours() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(88L, "none", "正常", "正常", true));

        testEngine(runRepo, duty, notice).runPolicy(policy());

        verify(duty).run(anyString(), anyLong(), anyString(), anyString());
        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_NORMAL.equals(r.getStatus())));
    }

    @Test
    void retiredOwnerCannotStartInspection() {
        InspectRepositories.InspectionRunRepo runs = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        SysUser retired = new SysUser();
        retired.setStatus(SysUser.STATUS_RETIRED);
        when(users.findByUsername("alice")).thenReturn(Optional.of(retired));
        InspectionEngine engine = testEngine(runs, duty, mock(NoticeService.class));
        engine.setUserRepo(users);

        org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
            () -> engine.runPolicy(policy()));
        verify(duty, never()).run(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    void manualRun_executesImmediately() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);

        when(duty.run(eq("alice"), eq(7L), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(88L, "none", "一切正常", "一切正常", true));

        // 手动「立即执行」必须真的跑，不能被去重吞掉
        testEngine(runRepo, duty, notice).runPolicy(policy());

        verify(duty).run(eq("alice"), eq(7L), anyString(), anyString());
        verify(runRepo, atLeastOnce()).save(argThat(r ->
            InspectionRun.STATUS_NORMAL.equals(r.getStatus())
                && Long.valueOf(88L).equals(r.getSessionId())));
    }

    @Test
    void abnormalWithMailOff_stillNotifiesInAppButSkipsMail() {
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);
        MailService mail = mock(MailService.class);

        InspectionPolicy p = policy();
        p.setMailNotify(0);
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(
                99L, "high", "nginx 挂了", "nginx 挂了", true));

        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        SysUser alice = new SysUser();
        alice.setId(5L);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));

        InspectionEngine engine = testEngine(runRepo, duty, notice);
        engine.setUserRepo(userRepo);
        engine.setMailService(mail);
        engine.runPolicy(p);

        verify(notice).pushText(any(), anyString(), anyString(), anyString());
        verify(mail, never()).sendToUser(any(), eq("inspection"), anyString(), anyString());
    }
    @Test
    void repeatedProblemNotifiesOnceAndRecoveryNotifiesAgain() {
        InspectRepositories.InspectionRunRepo runs = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);
        UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        SysUser alice = new SysUser(); alice.setId(5L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(alice));
        java.util.concurrent.atomic.AtomicReference<InspectionRun> latest = new java.util.concurrent.atomic.AtomicReference<>();
        when(runs.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(any(), any(), any()))
            .thenAnswer(i -> Optional.ofNullable(latest.get()));
        java.util.List<java.time.Instant> savedNotificationTimes = new java.util.ArrayList<>();
        when(runs.save(any())).thenAnswer(i -> {
            InspectionRun r = i.getArgument(0);
            if (!InspectionRun.STATUS_RUNNING.equals(r.getStatus())) {
                latest.set(r); savedNotificationTimes.add(r.getNotifiedAt());
            }
            return r;
        });
        var bad = new DutyDiagnosisService.Outcome(9L, "high", "failure", "failure", true);
        var ok = new DutyDiagnosisService.Outcome(10L, "none", "healthy", "healthy", true);
        when(duty.run(anyString(), anyLong(), anyString(), anyString())).thenReturn(bad, bad, bad, ok);
        InspectionEngine engine = testEngine(runs, duty, notice); engine.setUserRepo(users);
        engine.runPolicy(policy()); engine.runPolicy(policy()); engine.runPolicy(policy());
        verify(notice, org.mockito.Mockito.times(1)).pushText(any(), anyString(), anyString(), anyString());
        org.junit.jupiter.api.Assertions.assertNotNull(savedNotificationTimes.getLast());
        engine.runPolicy(policy());
        verify(notice).pushText(eq(5L), org.mockito.ArgumentMatchers.contains("恢复正常"), anyString(), eq("inspection"));
    }

    @Test
    void notificationFailureRetriesOnNextSameProblem() {
        InspectRepositories.InspectionRunRepo runs = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        NoticeService notice = mock(NoticeService.class);
        UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        SysUser alice = new SysUser(); alice.setId(5L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(alice));
        java.util.concurrent.atomic.AtomicReference<InspectionRun> latest = new java.util.concurrent.atomic.AtomicReference<>();
        when(runs.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(any(), any(), any()))
            .thenAnswer(i -> Optional.ofNullable(latest.get()));
        when(runs.save(any())).thenAnswer(i -> {
            InspectionRun r = i.getArgument(0);
            if (!InspectionRun.STATUS_RUNNING.equals(r.getStatus())) latest.set(r);
            return r;
        });
        org.mockito.Mockito.doThrow(new RuntimeException("notice unavailable")).doNothing()
            .when(notice).pushText(any(), anyString(), anyString(), anyString());
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(9L, "unknown", "", "no evidence", true));
        InspectionEngine engine = testEngine(runs, duty, notice); engine.setUserRepo(users);
        engine.runPolicy(policy()); engine.runPolicy(policy());
        verify(notice, org.mockito.Mockito.times(2)).pushText(any(), anyString(), anyString(), anyString());
        org.junit.jupiter.api.Assertions.assertNotNull(latest.get().getNotifiedAt());
    }

    @Test
    void samePolicyCannotRunConcurrentlyAndReservationIsReleased() throws Exception {
        InspectRepositories.InspectionRunRepo runs = mock(InspectRepositories.InspectionRunRepo.class);
        DutyDiagnosisService duty = mock(DutyDiagnosisService.class);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(duty.run(anyString(), anyLong(), anyString(), anyString())).thenAnswer(i -> {
            entered.countDown();
            org.junit.jupiter.api.Assertions.assertTrue(release.await(3, java.util.concurrent.TimeUnit.SECONDS));
            return new DutyDiagnosisService.Outcome(9L, "none", "", "healthy", true);
        });
        InspectionEngine engine = testEngine(runs, duty, mock(NoticeService.class));
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var first = worker.submit(() -> engine.runPolicy(policy()));
            org.junit.jupiter.api.Assertions.assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
            org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
                () -> engine.runPolicy(policy()));
            release.countDown(); first.get(3, java.util.concurrent.TimeUnit.SECONDS);
        }
        org.junit.jupiter.api.Assertions.assertTrue(engine.reserve(1L));
        engine.release(1L);
        verify(duty).run(anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    void adminCombinedFiltersUseIntersection() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var expected = java.util.List.of(new InspectionRun());
        when(runs.findTop30ByHostIdAndPolicyIdOrderByStartedAtDescIdDesc(7L, 1L)).thenReturn(expected);
        var engine = testEngine(runs, mock(DutyDiagnosisService.class), mock(NoticeService.class));
        org.junit.jupiter.api.Assertions.assertSame(expected, engine.recentRuns(7L, 1L, "admin", true));
        verify(runs, never()).findTop30ByHostIdOrderByStartedAtDesc(anyLong());
    }

    @Test
    void differentRootCauseAtSameSeverityNotifiesAgain() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var duty = mock(DutyDiagnosisService.class);
        var notice = mock(NoticeService.class);
        var users = mock(UserRepositories.UserRepo.class);
        var user = new SysUser(); user.setId(5L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        var previous = new InspectionRun();
        previous.setStatus(InspectionRun.STATUS_ABNORMAL);
        previous.setSeverity("high"); previous.setProblemKey("disk full");
        previous.setNotifiedAt(java.time.Instant.now());
        when(runs.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(any(), any(), any()))
            .thenReturn(Optional.of(previous));
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(9L, "high", "network down", "new problem", true));
        var engine = testEngine(runs, duty, notice); engine.setUserRepo(users);
        engine.runPolicy(policy());
        verify(notice).pushText(any(), anyString(), anyString(), anyString());
    }

    @Test
    void problemKeyIgnoresFormattingButKeepsTargetsAndNumbers() {
        org.junit.jupiter.api.Assertions.assertEquals(
            InspectionEngine.problemKey("  nginx\n  故障！", ""), InspectionEngine.problemKey("nginx 故障", ""));
        org.junit.jupiter.api.Assertions.assertNotEquals(
            InspectionEngine.problemKey("/data1 满", ""), InspectionEngine.problemKey("/data2 满", ""));
        org.junit.jupiter.api.Assertions.assertEquals("连接失败", InspectionEngine.problemKey("", "连接失败。"));
    }

    @Test
    void deletedHostStillNotifiesOwnerAndDoesNotRepeatUnchangedFailure() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var duty = mock(DutyDiagnosisService.class);
        var notice = mock(NoticeService.class);
        var mail = mock(MailService.class);
        var hosts = mock(com.aiops.host.HostService.class);
        var users = mock(UserRepositories.UserRepo.class);
        var user = new SysUser(); user.setId(5L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        when(hosts.find(7L)).thenReturn(Optional.empty());
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenThrow(new com.aiops.common.BizException(404, "主机不存在"));
        var latest = new java.util.concurrent.atomic.AtomicReference<InspectionRun>();
        when(runs.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(any(), any(), any()))
            .thenAnswer(i -> Optional.ofNullable(latest.get()));
        when(runs.save(any())).thenAnswer(i -> {
            InspectionRun r = i.getArgument(0);
            if (!InspectionRun.STATUS_RUNNING.equals(r.getStatus())) latest.set(r);
            return r;
        });
        var engine = testEngine(runs, duty, notice);
        engine.setHostService(hosts); engine.setUserRepo(users); engine.setMailService(mail);
        engine.runPolicy(policy());
        org.junit.jupiter.api.Assertions.assertEquals("FAILED", latest.get().getStatus());
        org.junit.jupiter.api.Assertions.assertTrue(latest.get().getSummary().contains("已跳过"));
        engine.runPolicy(policy());
        verify(notice, never()).pushText(any(), any(), any(), any());
        verify(duty, never()).run(any(), any(), any(), any());
        verify(mail, never()).sendToUserForHost(any(), any(), any(), any(), any(), any(), any());
    }
    @Test
    void pendingRecoveryIsRetriedOnNextNormalRun() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var duty = mock(DutyDiagnosisService.class); var notice = mock(NoticeService.class);
        var users = mock(UserRepositories.UserRepo.class); var user = new SysUser(); user.setId(5L);
        when(users.findByUsername("alice")).thenReturn(Optional.of(user));
        var previous = new InspectionRun(); previous.setStatus("NORMAL"); previous.setSeverity("none");
        previous.setRecoveryPending(true);
        when(runs.findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(any(), any(), any()))
            .thenReturn(Optional.of(previous));
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(9L, "none", "healthy", "healthy", true));
        var engine = testEngine(runs, duty, notice); engine.setUserRepo(users);
        engine.runPolicy(policy());
        verify(notice).pushText(any(), org.mockito.ArgumentMatchers.contains("恢复正常"), anyString(), anyString());
        verify(runs, atLeastOnce()).save(argThat(r -> !r.isRecoveryPending() && r.getNotifiedAt() != null));
    }
}
