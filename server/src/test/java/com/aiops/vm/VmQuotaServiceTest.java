package com.aiops.vm;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import com.aiops.team.Team;
import com.aiops.team.TeamInvitation;
import com.aiops.team.TeamInvitationRepository;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 团队虚拟机配额分配、归属校验与额度审批流测试（真库 H2）。 */
@SpringBootTest
@ActiveProfiles("test")
class VmQuotaServiceTest {

    @Autowired VmQuotaService quotaService;
    @Autowired TeamVmQuotaRepository quotaRepo;
    @Autowired TeamVmAllocationRepository allocRepo;
    @Autowired TeamVmQuotaRequestRepository requestRepo;
    @Autowired TeamService teamService;
    @Autowired TeamRepository teamRepo;
    @Autowired TeamMemberRepository memberRepo;
    @Autowired TeamInvitationRepository invitationRepo;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired NoticeRepositories.NoticeRepo noticeRepo;
    @Autowired SystemConfigService configService;

    @BeforeEach
    void clean() {
        requestRepo.deleteAll();
        allocRepo.deleteAll();
        quotaRepo.deleteAll();
        noticeRepo.deleteAll();
        invitationRepo.deleteAll();
        memberRepo.deleteAll();
        teamRepo.deleteAll();
        hostRepo.deleteAll();
        configService.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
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
        return teamService.createTeam("vm-team-" + UUID.randomUUID().toString().substring(0, 6), "vm", owner);
    }

    private void join(Team team, SysUser inviter, SysUser invitee, TeamRole role) {
        TeamInvitation inv = teamService.inviteMember(team.getId(), invitee.getId(), role, inviter.getId());
        teamService.acceptInvitation(inv.getId(), invitee.getId());
    }

    private Host host(Team team, SysUser owner, String name) {
        Host h = new Host();
        h.setName(name);
        h.setHost("10.0.1." + (10 + Math.abs(name.hashCode() % 200)));
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("enc");
        h.setCreatedBy(owner.getUsername());
        h.setTeamId(team == null ? null : team.getId());
        return hostRepo.save(h);
    }

    @Test
    void migration109ScriptIsValidAndIdempotentOnH2MysqlMode() throws Exception {
        String sql = Files.readString(Path.of("../sql/109_vm_team_quota.sql"));
        assertFalse(sql.toUpperCase().contains("USE AIOPS"), "迁移脚本不应硬编码 USE aiops");
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = org.springframework.jdbc.core.simple.JdbcClient.create(ds);
        for (int pass = 0; pass < 2; pass++) {
            for (String stmt : sql.split(";")) {
                if (!stmt.isBlank()) db.sql(stmt).update();
            }
        }
        assertEquals(0L, db.sql("SELECT COUNT(*) FROM team_vm_quota").query(Long.class).single());
        assertEquals(0L, db.sql("SELECT COUNT(*) FROM team_vm_allocation").query(Long.class).single());
        assertEquals(0L, db.sql("SELECT COUNT(*) FROM team_vm_quota_request").query(Long.class).single());
    }

