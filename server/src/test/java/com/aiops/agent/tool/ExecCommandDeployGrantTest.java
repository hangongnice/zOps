package com.aiops.agent.tool;

import com.aiops.agent.TaskMode;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExecCommandDeployGrantTest {
    final SystemConfigService config = mock(SystemConfigService.class);
    final HostService hosts = mock(HostService.class);
    final SshExecutor ssh = mock(SshExecutor.class);
    final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    final SysUser user = new SysUser();
    final Host a = new Host();
    final Host b = new Host();
    final AgentTool.ToolContext ctx = new AgentTool.ToolContext("owner", 1L, null, TaskMode.DEPLOY);
    ExecCommandTool tool;

    @BeforeEach
    void setup() {
        user.setId(77L); user.setUsername("owner"); user.setRole("USER");
        a.setId(1L); b.setId(2L);
        when(config.permissionMode()).thenReturn(PermissionMode.DEFAULT);
        when(users.findByUsername("owner")).thenReturn(Optional.of(user));
        when(hosts.require(1L)).thenReturn(a);
        when(hosts.require(2L)).thenReturn(b);
        when(hosts.decryptPassword(any())).thenReturn("password");
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "ok", "", 1, false, null));
        tool = new ExecCommandTool(hosts, ssh, new CommandGuard(config),
            mock(AuditQueryService.class), config, users);
    }

    @Test
    void actualTargetMustBeAccessible() {
        doThrow(new IllegalStateException("无权使用目标主机")).when(hosts).assertCanUse(b, "owner");
        var result = tool.run(Map.of("hostId", 2L, "command", "systemctl restart nginx"), ctx);
        assertEquals("无权使用目标主机", result.getErrorMessage());
        assertNull(result.getExitCode());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void approvedCommandStillChecksHostAccess() {
        doThrow(new IllegalStateException("无权使用目标主机")).when(hosts).assertCanUse(b, "owner");
        var result = tool.runApproved(Map.of("hostId", 2L, "command", "docker rm demo"), ctx, "owner");
        assertEquals("无权使用目标主机", result.getErrorMessage());
        assertNull(result.getExitCode());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void accountIsRecheckedAfterApprovalAndBetweenCommands() {
        assertFalse(tool.run(Map.of("command", "docker rm demo"), ctx).isHardBlocked());
        user.setStatus(0);
        assertTrue(tool.runApproved(Map.of("command", "docker rm demo"), ctx, "owner").isHardBlocked());
        assertTrue(tool.run(Map.of("command", "systemctl restart nginx"), ctx).isHardBlocked());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void accessibleHostAcceptsWriteAndReadWithoutGrant() {
        assertEquals(0, tool.run(Map.of("command", "systemctl restart nginx"), ctx).getExitCode());
        assertEquals(0, tool.run(Map.of("hostId", 2L, "command", "df -h"), ctx).getExitCode());
        verify(ssh).exec(eq(a), anyString(), eq("systemctl restart nginx"), anyInt());
        verify(ssh).exec(eq(b), anyString(), eq("df -h"), anyInt());
    }

    @Test
    void disabledAccountCannotWrite() {
        user.setStatus(0);
        assertTrue(tool.run(Map.of("command", "systemctl restart nginx"), ctx).isHardBlocked());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }
}
