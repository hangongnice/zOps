package com.aiops.schedule;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostAddressGuard;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 定时任务的归属权限测试。
 *
 * <p>规则：「谁的主机 + 谁的任务」——和主机归属用同一把尺子：
 * ① 定时任务只能建在自己名下��主机上；
 * ② 只有创建人本人能改、删、立即执行它；
 * ③ 真正执行前再复核一次主机归属（历史脏数据也不放过）；
 * ④ 执行（含被护栏拒绝）必须落审计。
 *
 * <p>回归背景：修复前 create/update/delete/runNow 全部不校验归属，
 * 且执行路径完全不过 {@code assertCanUse}，任何登录用户都能把任务指向
 * 别人的主机，到点后用别人的 SSH 凭据执行命令并把输出拿回自己手里。
 */
@ExtendWith(MockitoExtension.class)
class ScheduleServiceOwnershipTest {

    @Mock TaskRepositories.ScheduledTaskRepo repo;
    @Mock HostRepositories.HostRepo hostRepo;
    @Mock SecurityService crypto;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock ScheduleRunLog runLog;

    private ScheduleService service;

    private static final Long OWN_HOST = 1L;
    private static final Long OTHER_HOST = 2L;
    private static final Long TASK_ID = 100L;

    @BeforeEach
    void setUp() {
        HostService hostService = new HostService(hostRepo, crypto, new HostAddressGuard());
        service = new ScheduleService(repo, hostService, ssh, new CommandGuard(), audit);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "runLog", runLog);
    }

    private Host host(Long id, String owner) {
        Host h = new Host();
        h.setId(id);
        h.setName("host-" + id);
        h.setHost("10.0.0." + id);
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("enc");
        h.setHostKeyFp("fixture");
        h.setCreatedBy(owner);
        return h;
    }

    private ScheduledTask task(Long id, String owner, Long hostId) {
        ScheduledTask t = new ScheduledTask();
        t.setId(id);
        t.setName("t-" + id);
        t.setCronExpr("* * * * *");
        t.setHostId(hostId);
        t.setCommand("df -h");
        t.setEnabled(1);
        t.setCreatedBy(owner);
        return t;
    }

    private ScheduledTask req(Long hostId) {
        ScheduledTask r = new ScheduledTask();
        r.setName("nightly");
        // 与前端默认值/预设一致：标准 5 段 Unix cron
        r.setCronExpr("* * * * *");
        r.setHostId(hostId);
        r.setCommand("df -h");
        r.setEnabled(1);
        return r;
    }

    // ==================== 导入：同名跳过、主机不可用跳过 ====================

    @Test
    void importSkipsDuplicatesAndUnusableHosts() {
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        when(repo.findByCreatedByOrderByIdAsc("alice")).thenReturn(List.of(task(1L, "alice", OWN_HOST)));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class)))
            .thenAnswer(inv -> inv.getArgument(0));

        ScheduledTask dup = req(OWN_HOST);
        dup.setName("t-1");
        ScheduledTask ok = req(OWN_HOST);
        ok.setName("新任务");
        ScheduledTask badHost = req(OTHER_HOST);
        badHost.setName("别人主机");

        ScheduleService.ImportResult r = service.importAll(List.of(dup, ok, badHost), "alice");

        assertEquals(1, r.imported());
        assertTrue(r.skipped().stream().anyMatch(s -> s.contains("t-1")),
            "同名任务应跳过：" + r.skipped());
        assertTrue(r.skipped().stream().anyMatch(s -> s.contains("别人主机")),
            "主机不可用的条目应跳过：" + r.skipped());
    }

    // ==================== create：主机归属 ====================

    @Test
    void unverifiedHostAllowsDisabledDraftOnly() {
        Host pending = host(OWN_HOST, "alice");
        pending.setHostKeyFp(null);
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(pending));
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, "alice", OWN_HOST)));
        when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));
        var request = req(OWN_HOST);
        request.setEnabled(null);
        assertEquals(409, assertThrows(BizException.class, () -> service.create(request, "alice")).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> service.update(TASK_ID, request, "alice")).getCode());
        assertEquals(0, service.importAll(List.of(request), "alice").imported());
        assertEquals(409, assertThrows(BizException.class, () -> service.runNow(TASK_ID, "alice")).getCode());
        request.setEnabled(0);
        assertEquals(0, service.create(request, "alice").getEnabled());
    }

    @Test
    void createOnOwnHostSucceeds() {
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        ScheduledTask saved = service.create(req(OWN_HOST), "alice");

        assertEquals("alice", saved.getCreatedBy());
    }

    /**
     * cron 兼容：界面给的是标准 5 段 Unix cron，后端要能收下并归一成 6 段存储。
     *
     * <p>回归背景：修复前直接 {@code CronExpression.parse(5 段)} 必然抛异常，
     * 前端默认值 {@code 0 9 * * *} 和四个预设全部被拒，整个定时任务功能不可用。
     */
    @Test
    void fiveFieldUnixCronIsAcceptedAndNormalized() {
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        for (String expr : new String[]{"0 9 * * *", "0 * * * *", "*/10 * * * *", "* * * * *"}) {
            ScheduledTask r = req(OWN_HOST);
            r.setCronExpr(expr);
            ScheduledTask saved = service.create(r, "alice");
            assertEquals("0 " + expr, saved.getCronExpr(), "cron 应归一成 6 段：" + expr);
        }
    }

    @Test
    void sixFieldSpringCronStillAccepted() {
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        ScheduledTask r = req(OWN_HOST);
        r.setCronExpr("0 0 9 * * *");
        ScheduledTask saved = service.create(r, "alice");

        assertEquals("0 0 9 * * *", saved.getCronExpr());
    }

    @Test
    void invalidCronIsRejected() {
        ScheduledTask r = req(OWN_HOST);
        r.setCronExpr("not a cron");
        assertThrows(BizException.class, () -> service.create(r, "alice"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bob", "alice2", "ops-user"})
    void createOnForeignHostIsRejected(String owner) {
        when(hostRepo.findById(OTHER_HOST)).thenReturn(Optional.of(host(OTHER_HOST, owner)));

        BizException e = assertThrows(BizException.class,
            () -> service.create(req(OTHER_HOST), "alice"));

        assertEquals(403, e.getCode());
        verify(repo, never()).save(any(ScheduledTask.class));
    }

    // ==================== update / delete / runNow：任务归属 ====================

    @ParameterizedTest
    @ValueSource(strings = {"bob", "alice2", "ops-user"})
    void updateByOtherUserIsRejected(String owner) {
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, owner, OWN_HOST)));

        BizException e = assertThrows(BizException.class,
            () -> service.update(TASK_ID, req(OWN_HOST), "alice"));

        assertEquals(403, e.getCode());
        verify(repo, never()).save(any(ScheduledTask.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bob", "alice2", "ops-user"})
    void deleteByOtherUserIsRejected(String owner) {
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, owner, OWN_HOST)));

        BizException e = assertThrows(BizException.class,
            () -> service.delete(TASK_ID, "alice"));

        assertEquals(403, e.getCode());
        verify(repo, never()).delete(any(ScheduledTask.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bob", "alice2", "ops-user"})
    void runNowByOtherUserIsRejectedAndNeverConnects(String owner) {
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, owner, OWN_HOST)));

        BizException e = assertThrows(BizException.class,
            () -> service.runNow(TASK_ID, "alice"));

        assertEquals(403, e.getCode());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void retiredOwnerCannotRunScheduledCommand() {
        UserRepositories.UserRepo users = org.mockito.Mockito.mock(UserRepositories.UserRepo.class);
        SysUser retired = new SysUser();
        retired.setUsername("alice");
        retired.setStatus(SysUser.STATUS_RETIRED);
        when(users.findByUsername("alice")).thenReturn(Optional.of(retired));
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, "alice", OWN_HOST)));
        HostService hosts = new HostService(hostRepo, crypto, new HostAddressGuard());
        ScheduleService guarded = new ScheduleService(repo, hosts, ssh,
            new CommandGuard(), audit, users);
        org.springframework.test.util.ReflectionTestUtils.setField(guarded, "runLog", runLog);

        assertThrows(BizException.class, () -> guarded.runNow(TASK_ID, "alice"));
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    // ==================== 执行前复核主机归属 ====================

    @Test
    void tickDoesNotRunTaskPointingAtForeignHost() {
        // 历史脏数据：任务属于 alice，却指向 bob 的主机。
        ScheduledTask blocked = task(TASK_ID, "alice", OTHER_HOST);
        blocked.setLastSuccess(1);
        blocked.setLastResult("old success");
        when(repo.findByEnabled(1)).thenReturn(List.of(blocked));
        when(repo.findById(blocked.getId())).thenReturn(Optional.of(blocked));
        when(hostRepo.findById(OTHER_HOST)).thenReturn(Optional.of(host(OTHER_HOST, "bob")));

        service.tick();


        assertEquals(1, blocked.getEnabled());


        verify(runLog).finish(any(), eq(blocked), any(), eq("NOT_RUN"), org.mockito.ArgumentMatchers.contains("执行失败"));
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
        verify(audit, never()).recordForHost(any(), anyString(), anyString(), anyString(),
            org.mockito.ArgumentMatchers.anyBoolean(), anyString(),
            any(), any(), any(), anyInt());
    }

    @Test
    void tickPausesMissingHostAndContinuesWithOtherTasks() {
        ScheduledTask missing = task(TASK_ID, "alice", OTHER_HOST);
        ScheduledTask healthy = task(TASK_ID + 1, "alice", OWN_HOST);
        when(repo.findByEnabled(1)).thenReturn(List.of(missing, healthy));
        when(repo.findById(missing.getId())).thenReturn(Optional.of(missing));
        when(repo.findById(healthy.getId())).thenReturn(Optional.of(healthy));
        when(hostRepo.findById(OTHER_HOST)).thenReturn(Optional.empty());
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        when(crypto.decrypt(anyString())).thenReturn("pw");
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 12L, false, null));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        service.tick();




        verify(runLog).finish(any(), eq(missing), any(), eq("NOT_RUN"), org.mockito.ArgumentMatchers.contains("重新选择主机"));
        verify(repo).disableMissingHost(missing.getId(), missing.getHostId());
        assertEquals(1, healthy.getEnabled());
        assertEquals(1, healthy.getLastSuccess());
        verify(ssh).exec(any(), eq("pw"), eq("df -h"), anyInt());
    }

    /**
     * 到点真的会跑。
     *
     * <p>回归背景：修复前 {@code cron.next(Instant)} 抛 UnsupportedTemporalTypeException，
     * 又被 {@code catch (RuntimeException) { return false; }} 吞掉，due() 恒为 false，
     * 定时任务建了也永远不会自动触发。这里用「每分钟」的表达式钉住这条链路。
     */
    @Test
    void tickRunsDueTaskOnOwnHost() {
        ScheduledTask dueTask = task(TASK_ID, "alice", OWN_HOST);
        when(repo.findByEnabled(1)).thenReturn(List.of(dueTask));
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(dueTask));
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        when(crypto.decrypt(anyString())).thenReturn("pw");
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "Filesystem  Size", "", 12L, false, null));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        service.tick();

        verify(ssh).exec(any(), eq("pw"), eq("df -h"), anyInt());
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> OWN_HOST.equals(h.getId())), eq("alice"), eq("df -h"),
            eq(com.aiops.audit.CommandAudit.SOURCE_SCHEDULE), eq(true),
            eq(null), eq(0), eq("Filesystem  Size"), eq(""), eq(12L));
    }

    // ==================== 审计留痕 ====================

    @Test
    void runNowDistinguishesLostExitStatusFromKnownFailures() {
        var task = task(TASK_ID, "alice", OWN_HOST);
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        when(crypto.decrypt(anyString())).thenReturn("pw");
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecResult(null, "partial stdout", "", 12, false, null),
            new SshExecResult(null, "", "", 12, false, "authentication failed", true),
            new SshExecResult(2, "", "nonzero exit", 12, false, null));
        var unknown = service.runNow(TASK_ID, "alice");
        assertEquals(true, unknown.get("uncertain"));
        assertTrue(unknown.get("result").toString().contains("partial stdout"));
        verify(runLog).finish(any(), eq(task), any(), eq("UNKNOWN"), eq(unknown.get("result").toString()));
        assertEquals(false, service.runNow(TASK_ID, "alice").get("uncertain"));
        assertEquals(false, service.runNow(TASK_ID, "alice").get("uncertain"));
        verify(runLog, org.mockito.Mockito.times(2)).finish(any(), eq(task), any(), eq("FAILED"), anyString());
    }

    @Test
    void successfulRunIsAudited() {
        when(repo.findById(TASK_ID)).thenReturn(Optional.of(task(TASK_ID, "alice", OWN_HOST)));
        when(hostRepo.findById(OWN_HOST)).thenReturn(Optional.of(host(OWN_HOST, "alice")));
        when(crypto.decrypt(anyString())).thenReturn("pw");
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "Filesystem  Size", "", 12L, false, null));
        org.mockito.Mockito.lenient().when(repo.save(any(ScheduledTask.class))).thenAnswer(inv -> inv.getArgument(0));

        assertDoesNotThrow(() -> service.runNow(TASK_ID, "alice"));

        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> OWN_HOST.equals(h.getId())), eq("alice"), eq("df -h"),
            eq(com.aiops.audit.CommandAudit.SOURCE_SCHEDULE), eq(true),
            eq(null), eq(0), eq("Filesystem  Size"), eq(""), eq(12L));
    }

    @Test void recentHistoryRestrictsRunsToVisibleTaskIds() {
        var mine = new ScheduleRun(); mine.taskId = 7L;
        var other = new ScheduleRun(); other.taskId = 8L;
        when(repo.findByCreatedByOrderByIdAsc("alice")).thenReturn(List.of(task(7L, "alice", 1L), task(8L, "bob", 2L)));
        when(runLog.recentForTasks(List.of(7L))).thenReturn(List.of(mine, other));
        var records = service.recentHistory("alice", false);
        assertEquals(List.of(new ScheduleService.TaskRunView(7L, "t-7", 1L, mine)), records);
        verify(runLog).recentForTasks(List.of(7L));
    }
}
