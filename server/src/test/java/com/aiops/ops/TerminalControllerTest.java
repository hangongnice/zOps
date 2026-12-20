package com.aiops.ops;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TerminalControllerTest {

    @Test
    void executesOnSingleHost() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("pw");

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("uptime", CommandAudit.SOURCE_MANUAL)).thenReturn(GuardDecision.readOnly());

        SshExecutor ssh = mock(SshExecutor.class);
        when(ssh.exec(eq(host), eq("pw"), eq("uptime"), eq(30)))
            .thenReturn(new SshExecResult(0, "up 12 days\n", "", 88, false, null));

        TerminalController c = controller(hostService, ssh, guard);
        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("uptime");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.FALSE, r.getData().get("blocked"));
        List<?> results = (List<?>) r.getData().get("results");
        assertEquals(1, results.size());
        assertEquals("up 12 days\n", ((Map<?, ?>) results.get(0)).get("stdout"));
    }

    @Test
    void dangerousCommandIsBlockedWithoutExecuting() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("rm -rf /tmp/x", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.dangerous("删除操作"));

        SshExecutor ssh = mock(SshExecutor.class);
        TerminalController c = controller(hostService, ssh, guard);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("rm -rf /tmp/x");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.TRUE, r.getData().get("blocked"));
        assertEquals("删除操作", r.getData().get("reason"));
        assertEquals(List.of(), r.getData().get("results"));
        verify(ssh, never()).exec(eq(host), anyString(), anyString(), eq(30));
    }

    @Test
    void interactiveProgramIsRejectedWithHint() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("top", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.normalWrite("未知命令"));

        SshExecutor ssh = mock(SshExecutor.class);
        TerminalController c = controller(hostService, ssh, guard);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("top");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.TRUE, r.getData().get("blocked"));
        assertTrue(String.valueOf(r.getData().get("reason")).contains("top -b -n 1"));
        verify(ssh, never()).exec(eq(host), anyString(), anyString(), eq(30));
    }

    @Test
    void topBatchModeIsAllowed() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("pw");

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("top -b -n 1", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.normalWrite("未知命令"));

        SshExecutor ssh = mock(SshExecutor.class);
        when(ssh.exec(eq(host), eq("pw"), eq("top -b -n 1"), eq(30)))
            .thenReturn(new SshExecResult(0, "top output\n", "", 20, false, null));

        TerminalController c = controller(hostService, ssh, guard);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("top -b -n 1");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.FALSE, r.getData().get("blocked"));
    }

    @Test
    void issuesTicketForOwnHost() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        AuthInterceptor auth = mock(AuthInterceptor.class);
        when(auth.issue(eq("alice"), eq(1L), org.mockito.ArgumentMatchers.anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL),
            org.mockito.ArgumentMatchers.isNull()))
            .thenReturn("tk-123");

        TerminalController c = controller(hostService, mock(SshExecutor.class),
            mock(CommandGuard.class), auth);

        TerminalController.TicketRequest req = new TerminalController.TicketRequest();
        req.setHostId(1L);

        ApiResponse<Map<String, Object>> r = c.ticket(req, requestAs("alice"));

        assertEquals("tk-123", r.getData().get("ticket"));
    }

    @Test
    void rejectsEmptyHostList() {
        TerminalController c = controller(mock(HostService.class), mock(SshExecutor.class),
            mock(CommandGuard.class));

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of());
        req.setCommand("uptime");

        assertThrows(BizException.class, () -> c.exec(req, requestAs("alice")));
    }

    @Test
    void rejectsMoreThanTwentyHosts() {
        TerminalController c = controller(mock(HostService.class), mock(SshExecutor.class),
            mock(CommandGuard.class));

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(java.util.stream.LongStream.rangeClosed(1, 21).boxed().toList());
        req.setCommand("uptime");

        assertThrows(BizException.class, () -> c.exec(req, requestAs("alice")));
    }

    @Test
    void rejectsHostOwnedBySomeoneElse() {
        Host host = hostOwnedBy("bob");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(host, "alice");

        TerminalController c = controller(hostService, mock(SshExecutor.class),
            mock(CommandGuard.class));

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("uptime");

        BizException e = assertThrows(BizException.class, () -> c.exec(req, requestAs("alice")));
        assertTrue(e.getMessage().contains("只有添加这台主机的人"));
    }

    // ==================== 部署权限：终端不能成为绕过变更授权的通道 ====================

    @Test
    void writeWithoutDeployGrant_isBlocked() {
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("systemctl restart nginx", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.normalWrite("修改类操作"));

        SshExecutor ssh = mock(SshExecutor.class);
        TerminalController c = controller(hostService, ssh, guard,
            mock(AuthInterceptor.class), false, com.aiops.config.PermissionMode.DEFAULT);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("systemctl restart nginx");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.TRUE, r.getData().get("blocked"));
        assertTrue(String.valueOf(r.getData().get("reason")).contains("查看权限"),
            "提示必须说明缺少当前资产的写权限：" + r.getData());
        verify(ssh, never()).exec(eq(host), anyString(), anyString(), eq(30));
    }

    @Test
    void readOnlyWithoutDeployGrant_stillRuns() {
        // 收紧的只是「改系统」，只读排查不能被一起挡掉。
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("pw");

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("df -h", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.readOnly());

        SshExecutor ssh = mock(SshExecutor.class);
        when(ssh.exec(eq(host), eq("pw"), eq("df -h"), eq(30)))
            .thenReturn(new SshExecResult(0, "/dev/sda1 40G\n", "", 11, false, null));

        TerminalController c = controller(hostService, ssh, guard,
            mock(AuthInterceptor.class), false, com.aiops.config.PermissionMode.DEFAULT);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("df -h");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.FALSE, r.getData().get("blocked"));
        verify(ssh).exec(eq(host), eq("pw"), eq("df -h"), eq(30));
    }

    @Test
    void writeWithGrant_stillRespectsPlanMode() {
        // 有部署权限也要受「只读规划」约束：授权管的是「能不能变更」，
        // 执行模式管的是「现在要不要变更」，两者是且的关系。
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        CommandGuard guard = mock(CommandGuard.class);
        when(guard.check("systemctl restart nginx", CommandAudit.SOURCE_MANUAL))
            .thenReturn(GuardDecision.normalWrite("修改类操作"));

        SshExecutor ssh = mock(SshExecutor.class);
        TerminalController c = controller(hostService, ssh, guard,
            mock(AuthInterceptor.class), true, com.aiops.config.PermissionMode.PLAN);

        TerminalController.TerminalRequest req = new TerminalController.TerminalRequest();
        req.setHostIds(List.of(1L));
        req.setCommand("systemctl restart nginx");

        ApiResponse<Map<String, Object>> r = c.exec(req, requestAs("alice"));

        assertEquals(Boolean.TRUE, r.getData().get("blocked"));
        assertTrue(String.valueOf(r.getData().get("reason")).contains("执行模式"),
            "应说明被执行模式拦下：" + r.getData());
        verify(ssh, never()).exec(eq(host), anyString(), anyString(), eq(30));
    }

    @Test
    void ticketRejectedWhenAccountHasNoWriteAccessToHost() {
        // 平台级部署审批已取消：能否换票看的是「当前账号对这台主机有没有写入权限」。
        // 这里模拟账号只有查看权限（团队里是 READONLY、或主机归属别人）。
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        TerminalController c = controller(hostService, mock(SshExecutor.class),
            mock(CommandGuard.class), mock(AuthInterceptor.class), false,
            com.aiops.config.PermissionMode.DEFAULT);

        TerminalController.TicketRequest req = new TerminalController.TicketRequest();
        req.setHostId(1L);

        BizException e = assertThrows(BizException.class,
            () -> c.ticket(req, requestAs("alice")));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("权限"), "应说明是权限不足：" + e.getMessage());
    }

    @Test
    void ticketRejectedInPlanMode() {
        // 「只读规划 / 不打扰」下不给交互式 shell：它不受逐条判定约束。
        Host host = hostOwnedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        TerminalController c = controller(hostService, mock(SshExecutor.class),
            mock(CommandGuard.class), mock(AuthInterceptor.class), true,
            com.aiops.config.PermissionMode.PLAN);

        TerminalController.TicketRequest req = new TerminalController.TicketRequest();
        req.setHostId(1L);

        BizException e = assertThrows(BizException.class,
            () -> c.ticket(req, requestAs("alice")));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("执行模式"));
    }

    private static Host hostOwnedBy(String user) {
        Host h = new Host();
        h.setId(1L);
        h.setName("web-01");
        h.setHost("10.0.0.1");
        h.setPort(22);
        h.setUsername("root");
        h.setCreatedBy(user);
        return h;
    }

    private static HttpServletRequest requestAs(String user) {
        HttpServletRequest http = mock(HttpServletRequest.class);
        when(http.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn(user);
        return http;
    }

    private static TerminalController controller(HostService hostService, SshExecutor ssh,
                                                 CommandGuard guard) {
        return controller(hostService, ssh, guard, mock(AuthInterceptor.class));
    }

    private static TerminalController controller(HostService hostService, SshExecutor ssh,
                                                 CommandGuard guard, AuthInterceptor auth) {
        return controller(hostService, ssh, guard, auth, true,
            com.aiops.config.PermissionMode.DEFAULT);
    }

    private static TerminalController controller(HostService hostService, SshExecutor ssh,
                                                 CommandGuard guard, AuthInterceptor auth,
                                                 boolean granted,
                                                 com.aiops.config.PermissionMode permissionMode) {
        SysUser user = mock(SysUser.class);
        when(user.getUsername()).thenReturn("alice");
        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        when(userRepo.findByUsername(anyString())).thenReturn(Optional.of(user));

        com.aiops.deploy.DeployGrantService deployGrants =
            mock(com.aiops.deploy.DeployGrantService.class);
        when(deployGrants.canMakeChanges(any(SysUser.class))).thenReturn(granted);
        when(deployGrants.canMakeChanges(any(SysUser.class), anyLong())).thenReturn(granted);
        when(deployGrants.canMakeChanges(any(SysUser.class), anyCollection())).thenReturn(granted);

        com.aiops.config.SystemConfigService configService =
            mock(com.aiops.config.SystemConfigService.class);
        when(configService.permissionMode()).thenReturn(permissionMode);

        TaskExecutor sync = Runnable::run;

        return new TerminalController(hostService, ssh, guard,
            mock(AuditQueryService.class), userRepo, auth, sync, deployGrants, configService);
    }
}
