package com.aiops.ops.terminal;

import com.aiops.audit.AuditQueryService;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.test.util.ReflectionTestUtils;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TerminalWebSocketRecordingTest {
    private final HostService hosts = mock(HostService.class);
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final AuditQueryService audit = mock(AuditQueryService.class);
    private final DeployGrantService grants = mock(DeployGrantService.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final AuditRepositories.TerminalRecordingRepo repo = mock(AuditRepositories.TerminalRecordingRepo.class);
    private final AtomicReference<TerminalRecording> saved = new AtomicReference<>();
    private final WebSocketSession ws = mock(WebSocketSession.class);
    private final TerminalWebSocketHandler handler = new TerminalWebSocketHandler(hosts, ssh, audit,
        new CommandGuard(), grants, config, users, null, new TerminalBlocklistService(config));

    private TerminalRecordingService setup(Path dir, boolean enabled, String mode) {
        var host = new Host(); host.setId(1L); host.setName("synthetic-host");
        var user = new SysUser(); user.setId(10L); user.setUsername("alice"); user.setStatus(1);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("test");
        when(users.findById(10L)).thenReturn(Optional.of(user));
        when(grants.canMakeChanges(user, 1L)).thenReturn(true);
        when(config.fortressRecording()).thenReturn(enabled);
        when(ws.getId()).thenReturn("new-session");
        when(ws.isOpen()).thenReturn(true);
        when(ws.getAttributes()).thenReturn(Map.of("hostId", 1L, "userId", 10L, "username", "alice",
            "mode", mode, "cols", 80, "rows", 24));
        when(repo.save(any())).thenAnswer(inv -> {
            TerminalRecording row = inv.getArgument(0); row.setId(7L); saved.set(row); return row;
        });
        when(repo.findById(7L)).thenAnswer(inv -> Optional.ofNullable(saved.get()));
        var recording = new TerminalRecordingService(repo, config, dir.toString(), 1024 * 1024, 30);
        handler.setRecording(recording);
        return recording;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void logoutClosesOnlyTheVerifiedUsersTerminal(boolean remoteLogout, @TempDir Path dir) throws Exception {
        setup(dir, false, "guarded");
        var revocations = mock(com.aiops.security.TokenRevocationService.class);
        ReflectionTestUtils.setField(handler, "revocations", revocations);
        ReflectionTestUtils.setField(handler, "multiInstance", remoteLogout);
        long expiry = java.time.Instant.now().plusSeconds(600).getEpochSecond();
        var aliceLogin = new com.aiops.security.AuthInterceptor.LoginSession("alice-fingerprint", expiry, 0);
        var aliceAttributes = new java.util.HashMap<>(ws.getAttributes());
        aliceAttributes.put(com.aiops.security.AuthInterceptor.ATTR_LOGIN_SESSION, aliceLogin);
        when(ws.getAttributes()).thenReturn(aliceAttributes);
        handler.afterConnectionEstablished(ws);
        var other = mock(WebSocketSession.class);
        var bob = new SysUser(); bob.setId(11L); bob.setUsername("bob"); bob.setStatus(1);
        when(users.findById(11L)).thenReturn(Optional.of(bob));
        when(grants.canMakeChanges(bob, 1L)).thenReturn(true);
        when(other.getId()).thenReturn("bob-session");
        when(other.isOpen()).thenReturn(true);
        when(other.getAttributes()).thenReturn(Map.of("hostId", 1L, "userId", 11L, "username", "bob",
            "mode", "guarded", "cols", 80, "rows", 24, com.aiops.security.AuthInterceptor.ATTR_LOGIN_SESSION,
            new com.aiops.security.AuthInterceptor.LoginSession("bob-fingerprint", expiry, 0)));
        handler.afterConnectionEstablished(other);
        assertEquals(2, handler.activeSessions().size());
        when(revocations.revoke("alice-token")).thenAnswer(call -> {
            when(revocations.isRevokedFingerprint("alice-fingerprint")).thenReturn(true);
            return "alice-fingerprint";
        });
        var auth = new com.aiops.auth.AuthController(null, null, revocations);
        if (!remoteLogout) ReflectionTestUtils.setField(auth, "terminals", handler);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer alice-token");
        try {
            auth.logout(request, new org.springframework.mock.web.MockHttpServletResponse());
            if (remoteLogout) handler.sweepRevokedSessions();
            verify(ws).close();
            verify(other, never()).close();
            assertEquals("bob", handler.activeSessions().getFirst().get("username"));
        } finally {
            handler.shutdown();
        }
    }

    @Test void guardedWebSocketRecordsOutputResizeAndCloseButNotRawKeys(@TempDir Path dir) {
        var recording = setup(dir, true, "guarded");
        when(ssh.exec(any(), anyString(), anyString(), anyInt(), any(SshExecutor.ExecCancellation.class)))
            .thenReturn(new SshExecutor.SshExecResult(0, "synthetic result", "", 1, false, null));
        handler.afterConnectionEstablished(ws);
        assertEquals("new-session", saved.get().getSessionId());
        handler.handleTextMessage(ws, new TextMessage("{\"type\":\"resize\",\"cols\":100,\"rows\":30}"));
        handler.handleTextMessage(ws, new TextMessage("{\"type\":\"input\",\"data\":\"echo private-keys\\r\"}"));
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
                verify(audit,org.mockito.Mockito.atLeastOnce()).recordForHost(any(),anyString(),eq("echo private-keys"),
                    anyString(),eq(true),any(),any(),any(),any(),anyLong()));
        handler.handleTextMessage(ws, new TextMessage("{\"type\":\"close\"}"));
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        String events = recording.detail(7L, 100).get("events").toString();
        assertTrue(events.contains("synthetic result"));
        assertTrue(events.contains("[100,30]"));
        assertTrue(events.contains("用户关闭"));
        assertFalse(events.contains("private-keys"));
        assertEquals(TerminalRecording.STATUS_COMPLETED, saved.get().getStatus());
        handler.shutdown();
    }

    @Test void failedRecordingRefusesInteractiveBeforeOpeningShell(@TempDir Path dir) throws Exception {
        setup(dir, true, "interactive");
        Files.writeString(dir.resolve(java.time.LocalDate.now().toString()), "not a directory");
        handler.afterConnectionEstablished(ws);
        var messages = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(ws, atLeastOnce()).sendMessage(messages.capture());
        assertTrue(messages.getAllValues().stream().noneMatch(m -> m.getPayload().contains("\"ready\"")));
        assertTrue(messages.getAllValues().stream().anyMatch(m -> m.getPayload().contains("录像写入失败")));
        verify(ssh, never()).openShell(any(), anyString(), anyInt(), anyInt());
        handler.shutdown();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"failed", "truncated"})
    void interactiveStopsWhenRecordingIsLost(String state, @TempDir Path dir) throws Exception {
        var recording = setup(dir, true, "interactive");
        var crypto = mock(com.aiops.security.SecurityService.class);
        if ("failed".equals(state)) {
            when(crypto.encrypt(anyString())).thenReturn("header").thenThrow(new IllegalStateException("disk full"));
            recording.setCrypto(crypto);
        } else {
            org.springframework.test.util.ReflectionTestUtils.setField(recording, "maxBytes", 1L);
        }
        var shell = mock(SshExecutor.Shell.class);
        when(shell.in()).thenReturn(new java.io.ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)));
        when(ssh.openShell(any(), anyString(), anyInt(), anyInt())).thenReturn(shell);
        handler.afterConnectionEstablished(ws);
        verify(shell, timeout(3000)).close();
        verify(ws, timeout(3000)).sendMessage(argThat(m -> m.getPayload().toString().contains("已停止交互终端")));
        verify(ws).sendMessage(argThat(m -> m.getPayload().toString().contains("\"state\":\"" + state + "\"")));
        handler.shutdown();
    }

    @Test void interactiveOutputAndAdminCloseAreRecorded(@TempDir Path dir) throws Exception {
        var recording = setup(dir, true, "interactive");
        var in = new PipedInputStream();
        var output = new PipedOutputStream(in);
        var shell = mock(SshExecutor.Shell.class);
        when(shell.in()).thenReturn(in);
        when(shell.out()).thenReturn(new java.io.ByteArrayOutputStream());
        when(ssh.openShell(any(), anyString(), anyInt(), anyInt())).thenReturn(shell);
        handler.afterConnectionEstablished(ws);
        output.write("virtual remote output".getBytes(StandardCharsets.UTF_8)); output.flush();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !recording.detail(7L, 100).get("events").toString().contains("virtual remote output")) Thread.sleep(10);
        assertTrue(handler.forceClose("new-session", "admin"));
        output.close(); in.close();
        var events = recording.detail(7L, 100).get("events").toString();
        assertTrue(events.contains("virtual remote output"));
        assertTrue(events.contains("强制断开"));
        assertEquals(TerminalRecording.STATUS_FORCE_CLOSED, saved.get().getStatus());
        assertEquals("admin", saved.get().getClosedBy());
        verify(shell, times(1)).close();
        handler.shutdown();
    }

    @Test void revokedAccessClosesRecordingOnce(@TempDir Path dir) {
        var recording = setup(dir, true, "guarded");
        handler.afterConnectionEstablished(ws);
        when(grants.canMakeChanges(any(SysUser.class), eq(1L))).thenReturn(false);
        handler.handleTextMessage(ws, new TextMessage("{\"type\":\"input\",\"data\":\"ls\\r\"}"));
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).until(() -> saved.get().getEndedAt()!=null);
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        String events = recording.detail(7L, 100).get("events").toString();
        assertTrue(events.contains("终端访问权限已失效"));
        assertEquals(1, events.split("终端访问权限已失效", -1).length - 1);
        verifyNoInteractions(ssh);
        handler.shutdown();
    }

    @Test void failedHeaderWriteIsReportedToSession(@TempDir Path dir) throws Exception {
        var recording = setup(dir, true, "guarded");
        var crypto = mock(com.aiops.security.SecurityService.class);
        when(crypto.encrypt(anyString())).thenThrow(new IllegalStateException("disk failure"));
        recording.setCrypto(crypto);
        handler.afterConnectionEstablished(ws);
        var messages = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(ws, atLeastOnce()).sendMessage(messages.capture());
        assertTrue(messages.getAllValues().stream().anyMatch(m -> m.getPayload().contains("\"recording\":\"failed\"")));
        assertEquals(TerminalRecording.STATUS_FAILED, saved.get().getStatus());
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        handler.shutdown();
    }

    @Test void diskCreationFailureIsNotReportedAsRecording(@TempDir Path dir) throws Exception {
        setup(dir, true, "guarded");
        Path blocked = dir.resolve(java.time.LocalDate.now().toString());
        Files.writeString(blocked, "not a directory");
        handler.afterConnectionEstablished(ws);
        var messages = org.mockito.ArgumentCaptor.forClass(TextMessage.class);
        verify(ws, atLeastOnce()).sendMessage(messages.capture());
        assertTrue(messages.getAllValues().stream().anyMatch(m -> m.getPayload().contains("\"recording\":\"failed\"")));
        assertEquals(TerminalRecording.STATUS_FAILED, saved.get().getStatus());
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        handler.shutdown();
    }

    @Test void serviceShutdownRecordsReasonOnce(@TempDir Path dir) {
        var recording = setup(dir, true, "guarded");
        handler.afterConnectionEstablished(ws);
        handler.shutdown();
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        String events = recording.detail(7L, 100).get("events").toString();
        assertTrue(events.contains("服务停止"));
        assertEquals(1, events.split("服务停止", -1).length - 1);
    }

    @Test void disabledOrFailedRecordingIsNotReportedAsActive(@TempDir Path dir) throws Exception {
        setup(dir, false, "guarded");
        handler.afterConnectionEstablished(ws);
        verifyNoInteractions(repo);
        handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
        handler.shutdown();

        var repo2 = mock(AuditRepositories.TerminalRecordingRepo.class);
        when(repo2.save(any())).thenThrow(new IllegalStateException("offline"));
        when(config.fortressRecording()).thenReturn(true);
        var service = new TerminalRecordingService(repo2, config, dir.toString(), 1000, 30);
        assertEquals("failed", service.start("failed", "alice", 1L, "host", null, 80, 24).state());
        try (var files = Files.walk(dir)) { assertEquals(1, files.count()); }
    }

    @Test void durationChangeReplacesPendingTimersAndCloseCancelsTimer(@TempDir Path dir) throws Exception {
        setup(dir, false, "guarded");
        when(config.fortressSessionLimits()).thenReturn(true);
        when(config.fortressAllowedHours()).thenReturn(new int[]{0, 24});
        when(config.fortressSessionMaxMinutes()).thenReturn(2);
        var timer = (ScheduledThreadPoolExecutor) ReflectionTestUtils.getField(handler, "durationTimer");
        try {
            handler.afterConnectionEstablished(ws);
            var initial = (RunnableScheduledFuture<?>) timer.getQueue().element();
            assertTrue(initial.getDelay(TimeUnit.SECONDS) > 100);

            when(config.fortressSessionMaxMinutes()).thenReturn(1);
            handler.onTerminalDurationChanged(new SystemConfigService.TerminalDurationChanged());
            timer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(initial.isCancelled());
            var shortened = (RunnableScheduledFuture<?>) timer.getQueue().element();
            assertTrue(shortened.getDelay(TimeUnit.SECONDS) <= 60);

            when(config.fortressSessionLimits()).thenReturn(false);
            handler.onTerminalDurationChanged(new SystemConfigService.TerminalDurationChanged());
            timer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertTrue(shortened.isCancelled());
            assertTrue(timer.getQueue().isEmpty());

            when(config.fortressSessionLimits()).thenReturn(true);
            handler.onTerminalDurationChanged(new SystemConfigService.TerminalDurationChanged());
            timer.submit(() -> {}).get(5, TimeUnit.SECONDS);
            var reenabled = (RunnableScheduledFuture<?>) timer.getQueue().element();
            handler.afterConnectionClosed(ws, CloseStatus.NORMAL);
            assertTrue(reenabled.isCancelled());
            assertTrue(timer.getQueue().isEmpty());
        } finally {
            handler.shutdown();
        }
    }

    @Test void controlCInterruptsAndDiscardsQueuedInput(@TempDir Path dir) throws Exception {
        setup(dir, true, "guarded");
        var started = new java.util.concurrent.CountDownLatch(1);
        var stopped = new java.util.concurrent.CountDownLatch(1);
        when(ssh.exec(any(), anyString(), anyString(), anyInt(), any(SshExecutor.ExecCancellation.class)))
            .thenAnswer(call -> {
                SshExecutor.ExecCancellation token = call.getArgument(4);
                started.countDown();
                for (int i=0; i<400 && !token.isCancelled(); i++) Thread.sleep(10);
                if (token.isCancelled()) stopped.countDown();
                return new SshExecutor.SshExecResult(1, "", "", 1, false, null);
            });
        handler.afterConnectionEstablished(ws);
        try {
            handler.handleTextMessage(ws, new TextMessage("{\"type\":\"input\",\"data\":\"echo first\\r\"}"));
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
            handler.handleTextMessage(ws, new TextMessage("{\"type\":\"input\",\"data\":\"echo queued\\r\"}"));
            handler.handleTextMessage(ws, new TextMessage("{\"type\":\"input\",\"data\":\"\\u0003\"}"));
            assertTrue(stopped.await(2, java.util.concurrent.TimeUnit.SECONDS));
            verify(ssh, times(1)).exec(any(), anyString(), anyString(), anyInt(), any(SshExecutor.ExecCancellation.class));
        } finally { handler.shutdown(); }
    }

}
