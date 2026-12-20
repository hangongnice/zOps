package com.aiops.vm;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 控制台输入授权、撤权与资源释放；不连接真实主机。 */
class VmConsoleAccessTest {
    @Test
    void noGrantRejectsBeforeAnySsh() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        var users = mock(UserRepositories.UserRepo.class);
        var grants = mock(DeployGrantService.class);
        SysUser user = new SysUser();
        user.setId(7L); user.setUsername("operator"); user.setStatus(1);
        Host host = new Host(); host.setId(9L);
        when(users.findByUsername("operator")).thenReturn(Optional.of(user));
        when(hosts.require(9L)).thenReturn(host);
        var service = new VmService(hosts, ssh, mock(SshReadGate.class), mock(AuditQueryService.class), users, null, org.mockito.Mockito.mock(com.aiops.managed.ManagedExecutor.class));
        service.setDeployGrants(grants);
        assertThrows(BizException.class, () -> service.consolePort(9L, "guest", "operator"));
        verifyNoInteractions(ssh);
        when(grants.canMakeChanges(7L, 9L)).thenReturn(true);
        assertSame(host, service.assertConsoleAccess(9L, "operator"));
        user.setStatus(0);
        assertThrows(BizException.class, () -> service.assertConsoleAccess(9L, "operator"));
    }

    @Test
    void inputIsThrottledThenStopsOnRevocation() throws Exception {
        try (Fixture f = new Fixture()) {
            f.handler.afterConnectionEstablished(f.session);
            verify(f.vm, times(2)).assertConsoleAccess(9L, "operator");
            f.handler.handleBinaryMessage(f.session, new BinaryMessage(new byte[]{1}));
            f.handler.handleBinaryMessage(f.session, new BinaryMessage(new byte[]{2}));
            verify(f.vm, times(2)).assertConsoleAccess(9L, "operator");
            assertArrayEquals(new byte[]{1, 2}, f.output.toByteArray());
            when(f.vm.assertConsoleAccess(9L, "operator")).thenThrow(new BizException(403, "授权已收回"));
            f.now.addAndGet(1000);
            f.handler.handleBinaryMessage(f.session, new BinaryMessage(new byte[]{3}));
            assertArrayEquals(new byte[]{1, 2}, f.output.toByteArray());
            verify(f.tunnel, atLeastOnce()).close();
            verify(f.session, atLeastOnce()).close(any());
        }
    }

    @Test
    void idleRevokedSessionAndShutdownReleaseTunnel() throws Exception {
        try (Fixture f = new Fixture()) {
            f.handler.afterConnectionEstablished(f.session);
            when(f.vm.assertConsoleAccess(9L, "operator")).thenThrow(new BizException(403, "账号已停用"));
            f.now.addAndGet(1000);
            f.handler.recheckSessions();
            verify(f.session, atLeastOnce()).close(any());
            verify(f.tunnel, atLeastOnce()).close();
            assertFalse(f.attributes.containsKey("tunnel"));
        }
        try (Fixture f = new Fixture()) {
            f.handler.afterConnectionEstablished(f.session);
            f.handler.shutdown();
            assertFalse(f.attributes.containsKey("tunnel"));
            verify(f.tunnel, atLeastOnce()).close();
        }
    }

    @Test
    void revokedWhileOpeningTunnelIsClosedBeforeReaderStarts() throws Exception {
        try (Fixture f = new Fixture()) {
            when(f.vm.assertConsoleAccess(9L, "operator"))
                .thenReturn(f.host).thenThrow(new BizException(403, "团队权限已变化"));
            f.handler.afterConnectionEstablished(f.session);
            verify(f.tunnel).close();
            verify(f.tunnel, never()).in();
            assertFalse(f.attributes.containsKey("tunnel"));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicLong now = new AtomicLong(10000);
        final Host host = new Host();
        final HashMap<String, Object> attributes = new HashMap<>();
        final VmService vm = mock(VmService.class);
        final SshExecutor.Tunnel tunnel = mock(SshExecutor.Tunnel.class);
        final WebSocketSession session = mock(WebSocketSession.class);
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final PipedInputStream input = new PipedInputStream();
        final PipedOutputStream keepOpen = new PipedOutputStream(input);
        final VmConsoleHandler handler;
        Fixture() throws Exception {
            HostService hosts = mock(HostService.class);
            SshExecutor ssh = mock(SshExecutor.class);
            host.setId(9L);
            when(vm.assertConsoleAccess(9L, "operator")).thenReturn(host);
            when(hosts.decryptPassword(host)).thenReturn("synthetic");
            when(ssh.openTunnel(host, "synthetic", "127.0.0.1", 5900)).thenReturn(tunnel);
            when(tunnel.in()).thenReturn(input);
            when(tunnel.out()).thenReturn(output);
            doAnswer(invocation -> { input.close(); keepOpen.close(); return null; }).when(tunnel).close();
            attributes.put("hostId", 9L); attributes.put("vmName", "guest");
            attributes.put("username", "operator"); attributes.put("vncPort", 5900);
            when(session.getAttributes()).thenReturn(attributes);
            when(session.getId()).thenReturn("console-test");
            when(session.isOpen()).thenReturn(true);
            doAnswer(invocation -> { when(session.isOpen()).thenReturn(false); return null; }).when(session).close(any());
            Clock clock = new Clock() {
                public ZoneId getZone() { return ZoneOffset.UTC; }
                public Clock withZone(ZoneId zone) { return this; }
                public Instant instant() { return Instant.ofEpochMilli(now.get()); }
            };
            handler = new VmConsoleHandler(hosts, ssh, vm, clock);
        }
        public void close() throws Exception {
            handler.shutdown(); input.close(); keepOpen.close();
        }
    }
}
