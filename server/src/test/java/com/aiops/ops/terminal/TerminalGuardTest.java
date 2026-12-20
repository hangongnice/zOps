package com.aiops.ops.terminal;

import com.aiops.audit.AuditQueryService;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmUserContext;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class TerminalGuardTest {
    HostService hosts = mock(HostService.class);
    SshExecutor ssh = mock(SshExecutor.class);
    AuditQueryService audit = mock(AuditQueryService.class);
    DeployGrantService grants = mock(DeployGrantService.class);
    SystemConfigService config = mock(SystemConfigService.class);
    UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    WebSocketSession ws = mock(WebSocketSession.class);
    TerminalWebSocketHandler handler;
    TerminalWebSocketHandler.ShellSession session;
    SysUser user;

    @BeforeEach void setup() {
        when(ws.getId()).thenReturn("review-session");
        user = new SysUser(); user.setId(10L); user.setUsername("alice");
        user.setRole(SysUser.ROLE_USER); user.setStatus(1);
        when(users.findById(10L)).thenReturn(Optional.of(user));
        when(grants.canMakeChanges(user, 1L)).thenReturn(true);
        Host host = new Host(); host.setId(1L); host.setName("probe");
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("pw");
        when(config.permissionMode()).thenReturn(PermissionMode.DEFAULT);
        when(ssh.exec(any(), anyString(), anyString(), anyInt(), any(SshExecutor.ExecCancellation.class))).thenReturn(
            new SshExecutor.SshExecResult(0, "ok", "", 1, false, null));
        handler = new TerminalWebSocketHandler(hosts, ssh, audit, new CommandGuard(), grants,
            config, users, new TerminalAiService(config, mock(com.aiops.llm.LlmClient.class)), new TerminalBlocklistService(config));
        session = new TerminalWebSocketHandler.ShellSession(1L, 10L, "alice", ws);
    }
    @Test void configuredFragmentBlocksControlledCommandBeforeSsh() throws Exception {
        when(config.get("terminal.blocked_commands")).thenReturn("sensitive-delete");
        handler.handleInput(session, "echo sensitive-delete\r");
        verifyNoInteractions(ssh);
        verify(audit).recordForHost(any(), eq("alice"), eq("echo sensitive-delete"), anyString(),
            eq(false), contains("受控命令拦截"), isNull(), isNull(), isNull(), eq(0L));
    }
    @Test void changedBlacklistIsRecheckedAfterConfirmation() throws Exception {
        handler.handleInput(session, "docker volume rm appdata\r");
        assertEquals("docker volume rm appdata", session.pendingCommand);
        when(config.get("terminal.blocked_commands")).thenReturn("volume rm");
        handler.handleForce(session, "docker volume rm appdata");
        verifyNoInteractions(ssh);
    }
    @Test void historyAndEscapeKeysCannotReachRemoteShell() throws Exception {
        handler.handleInput(session, "\u0010\r\u001b");
        handler.handleInput(session, "[A\r\u000f\r\t\r");
        verifyNoInteractions(ssh);
    }
    @Test void overlongInputIsRejectedWithoutExecutingTruncatedPrefix() throws Exception {
        handler.handleInput(session, "echo " + "x".repeat(2100) + "\r");
        verifyNoInteractions(ssh);
    }
    @Test void inputIsBufferedUntilSubmissionAndCrLfOnlyExecutesOnce() throws Exception {
        handler.handleInput(session, "ls -l"); verifyNoInteractions(ssh);
        handler.handleInput(session, "a\r\n");
        verify(ssh, times(1)).exec(any(), eq("pw"), eq("ls -la"), eq(60), any(SshExecutor.ExecCancellation.class));
    }
    @Test void cursorKeysCannotChangeCheckedCommand() throws Exception {
        handler.handleInput(session, "ls\u001b[D -la\r");
        verify(ssh).exec(any(), eq("pw"), eq("ls -la"), eq(60), any(SshExecutor.ExecCancellation.class));
    }
    @Test void localBackspaceAndClearUseFinalText() throws Exception {
        handler.handleInput(session, "reboot\u0015ls xx\b\b-la\r");
        verify(ssh).exec(any(), eq("pw"), eq("ls -la"), eq(60), any(SshExecutor.ExecCancellation.class));
    }
    @Test void splitDangerousCommandNeedsMatchingOneTimeConfirmation() throws Exception {
        handler.handleInput(session, "docker volume rm ");
        handler.handleInput(session, "appdata\r"); verifyNoInteractions(ssh);
        assertEquals("docker volume rm appdata", session.pendingCommand);
        handler.handleForce(session, "docker volume rm other"); verifyNoInteractions(ssh);
        handler.handleForce(session, "docker volume rm appdata");
        handler.handleForce(session, "docker volume rm appdata");
        verify(ssh, times(1)).exec(any(), eq("pw"), eq("docker volume rm appdata"), eq(60), any(SshExecutor.ExecCancellation.class));
    }
    @Test void hardBlocksCannotBeForced() throws Exception {
        handler.handleInput(session, "reboot\r"); handler.handleForce(session, "reboot");
        handler.handleInput(session, "echo $(reboot)\r"); verifyNoInteractions(ssh);
    }
    @Test void normalWriteIsExecutedAndAudited() throws Exception {
        handler.handleInput(session, "docker stop mysql\r");
        verify(ssh).exec(any(), anyString(), eq("docker stop mysql"), anyInt(), any(SshExecutor.ExecCancellation.class));
        verify(audit).recordForHost(argThat(h -> Long.valueOf(1L).equals(h.getId())), eq("alice"), eq("docker stop mysql"), anyString(),
            eq(true), isNull(), eq(0), eq("ok"), eq(""), eq(1L));
    }
    @Test void modeUsesSessionUserAndRestoresCallingContext() throws Exception {
        when(config.permissionMode()).thenAnswer(inv -> {
            assertEquals(10L, LlmUserContext.get()); return PermissionMode.PLAN;
        });
        LlmUserContext.set(99L, true);
        try {
            handler.handleInput(session, "docker stop mysql\r");
            assertEquals(99L, LlmUserContext.get()); assertTrue(LlmUserContext.isAdmin());
            verifyNoInteractions(ssh);
        } finally { LlmUserContext.clear(); }
    }
    @Test void dontAskRejectsUnapprovedWrites() throws Exception {
        when(config.permissionMode()).thenReturn(PermissionMode.DONT_ASK);
        handler.handleInput(session, "mkdir /tmp/x\r"); verifyNoInteractions(ssh);
    }
    @Test void revokedGrantRejectsNextCommandImmediately() throws Exception {
        handler.handleInput(session, "ls\r");
        when(grants.canMakeChanges(user, 1L)).thenReturn(false);
        handler.handleInput(session, "docker stop mysql\r");
        verify(ssh, times(1)).exec(any(), anyString(), eq("ls"), anyInt(), any(SshExecutor.ExecCancellation.class));
        assertTrue(session.closed);
    }
    @Test void disabledAccountCannotUseExistingSession() throws Exception {
        user.setStatus(0); handler.handleInput(session, "ls\r");
        assertTrue(session.closed); verifyNoInteractions(ssh);
    }
    @Test void forceRechecksAccountAndMode() throws Exception {
        handler.handleInput(session, "docker volume rm appdata\r");
        when(config.permissionMode()).thenReturn(PermissionMode.PLAN);
        handler.handleForce(session, "docker volume rm appdata"); verifyNoInteractions(ssh);
    }
    @Test void cancelInvalidatesPendingConfirmation() throws Exception {
        handler.handleInput(session, "docker volume rm appdata\r");
        handler.handleCancel(session, "docker volume rm appdata");
        handler.handleForce(session, "docker volume rm appdata"); verifyNoInteractions(ssh);
    }

    @Test void kickCancelsRunningCommandAndPreventsRemainingPastedCommands() throws Exception {
        when(ws.getAttributes()).thenReturn(java.util.Map.of(
            "hostId", 1L, "userId", 10L, "username", "alice"));
        handler.afterConnectionEstablished(ws);
        var entered = new java.util.concurrent.CountDownLatch(1);
        when(ssh.exec(any(), anyString(), anyString(), anyInt(), any())).thenAnswer(inv -> {
            SshExecutor.ExecCancellation cancellation = inv.getArgument(4);
            entered.countDown();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (!cancellation.isCancelled() && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(cancellation.isCancelled(), "踢线必须取消当前 SSH 执行");
            return SshExecutor.SshExecResult.failed("命令已取消", 1, false);
        });
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var task = worker.submit(() -> handler.handleTextMessage(ws,
                new org.springframework.web.socket.TextMessage("{\"type\":\"input\",\"data\":\"ls\\rwhoami\\r\"}")));
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(handler.forceClose("review-session", "admin"));
            task.get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(handler.activeSessions().isEmpty());
            verify(ssh, times(1)).exec(any(), anyString(), eq("ls"), eq(60), any());
            verify(ssh, never()).exec(any(), anyString(), eq("whoami"), anyInt(), any());
            verify(ws).close();
        } finally { handler.shutdown(); }
    }
}
