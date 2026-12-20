package com.aiops.ssh;

import com.aiops.host.Host;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SshThreadCancellationTest {
    @Test
    void workerInterruptCancelsOrdinaryExecAndClosesItsOwnChannel() throws Exception {
        SshExecutor ssh = spy(new SshExecutor());
        Session connection = mock(Session.class);
        ChannelExec channel = mock(ChannelExec.class);
        var started = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        doAnswer(call -> {
            SshExecutor.ExecCancellation cancellation = call.getArgument(4);
            cancellation.bind(connection); cancellation.bind(channel); started.countDown();
            while (!cancellation.isCancelled()) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            return SshExecutor.SshExecResult.failed("命令已取消", 0, false);
        }).when(ssh).exec(any(), anyString(), anyString(), anyInt(), any(SshExecutor.ExecCancellation.class));
        Thread runner = Thread.ofVirtual().start(() -> {
            try { ssh.exec(new Host(), "测试口令", "只读测试命令", 30); }
            finally { finished.countDown(); }
        });
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            runner.interrupt();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            verify(channel, timeout(1000)).sendSignal("TERM");
            verify(channel, timeout(1000)).disconnect();
            verify(connection, timeout(1000)).disconnect();
        } finally { runner.interrupt(); runner.join(1000); }
    }
}
