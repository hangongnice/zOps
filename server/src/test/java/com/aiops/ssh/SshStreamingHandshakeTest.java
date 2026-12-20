package com.aiops.ssh;

import com.aiops.host.Host;
import com.jcraft.jsch.Channel;
import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class SshStreamingHandshakeTest {
    private void sendBannerOnConnect(Channel channel, String banner) throws Exception {
        var attached = new AtomicBoolean();
        var bytes = new ArrayDeque<Integer>();
        InputStream input = new InputStream() {
            @Override public int read() { return bytes.isEmpty() ? -1 : bytes.remove(); }
        };
        when(channel.getInputStream()).thenAnswer(call -> {
            attached.set(true);
            return input;
        });
        when(channel.getOutputStream()).thenReturn(OutputStream.nullOutputStream());
        doAnswer(call -> {
            if (attached.get()) {
                for (byte value : banner.getBytes(StandardCharsets.US_ASCII)) bytes.add(value & 0xff);
            }
            return null;
        }).when(channel).connect(anyInt());
    }

    @Test
    void preservesVncGreetingSentImmediatelyWhenTunnelConnects() throws Exception {
        var ssh = spy(new SshExecutor());
        var host = new Host();
        var session = mock(Session.class);
        var channel = mock(ChannelDirectTCPIP.class);
        doReturn(session).when(ssh).openSession(host, "test-password", null);
        when(session.openChannel("direct-tcpip")).thenReturn(channel);
        sendBannerOnConnect(channel, "RFB 003.008\n");
        try (var tunnel = ssh.openTunnel(host, "test-password", "127.0.0.1", 5900)) {
            assertEquals("RFB 003.008\n", new String(tunnel.in().readAllBytes(), StandardCharsets.US_ASCII));
            assertSame(tunnel.in(), tunnel.in());
        }
    }

    @Test
    void preservesInitialShellPromptSentImmediatelyOnConnect() throws Exception {
        var ssh = spy(new SshExecutor());
        var host = new Host();
        var session = mock(Session.class);
        var channel = mock(ChannelShell.class);
        doReturn(session).when(ssh).openSession(host, "test-password", null);
        when(session.openChannel("shell")).thenReturn(channel);
        sendBannerOnConnect(channel, "root@test:~# ");
        try (var shell = ssh.openShell(host, "test-password", 100, 30)) {
            assertEquals("root@test:~# ", new String(shell.in().readAllBytes(), StandardCharsets.US_ASCII));
            assertSame(shell.in(), shell.in());
        }
    }
}
