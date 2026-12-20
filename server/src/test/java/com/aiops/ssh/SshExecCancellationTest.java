package com.aiops.ssh;

import com.aiops.host.Host;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyInt;

class SshExecCancellationTest {
    @Test void cancelledBeforeStartNeverOpensAConnection() {
        var cancellation = new SshExecutor.ExecCancellation();
        cancellation.cancel();
        var result = new SshExecutor().exec(null, "unused", "ls", 60, cancellation);
        assertFalse(result.isSuccess());
        assertTrue(result.errorMessage().contains("已取消"));
    }

    @Test void cancellationSignalsAndDisconnectsActiveChannelWithoutWaitingForTimeout() throws Exception {
        var ssh = spy(new SshExecutor());
        var host = new Host();
        var session = mock(Session.class);
        var channel = mock(ChannelExec.class);
        var cancellation = new SshExecutor.ExecCancellation();
        var connected = new CountDownLatch(1);
        doAnswer(inv -> { cancellation.bind(session); return session; })
            .when(ssh).openSession(host, "unused", cancellation);
        when(session.openChannel("exec")).thenReturn(channel);
        when(channel.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        doAnswer(inv -> { connected.countDown(); return null; }).when(channel).connect(anyInt());
        try (var worker = Executors.newSingleThreadExecutor()) {
            var result = worker.submit(() -> ssh.exec(host, "unused", "ls", 60, cancellation));
            assertTrue(connected.await(3, TimeUnit.SECONDS));
            cancellation.cancel();
            assertTrue(result.get(3, TimeUnit.SECONDS).errorMessage().contains("已取消"));
            verify(channel, atLeastOnce()).sendSignal("TERM");
            verify(channel, atLeastOnce()).disconnect();
            verify(session, atLeastOnce()).disconnect();
        } finally { cancellation.cancel(); }
    }

    @Test void resourcesArrivingAfterCancellationAreClosed() throws Exception {
        var cancellation = new SshExecutor.ExecCancellation();
        cancellation.cancel();
        var session = mock(Session.class);
        var channel = mock(ChannelExec.class);
        assertThrows(com.jcraft.jsch.JSchException.class, () -> cancellation.bind(session));
        assertThrows(com.jcraft.jsch.JSchException.class, () -> cancellation.bind(channel));
        verify(session, atLeastOnce()).disconnect();
        verify(channel).disconnect();
    }
}
