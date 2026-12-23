package com.aiops.config;

import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmReviewer;
import com.aiops.notice.NoticeService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import com.aiops.version.FileVersionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 全自动完全放行模式（个人版/团队版）、强制文件版本保护及审批开通完整验证。 */
class FullAutoModeIntegrationTest {

    private SystemConfigService config;
    private HostService hostService;
    private SshExecutor ssh;
    private AuditQueryService audit;
    private UserRepositories.UserRepo userRepo;
    private FileVersionService fileVersions;
    private NoticeService notices;
    private ExecCommandTool tool;
    private Host host;
    private ToolContext deployCtx;

    @BeforeEach
    void setUp() {
        config = mock(SystemConfigService.class);
        hostService = mock(HostService.class);
        ssh = mock(SshExecutor.class);
        audit = mock(AuditQueryService.class);
        userRepo = mock(UserRepositories.UserRepo.class);
        fileVersions = mock(FileVersionService.class);
        notices = mock(NoticeService.class);

        when(config.permissionMode()).thenReturn(PermissionMode.FULL_AUTO);
        when(config.all()).thenReturn(Map.of());

        SysUser u = new SysUser();
        u.setId(7L);
        u.setUsername("tester");
        u.setStatus(1);
        when(userRepo.findByUsername("tester")).thenReturn(Optional.of(u));

        host = new Host();
        host.setId(1L);
        host.setName("debian-13");
        when(hostService.require(1L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("pw");
        when(ssh.exec(eq(host), eq("pw"), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 10, false, null));
        when(ssh.defaultExecTimeoutSeconds()).thenReturn(20);

        tool = new ExecCommandTool(hostService, ssh, new CommandGuard(config), audit, config, userRepo);
        tool.setFileVersions(fileVersions);
        tool.setNotices(notices);

        deployCtx = new ToolContext("tester", 1L, null, TaskMode.DEPLOY);
    }

    @SuppressWarnings("unchecked")
    private void enableFileVersionProtection() {
        when(fileVersions.beforeAiWrite(eq(host), eq("tester"), isNull(), eq(true), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<SshExecResult>) inv.getArgument(4)).get());
    }

    @Test
    void personalFullAuto_allowsRebootCommandSubstitutionRmAndScripts_whenFileVersionEnabled() {
        when(config.personalMode()).thenReturn(true);
        enableFileVersionProtection();

        for (String cmd : List.of(
            "reboot",
            "systemctl reboot",
            "echo $(uname -r) > /opt/app/kernel.txt",
            "rm -rf /opt/app/cache",
            "bash /tmp/deploy.sh"
        )) {
            ExecCommandTool.Result r = tool.run(Map.of("command", cmd), deployCtx);
            assertFalse(r.isHardBlocked(), cmd + " 不应被硬拒：" + r.getReason());
            assertFalse(r.isNeedsApproval(), cmd + " 不应弹审批");
            assertEquals(0, r.getExitCode(), cmd + " 应直接执行");
        }
        verify(fileVersions, times(5))
            .beforeAiWrite(eq(host), eq("tester"), isNull(), eq(true), any());
    }

    @Test
    void personalFullAutoRequiresInspectableScriptsAndRejectsProtectedPaths() {
        when(config.personalMode()).thenReturn(true);
        enableFileVersionProtection();
        for (String cmd : List.of("python3 -c \"print('/dev/sda')\"", "node -e \"console.log('/etc/hosts')\"",
                "python3 /opt/app/job.py", "perl", "php -r", "ruby -e \"puts '/boot'\"")) {
            assertTrue(tool.run(Map.of("command", cmd), deployCtx).isHardBlocked(), cmd);
        }
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
        assertEquals(0, tool.run(Map.of("command", "python3 -c 'print(42)'"), deployCtx).getExitCode());
    }

    @Test
    void personalFullAuto_stillBlocksExtremeDiskWipeAndUserDenyRule() {
        when(config.personalMode()).thenReturn(true);
        when(config.all()).thenReturn(Map.of(CommandGuard.KEY_DENY, "custom-forbidden *"));
        enableFileVersionProtection();

        for (String cmd : List.of(
            "rm -rf /",
            "sudo rm -rf /etc",
            "mkfs.ext4 /dev/sda1",
            "dd if=/dev/zero of=/dev/sda",
            "kill -9 1",
            "custom-forbidden now"
        )) {
            ExecCommandTool.Result r = tool.run(Map.of("command", cmd), deployCtx);
            assertTrue(r.isHardBlocked(), cmd + " 必须仍被硬拒");
        }
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    @Test
    void teamFullAuto_allowsDangerousWithoutApprovalAndNotifiesAdmin_butStillBlocksRebootAndCmdSub() {
        when(config.personalMode()).thenReturn(false);
        enableFileVersionProtection();

        ExecCommandTool.Result rmRes = tool.run(Map.of("command", "rm -rf /opt/app/tmp"), deployCtx);
        assertFalse(rmRes.isHardBlocked());
        assertFalse(rmRes.isNeedsApproval());
        assertEquals(0, rmRes.getExitCode());
        verify(notices).pushTextToAdmins(contains("全自动放行"), contains("rm -rf /opt/app/tmp"), anyString());

        ExecCommandTool.Result scriptRes = tool.run(Map.of("command", "bash /tmp/run.sh"), deployCtx);
        assertFalse(scriptRes.isHardBlocked());
        assertFalse(scriptRes.isNeedsApproval());

        for (String blocked : List.of("reboot", "echo $(uname -r)", "kubectl delete pod nginx")) {
            ExecCommandTool.Result r = tool.run(Map.of("command", blocked), deployCtx);
            assertTrue(r.isHardBlocked(), "团队版仍必须硬拒：" + blocked);
        }
    }

    @Test
    void fullAuto_blocksWriteWhenFileVersionNotEnabled_butAllowsReadOnly() {
        when(config.personalMode()).thenReturn(true);
        when(fileVersions.beforeAiWrite(eq(host), eq("tester"), isNull(), eq(true), any()))
            .thenThrow(new BizException(409, "主机「debian-13」尚未开启文件版本自动保护"));

        ExecCommandTool.Result writeRes = tool.run(Map.of("command", "rm -rf /opt/app/tmp"), deployCtx);
        assertTrue(writeRes.isHardBlocked(), "未开文件版本保护时全自动完全放行必须拦截写操作");
        assertTrue(writeRes.getReason().contains("文件版本保护"));
        verify(ssh, never()).exec(any(), any(), eq("rm -rf /opt/app/tmp"), anyInt());

        ExecCommandTool.Result roRes = tool.run(Map.of("command", "uname -r"), deployCtx);
        assertFalse(roRes.isHardBlocked(), "只读命令不应被文件版本拦截");
        assertEquals(0, roRes.getExitCode());
    }

    @Test
    void fullAuto_skipsLlmReviewerCompletely() {
        LlmClient llm = mock(LlmClient.class);
        LlmReviewer reviewer = new LlmReviewer(llm, new ObjectMapper(), new CommandGuard(), config);
        assertNull(reviewer.reviewIfRequired("rm -rf /opt/app/tmp", "清理", "删掉旧缓存", "debian-13", TaskMode.DEPLOY));
        verifyNoInteractions(llm);
    }

    @Test
    void teamApprovalLifecycle_defaultClosedThenSubmitApproveAndRevoke() {
        Map<String, SysConfig> cfgRows = new LinkedHashMap<>();
        NoticeRepositories.SysConfigRepo cfgRepo = mock(NoticeRepositories.SysConfigRepo.class);
        when(cfgRepo.findAll()).thenAnswer(inv -> List.copyOf(cfgRows.values()));
        when(cfgRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(cfgRows.get(inv.getArgument(0))));
        when(cfgRepo.save(any(SysConfig.class))).thenAnswer(inv -> {
            SysConfig c = inv.getArgument(0);
            cfgRows.put(c.getKey(), c);
            return c;
        });

        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setRole(SysUser.ROLE_ADMIN);
        admin.setStatus(1);

        SysUser member = new SysUser();
        member.setId(9L);
        member.setUsername("alice");
        member.setRole(SysUser.ROLE_USER);
        member.setStatus(1);
        member.setMaxPermissionMode("auto");

        UserRepositories.UserRepo uRepo = mock(UserRepositories.UserRepo.class);
        when(uRepo.findById(1L)).thenReturn(Optional.of(admin));
        when(uRepo.findById(9L)).thenReturn(Optional.of(member));
        when(uRepo.save(any(SysUser.class))).thenAnswer(inv -> inv.getArgument(0));

        List<FullAutoAccessRequest> store = new ArrayList<>();
        AtomicLong idGen = new AtomicLong(100);
        TaskRepositories.FullAutoAccessRequestRepo reqRepo = mock(TaskRepositories.FullAutoAccessRequestRepo.class);
        when(reqRepo.save(any(FullAutoAccessRequest.class))).thenAnswer(inv -> {
            FullAutoAccessRequest r = inv.getArgument(0);
            if (r.getId() == null) r.setId(idGen.incrementAndGet());
            store.removeIf(x -> x.getId().equals(r.getId()));
            store.add(r);
            return r;
        });
        when(reqRepo.findById(anyLong())).thenAnswer(inv ->
            store.stream().filter(x -> x.getId().equals(inv.getArgument(0))).findFirst());
        when(reqRepo.findByUserIdAndStatus(anyLong(), anyString())).thenAnswer(inv ->
            store.stream().filter(x -> x.getUserId().equals(inv.getArgument(0))
                && x.getStatus().equals(inv.getArgument(1))).toList());
        when(reqRepo.findByUserIdOrderByCreatedAtDesc(anyLong())).thenAnswer(inv ->
            store.stream().filter(x -> x.getUserId().equals(inv.getArgument(0))).toList());

        SystemConfigService realConfig = new SystemConfigService(cfgRepo, uRepo);
        realConfig.setFullAutoAccessRepo(reqRepo);
        realConfig.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");

        FullAutoAccessService accessService = new FullAutoAccessService(
            reqRepo, uRepo, realConfig, new IdentityPolicy(realConfig), audit, notices);

        // 默认关闭时不能提交申请
        assertEquals(403, assertThrows(BizException.class,
            () -> accessService.submit(member, "需要自动化部署", 24)).getCode());

        // 开启团队总开关
        realConfig.set(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED, "true");
        FullAutoAccessRequest pending = accessService.submit(member, "测试环境自动化部署", 24);
        assertEquals(FullAutoAccessRequest.STATUS_PENDING, pending.getStatus());
        assertFalse(accessService.hasActiveGrant(member.getId()));

        // 管理员批准后账号上限升为 fullAuto 且有生效授权
        FullAutoAccessRequest approved = accessService.approve(pending.getId(), admin, 24, "允许测试环境使用");
        assertEquals(FullAutoAccessRequest.STATUS_APPROVED, approved.getStatus());
        assertEquals("fullAuto", member.getMaxPermissionMode());
        assertTrue(accessService.hasActiveGrant(member.getId()));
        assertEquals(Boolean.TRUE, accessService.summaryFor(member).get("allowed"));

        // 管理员收回后立即降回 auto
        accessService.revoke(approved.getId(), admin, "阶段结束");
        assertEquals("auto", member.getMaxPermissionMode());
        assertFalse(accessService.hasActiveGrant(member.getId()));
        assertEquals(Boolean.FALSE, accessService.summaryFor(member).get("allowed"));
    }
}
