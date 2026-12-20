package com.aiops.ssh;

import com.aiops.host.Host;
import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.aiops.ssh.SshSessionFactory.closeQuietly;

/** SSH 连接、命令与文件操作的兼容门面。 */
@Component
public class SshExecutor {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.security.SecurityService credentialCrypto;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.ExecutionActivity modeActivity;
    @Value("${aiops.ssh.connect-timeout-ms:10000}")
    private int connectTimeoutMs;
    @Value("${aiops.ssh.exec-timeout-seconds:20}")
    private int defaultExecTimeoutSeconds;

    /** 单条命令允许的最大超时秒数，工具层与执行层共用这一个上限。 */
    public static final int MAX_COMMAND_TIMEOUT_SECONDS = 300;

    public int defaultExecTimeoutSeconds() { return defaultExecTimeoutSeconds; }

    public SshConnectResult testConnect(Host host, String plainPassword) {
        return new SshSessionFactory(connectTimeoutMs)
            .testConnect(host, plainPassword, this::openSession, defaultExecTimeoutSeconds);
    }

    /** 只探测公钥，不发送密码；指纹仍需由用户从可信渠道核对。 */
    public SshConnectResult probeFingerprint(Host host) {
        return new SshSessionFactory(connectTimeoutMs).probeFingerprint(host);
    }

    public SshExecResult exec(Host host, String plainPassword, String command) {
        return exec(host, plainPassword, command, defaultExecTimeoutSeconds);
    }

    public SshExecResult exec(Host host, String plainPassword, String command, int timeoutSeconds) {
        return execWithInput(host, plainPassword, command, timeoutSeconds, null);
    }