    @Test
    void operatorQuotaEnforcedAcrossMultipleHostsAndRequestsApplyOnApprove() {
        SysUser admin = user("admin");
        SysUser op = user("op");
        SysUser ro = user("ro");
        Team t = team(admin);
        join(t, admin, op, TeamRole.OPERATOR);
        join(t, admin, ro, TeamRole.READONLY);
        Host h1 = host(t, admin, "kvm-1");
        Host h2 = host(t, admin, "kvm-2");

        // 未分配额度前，运维成员无法创建虚拟机
        BizException noQuota = assertThrows(BizException.class,
            () -> quotaService.reserveForCreate(h1, "vm-a", 2, 2048, 20, null, op.getUsername()));
        assertEquals(400, noQuota.getCode());
        assertTrue(noQuota.getMessage().contains("尚未为您分配虚拟机额度"));

        // 只读成员不能提交额度申请
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.submitRequest(t.getId(), 2, 4, 4096, 50, "需要测试机", ro)).getCode());

        // 运维成员发起额度申请，管理员收到通知；同一人不能重复提交 PENDING
        TeamVmQuotaRequest req = quotaService.submitRequest(t.getId(), 2, 4, 4096, 60, "部署双节点测试环境", op);
        assertEquals(TeamVmQuotaRequest.STATUS_PENDING, req.getStatus());
        assertEquals(1L, quotaService.pendingRequestCount(t.getId(), admin));
        assertEquals(409, assertThrows(BizException.class,
            () -> quotaService.submitRequest(t.getId(), 3, 6, 8192, 100, "重复提交", op)).getCode());

        // 运维成员不能自己审批
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.approveRequest(t.getId(), req.getId(), "自批", op)).getCode());

        // 管理员批准后额度自动生效
        TeamVmQuotaRequest approved = quotaService.approveRequest(t.getId(), req.getId(), "同意测试额度", admin);
        assertEquals(TeamVmQuotaRequest.STATUS_APPROVED, approved.getStatus());
        assertEquals(0L, quotaService.pendingRequestCount(t.getId(), admin));

        // 跨两台宿主机创建虚拟机，汇总校验生效
        var r1 = quotaService.reserveForCreate(h1, "vm-1", 2, 2048, 30, null, op.getUsername());
        quotaService.confirmCreate(r1);
        var r2 = quotaService.reserveForCreate(h2, "vm-2", 2, 2048, 30, null, op.getUsername());
        quotaService.confirmCreate(r2);

        // 第三台超过台数/CPU/内存/磁盘限制
        BizException over = assertThrows(BizException.class,
            () -> quotaService.reserveForCreate(h2, "vm-3", 1, 1024, 10, null, op.getUsername()));
        assertEquals(400, over.getCode());
        assertTrue(over.getMessage().contains("超出已分配虚拟机额度"));

        // 升配超出额度同样被拦截，降配放行
        assertEquals(400, assertThrows(BizException.class,
            () -> quotaService.beginConfigUpdate(h1, "vm-1", 3, 2048, op.getUsername())).getCode());
        var shrink = quotaService.beginConfigUpdate(h1, "vm-1", 1, 1024, op.getUsername());
        assertEquals(2, shrink.previousVcpus());

        // 扩容磁盘超出额度被拦截
        assertEquals(400, assertThrows(BizException.class,
            () -> quotaService.beginDiskResize(h1, "vm-1", 40, op.getUsername())).getCode());

        // 删掉一台后额度立刻释放
        quotaService.onVmRemoved(h2, "vm-2");
        var overview = quotaService.overview(t.getId(), null, op);
        assertEquals(1, overview.myQuota().usedVms());
        assertEquals(1, overview.myQuota().usedVcpus());
        assertEquals(1024, overview.myQuota().usedMemoryMb());
        assertEquals(30, overview.myQuota().usedDiskGb());
    }

    @Test
    void ownershipAssignmentReclaimAndSelfApprovalGuard() {
        SysUser admin1 = user("admin1");
        SysUser admin2 = user("admin2");
        SysUser op1 = user("op1");
        SysUser op2 = user("op2");
        Team t = team(admin1);
        join(t, admin1, admin2, TeamRole.ADMIN);
        join(t, admin1, op1, TeamRole.OPERATOR);
        join(t, admin1, op2, TeamRole.OPERATOR);
        Host h = host(t, admin1, "kvm-shared");

        // 同步宿主机上的存量虚拟机（默认未分配）
        quotaService.syncHostOverview(h, List.of(
            new VmModels.VmItem("legacy-vm", "running", 2, 2097152, true, "uuid-1", "hvm")
        ));

        quotaService.syncHostOverview(h, null);
        quotaService.syncHostOverview(h, List.of(
            new VmModels.VmItem("legacy-vm", "未知", 0, 0, false, "", "")
        ));
        var preserved = allocRepo.findByHostIdAndVmName(h.getId(), "legacy-vm").orElseThrow();
        assertEquals(2, preserved.getVcpus());
        assertEquals(2048, preserved.getMemoryMb());
        assertEquals("uuid-1", preserved.getVmUuid());

        // 未分配时，普通成员无权操作，管理员有权操作
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.assertCanOperateVm(h, "legacy-vm", op1.getUsername())).getCode());
        quotaService.assertCanOperateVm(h, "legacy-vm", admin1.getUsername());

        // 管理员分配给 op1 后，op1 可操作、op2 仍被拒绝
        var assigned = quotaService.assignVm(t.getId(), h.getId(), "legacy-vm", op1.getId(), null, null, null, admin1);
        assertEquals(op1.getId(), assigned.ownerUserId());
        quotaService.assertCanOperateVm(h, "legacy-vm", op1.getUsername());
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.assertCanOperateVm(h, "legacy-vm", op2.getUsername())).getCode());

        // 管理员收回后，op1 再次无权操作
        var reclaimed = quotaService.assignVm(t.getId(), h.getId(), "legacy-vm", null, null, null, null, admin1);
        assertNull(reclaimed.ownerUserId());
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.assertCanOperateVm(h, "legacy-vm", op1.getUsername())).getCode());

        // 管理员也不能自批自己发起的额度申请，但另一名管理员可以批，或本人可撤回
        TeamVmQuotaRequest selfReq = quotaService.submitRequest(t.getId(), 5, 16, 16384, 200, "申请管理员额度", admin1);
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.approveRequest(t.getId(), selfReq.getId(), "自批", admin1)).getCode());
        assertEquals(TeamVmQuotaRequest.STATUS_CANCELED,
            quotaService.cancelRequest(t.getId(), selfReq.getId(), admin1).getStatus());

        // 过期申请不能批准
        TeamVmQuotaRequest expired = quotaService.submitRequest(t.getId(), 4, 8, 8192, 100, "测试过期", op1);
        expired.setExpiresAt(Instant.now().minusSeconds(60));
        requestRepo.save(expired);
        assertEquals(400, assertThrows(BizException.class,
            () -> quotaService.approveRequest(t.getId(), expired.getId(), "迟到审批", admin2)).getCode());
    }

    @Test
    void vmServiceBlocksOverQuotaBeforeTouchingSshAndRollsBackOnSshFailure() {
        SysUser admin = user("admin");
        SysUser op = user("op");
        Team t = team(admin);
        join(t, admin, op, TeamRole.OPERATOR);
        Host h = host(t, admin, "kvm-real");
        quotaService.setMemberQuota(t.getId(), op.getId(), 1, 2, 2048, 20, admin);

        HostService mockHostService = mock(HostService.class);
        SshExecutor mockSsh = mock(SshExecutor.class);
        SshReadGate mockGate = mock(SshReadGate.class);
        AuditQueryService mockAudit = mock(AuditQueryService.class);
        when(mockGate.acquire(anyLong())).thenReturn(mock(SshReadGate.Permit.class));
        when(mockHostService.require(h.getId())).thenReturn(h);
        when(mockHostService.decryptPassword(h)).thenReturn("pw");

        VmService vmService = new VmService(mockHostService, mockSsh, mockGate, mockAudit, userRepo, configService, org.mockito.Mockito.mock(com.aiops.managed.ManagedExecutor.class));
        vmService.setVmQuota(quotaService);

        // 超出 vCPU 额度时在发起 SSH 之前直接拦截
        assertEquals(400, assertThrows(BizException.class,
            () -> vmService.create(h.getId(), new VmService.CreateVmRequest("too-big", 4, 1024, 10, ""), op.getUsername())).getCode());
        verify(mockSsh, never()).exec(any(), anyString(), anyString(), anyInt());

        // 额度内但 SSH 失败时，预占额度必须回滚释放
        when(mockSsh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1, "@@VOL_FAIL", "", 10, false, null));
        assertEquals(502, assertThrows(BizException.class,
            () -> vmService.create(h.getId(), new VmService.CreateVmRequest("fail-vm", 2, 2048, 20, ""), op.getUsername())).getCode());
        assertEquals(0, quotaService.overview(t.getId(), null, op).myQuota().usedVms());

        // 个人版模式下完全放开治理接口禁用与个人主机直通
        configService.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        assertEquals(403, assertThrows(BizException.class,
            () -> quotaService.overview(t.getId(), null, admin)).getCode());
        assertFalse(quotaService.isTeamGovernanceActive(h));
    }
}