    public SshExecResult execWithInput(Host host, String plainPassword, String command, int timeoutSeconds, byte[] input) {
        ExecCancellation cancellation = new ExecCancellation("命令已取消，执行结果未确认");
        Thread owner = Thread.currentThread();
        AtomicBoolean finished = new AtomicBoolean();
        Thread watcher = Thread.ofVirtual().name("ssh-cancel-guard").start(() -> {
            try {
                while (!finished.get()) {
                    if (owner.isInterrupted()) { cancellation.cancel(); return; }
                    Thread.sleep(25);
                }
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        });
        try {
            if (input == null) return exec(host, plainPassword, command, timeoutSeconds, cancellation);
            var permit = modeActivity == null ? null : modeActivity.begin();
            try {
                return new CommandChannelRunner(connectTimeoutMs).execute(host, plainPassword, command, timeoutSeconds,
                    cancellation, this::openSession, input);
            } finally { if (permit != null) permit.close(); }
        }
        finally { finished.set(true); watcher.interrupt(); }
    }

    /** 终端会话关闭或工作线程中断时终止对应 SSH 资源。 */
    public static final class ExecCancellation {
        private final CommandChannelRunner.Cancellation delegate;

        public ExecCancellation() { this("命令已取消（终端会话已关闭）"); }
        private ExecCancellation(String reason) { delegate = new CommandChannelRunner.Cancellation(reason); }
        public boolean isCancelled() { return delegate.isCancelled(); }
        public boolean cancel() { return delegate.cancel(); }
        void bind(Session value) throws JSchException { delegate.bind(value); }
        void bind(ChannelExec value) throws JSchException { delegate.bind(value); }
        void check() throws JSchException { delegate.check(); }
        void clear() { delegate.clear(); }
        String reason() { return delegate.reason; }
    }

    public SshExecResult exec(Host host, String plainPassword, String command, int timeoutSeconds,
                              ExecCancellation cancellation) {
        var modePermit = modeActivity == null ? null : modeActivity.begin();
        try {
            return new CommandChannelRunner(connectTimeoutMs)
                .execute(host, plainPassword, command, timeoutSeconds, cancellation, this::openSession);
        } finally {
            if (modePermit != null) modePermit.close();
        }
    }

    public Tunnel openTunnel(Host host, String plainPassword, String remoteHost, int remotePort)
        throws JSchException, java.io.IOException {
        var permit = modeActivity == null ? null : modeActivity.begin();
        Session session = null;
        try {
            session = openSession(host, plainPassword);
            ChannelDirectTCPIP channel = (ChannelDirectTCPIP) session.openChannel("direct-tcpip");
            channel.setHost(remoteHost);
            channel.setPort(remotePort);
            // VNC 会在连接时立即发问候，必须先附接缓冲流。
            Tunnel tunnel = new Tunnel(session, channel, permit);
            channel.connect(connectTimeoutMs);
            return tunnel;
        } catch (JSchException | IOException | RuntimeException e) {
            closeQuietly(session);
            if (permit != null) permit.close();
            throw e;
        }
    }

    public Shell openShell(Host host, String plainPassword, int cols, int rows)
        throws JSchException, java.io.IOException {
        var permit = modeActivity == null ? null : modeActivity.begin();
        Session session = null;
        try {
            session = openSession(host, plainPassword);
            ChannelShell channel = (ChannelShell) session.openChannel("shell");
            channel.setPtyType("xterm-256color", sane(cols), sane(rows), 0, 0);
            Shell shell = new Shell(session, channel, permit);
            channel.connect(connectTimeoutMs);
            return shell;
        } catch (JSchException | IOException | RuntimeException e) {
            closeQuietly(session);
            if (permit != null) permit.close();
            throw e;
        }
    }

    /** 终端尺寸来自浏览器，给个下界避免 0 列 0 行这种非法值。 */
    private static int sane(int v) { return Math.max(20, Math.min(v, 500)); }

    /** 一条打开的交互式 shell；用完必须 close。 */
    public static final class Shell implements AutoCloseable {
        private final Session session;
        private final com.aiops.config.ExecutionActivity.Permit permit;
        private final ChannelShell channel;
        private final InputStream input;
        private final OutputStream output;

        Shell(Session session, ChannelShell channel) throws IOException {
            this(session, channel, null);
        }

        Shell(Session session, ChannelShell channel, com.aiops.config.ExecutionActivity.Permit permit) throws IOException {
            this.session = session;
            this.channel = channel;
            this.permit = permit;
            this.input = channel.getInputStream();
            this.output = channel.getOutputStream();
        }

        public java.io.InputStream in() throws java.io.IOException { return input; }

        public java.io.OutputStream out() throws java.io.IOException { return output; }

        /** 窗口大小变化时通知远端，否则 vim/top 的排版会错位。 */
        public void resize(int cols, int rows) {
            try {
                channel.setPtySize(sane(cols), sane(rows), 0, 0);
            } catch (RuntimeException ignored) {
                // 通道已断开时调整尺寸没有意义
            }
        }

        public boolean isConnected() { return channel.isConnected(); }

        @Override
        public void close() {
            try {
                channel.disconnect();
            } catch (RuntimeException ignored) {
                // 关通道失败不影响后续关会话
            }
            closeQuietly(session);
            if (permit != null) permit.close();
        }
    }

    /** 一条打开的 TCP 隧道；用完必须 close，否则 SSH 会话会一直挂着。 */
    public static final class Tunnel implements AutoCloseable {
        private final Session session;
        private final com.aiops.config.ExecutionActivity.Permit permit;
        private final com.jcraft.jsch.Channel channel;
        private final InputStream input;
        private final OutputStream output;

        Tunnel(Session session, com.jcraft.jsch.Channel channel) throws IOException {
            this(session, channel, null);
        }

        Tunnel(Session session, com.jcraft.jsch.Channel channel, com.aiops.config.ExecutionActivity.Permit permit) throws IOException {
            this.session = session;
            this.channel = channel;
            this.permit = permit;
            this.input = channel.getInputStream();
            this.output = channel.getOutputStream();
        }

        public java.io.InputStream in() throws java.io.IOException { return input; }

        public java.io.OutputStream out() throws java.io.IOException { return output; }

        public boolean isConnected() { return channel.isConnected(); }

        @Override
        public void close() {
            try {
                channel.disconnect();
            } catch (RuntimeException ignored) {
                // 关通道失败不影响后续关会话
            }
            closeQuietly(session);
            if (permit != null) permit.close();
        }
    }

    private Session openSession(Host host, String plainPassword) throws JSchException {
        return openSession(host, plainPassword, null);
    }

    Session openSession(Host host, String plainPassword, ExecCancellation cancellation) throws JSchException {
        return new SshSessionFactory(connectTimeoutMs, credentialCrypto).openSession(host, plainPassword, cancellation);
    }

    String truncate(String s) { return CommandChannelRunner.truncate(s); }
    static String fingerprintOf(HostKey hk) { return SshSessionFactory.fingerprintOf(hk); }
    static String fingerprintOf(byte[] raw) { return SshSessionFactory.fingerprintOf(raw); }

    static final class CapturingHostKeys extends SshSessionFactory.CapturingHostKeys {}
    static final class PinnedHostKeys extends SshSessionFactory.PinnedHostKeys {
        PinnedHostKeys(String expectedFingerprint) { super(expectedFingerprint); }
    }

    private RemoteFileTransferClient files() {
        return new RemoteFileTransferClient(connectTimeoutMs, this::openSession);
    }

    public long uploadFile(Host host, String plainPassword, String remotePath, InputStream data, long size) {
        return files().uploadFile(host, plainPassword, remotePath, data, size);
    }
    public byte[] downloadFile(Host host, String plainPassword, String remotePath, int maxBytes) {
        return files().downloadFile(host, plainPassword, remotePath, maxBytes);
    }
    public long downloadFileToFile(Host host, String plainPassword, String remotePath, Path target) {
        return files().downloadFileToFile(host, plainPassword, remotePath, target);
    }
    public List<Map<String, Object>> listFiles(Host host, String plainPassword, String remotePath) {
        return files().listFiles(host, plainPassword, remotePath);
    }
    public static String secureFileCommand(String action, List<String> arguments) {
        return RemoteFileTransferClient.secureFileCommand(action, arguments);
    }

    static class SshIoException extends RuntimeException {
        SshIoException(String message, IOException cause) { super(message, cause); }
    }

    /** 一次 SSH 连通性检测的结果。 */
    public record SshConnectResult(boolean connected, String hostKeyType, String hostKeyFp,
                                   String serverVersion, String osDesc, long durationMs, String errorMessage) {
        public static SshConnectResult failed(String errorMessage, long durationMs) {
            return new SshConnectResult(false, null, null, null, null, durationMs, errorMessage);
        }

        public boolean isConnected() { return connected; }

        @Override
        public String toString() {
            return "SshConnectResult{connected=" + connected
                + ", hostKeyFp=" + hostKeyFp
                + ", serverVersion=" + serverVersion
                + ", osDesc=" + osDesc
                + ", durationMs=" + durationMs
                + ", errorMessage=" + errorMessage + "}";
        }
    }

    /** 一次远程命令的执行结果（退出码、标准输出、错误输出、耗时）。 */
    public record SshExecResult(Integer exitCode, String stdout, String stderr, long durationMs,
                                boolean timedOut, String errorMessage, boolean notSent) {
        public SshExecResult(Integer exitCode, String stdout, String stderr, long durationMs,
                             boolean timedOut, String errorMessage) {
            this(exitCode, stdout, stderr, durationMs, timedOut, errorMessage, false);
        }
        public boolean isSuccess() { return errorMessage == null && !timedOut && exitCode != null && exitCode == 0; }

        public static SshExecResult failed(String errorMessage, long durationMs, boolean timedOut) {
            return new SshExecResult(null, "", "", durationMs, timedOut, errorMessage);
        }

        public boolean isTimedOut() { return timedOut; }

        @Override
        public String toString() {
            return "SshExecResult{exitCode=" + exitCode
                + ", durationMs=" + durationMs
                + ", timedOut=" + timedOut
                + ", errorMessage=" + errorMessage + "}";
        }
    }
}
