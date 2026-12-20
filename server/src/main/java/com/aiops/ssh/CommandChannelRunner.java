package com.aiops.ssh;

import com.aiops.host.Host;
import com.aiops.ssh.SshExecutor.ExecCancellation;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor.SshIoException;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.aiops.ssh.SshSessionFactory.closeQuietly;
import static com.aiops.ssh.SshSessionFactory.fingerprintOf;
import static com.aiops.ssh.SshSessionFactory.humanError;

/** 执行命令并管理有界输出、超时及取消。 */
final class CommandChannelRunner {
    private static final Logger log = LoggerFactory.getLogger(CommandChannelRunner.class);
    static final int MAX_OUTPUT_BYTES = 512 * 1024;
    private static final long DRAIN_GRACE_MS = 250;
    private final int connectTimeoutMs;

    CommandChannelRunner(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    record CommandOutput(String stdout, String stderr, Integer exitCode, boolean timedOut) {}

    SshExecResult execute(Host host, String plainPassword, String command, int timeoutSeconds,
                              ExecCancellation cancellation, SshSessionFactory.SessionOpener sessions) {
        return execute(host, plainPassword, command, timeoutSeconds, cancellation, sessions, null);
    }

    SshExecResult execute(Host host, String plainPassword, String command, int timeoutSeconds,
                          ExecCancellation cancellation, SshSessionFactory.SessionOpener sessions, byte[] input) {
        long start = System.currentTimeMillis();
        Session session = null;
        boolean attemptedCommand = false;
        try {
            // 执行命令必须已有指纹：首次信任只能在「测试」里完成，
            // 否则密码会在指纹校验之前就发给未知服务器（中间人窗口）。
            session = sessions.open(host, plainPassword, cancellation);

            HostKey hk = session.getHostKey();
            String fp = hk == null ? null : fingerprintOf(hk);
            if (host.getHostKeyFp() != null && !host.getHostKeyFp().equals(fp)) {
                return new SshExecResult(null, "", "", System.currentTimeMillis() - start, false,
                    "主机密钥与记录不一致，已拒绝执行：" + host.getHostKeyFp() + " != " + fp, true);
            }

            attemptedCommand = true;
            CommandOutput out = runCommand(session, command, timeoutSeconds, cancellation, input);
            if (cancellation != null) cancellation.check();

            return new SshExecResult(
                out.exitCode(),
                truncate(out.stdout()),
                truncate(out.stderr()),
                System.currentTimeMillis() - start,
                out.timedOut(),
                out.timedOut() ? ("命令执行超过 " + timeoutSeconds + " 秒，已强制中断") : null
            );
        } catch (JSchException e) {
            return new SshExecResult(null, "", "", System.currentTimeMillis() - start, false,
                cancellation != null && cancellation.isCancelled() ? cancellation.reason() : humanError(e),
                !attemptedCommand);
        } catch (SshIoException e) {
            if (cancellation == null || !cancellation.isCancelled()) throw e;
            return SshExecResult.failed(cancellation.reason(), System.currentTimeMillis() - start, false);
        } finally {
            closeQuietly(session);
            if (cancellation != null) cancellation.clear();
        }
    }

    /** 终端会话持有取消句柄；关闭会话时直接终止 SSH 通道，不只关闭网页连接。 */
    static final class Cancellation {
        final String reason;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<Session> session = new AtomicReference<>();
        private final AtomicReference<ChannelExec> channel = new AtomicReference<>();

        Cancellation(String reason) { this.reason = reason; }

        public boolean isCancelled() { return cancelled.get(); }

        public boolean cancel() {
            ChannelExec active = channel.get();
            Session connected = session.get();
            if (!cancelled.compareAndSet(false, true)) return false;
            terminate(active, connected);
            return true;
        }

        void bind(Session value) throws JSchException {
            session.set(value);
            check();
        }

        void bind(ChannelExec value) throws JSchException {
            channel.set(value);
            check();
        }

        void check() throws JSchException {
            if (isCancelled()) {
                terminate();
                throw new JSchException(reason);
            }
        }

        private void terminate() {
            terminate(channel.get(), session.get());
        }

        private void terminate(ChannelExec active, Session connected) {
            if (active != null) {
                try { active.sendSignal("TERM"); }
                catch (Exception ignored) { /* 远端不支持信号时仍断开通道。 */ }
                finally {
                    try { active.disconnect(); }
                    catch (RuntimeException ignored) { /* 已关闭。 */ }
                }
            }
            closeQuietly(connected);
        }

        void clear() { channel.set(null); session.set(null); }
    }

    /**
     * 有上限的输出缓冲：写满后丢弃后续内容并标记已截断。
     *
     * <p>stdout 走的是「读出来再判断大小」那条路径，天然受限；stderr 由 JSch
     * **直接写入我们给的流**，若给一个裸的 ByteArrayOutputStream，远端往 stderr
     * 猛写就会一路进堆直到把平台进程撑爆。真实触发例子：AI 排查时跑
     * `grep -r 关键词 /`（grep 在只读白名单里），每遇到一个无权限目录就吐一行
     * Permission denied —— 文件多的地方轻易刷出几百 MB。
     */
    static final class BoundedOutputStream extends java.io.OutputStream {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private final int limit;
        private boolean truncated;

        BoundedOutputStream(int limit) {
            this.limit = limit;
        }

        @Override
        public synchronized void write(int b) {
            if (buf.size() >= limit) {
                truncated = true;
                return;
            }
            buf.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (buf.size() >= limit) {
                truncated = true;
                return;
            }
            int room = Math.min(len, limit - buf.size());
            buf.write(b, off, room);
            if (room < len) {
                truncated = true;
            }
        }

        /** 解码为文本；被截断时去掉尾部可能被切断的半个字符，并附上截断标记。 */
        synchronized String text() {
            String s = buf.toString(StandardCharsets.UTF_8);
            if (!truncated) {
                return s;
            }
            if (s.endsWith("�")) {
                s = s.substring(0, s.length() - 1);
            }
            return s + "\n...（输出过长已截断）";
        }

        synchronized byte[] bytes() { return buf.toByteArray(); }

        synchronized boolean isTruncated() { return truncated; }
    }

    CommandOutput runCommand(Session session, String command, int timeoutSeconds,
                                     ExecCancellation cancellation) throws JSchException {
        return runCommand(session, command, timeoutSeconds, cancellation, null);
    }

    private CommandOutput runCommand(Session session, String command, int timeoutSeconds,
                                     ExecCancellation cancellation, byte[] input) throws JSchException {
        if (cancellation != null) cancellation.check();
        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        channel.setCommand(command);

        channel.setPty(false);

        BoundedOutputStream errBuf = new BoundedOutputStream(MAX_OUTPUT_BYTES);
        channel.setErrStream(errBuf, true);

        channel.setInputStream(input == null ? null : new java.io.ByteArrayInputStream(input));

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds);
        boolean timedOut = false;

        try {
            if (cancellation != null) cancellation.bind(channel);
            InputStream in = channel.getInputStream();

            channel.connect(connectTimeoutMs);
            if (cancellation != null) cancellation.check();

            if (in == null) {
                return new CommandOutput("", errBuf.text(),
                    exitCodeOf(channel), false);
            }

            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            AtomicLong lastActivityAt = new AtomicLong(System.currentTimeMillis());
            AtomicBoolean readerDone = new AtomicBoolean(false);

            // 每命令一个一次性虚拟线程做输出采集：Java 25 起不再走平台线程池，
            // 阻塞在 in.read() 上的虚拟线程由 JVM 挂起，不占载体线程。
            Thread reader = Thread.ofVirtual().name("ssh-read-", 0).start(() -> {
                try {
                    byte[] buf = new byte[8192];
                    while (true) {
                        int n = in.read(buf);

                        if (n < 0) {
                            break;
                        }
                        if (n == 0) {
                            continue;
                        }
                        synchronized (outBuf) {
                            if (outBuf.size() < MAX_OUTPUT_BYTES) {
                                outBuf.write(buf, 0, n);
                            }
                        }
                        lastActivityAt.set(System.currentTimeMillis());
                    }
                } catch (Exception e) {
                    log.trace("读线程结束：{}", e.toString());
                } finally {
                    readerDone.set(true);
                }
            });
            // JSch 的 exec 通道不保证发送 EOF：仅靠 read() 返回 -1 判断结束可能
            // 永久阻塞（命令已结束却超时、输出为 0）。这里采用：
            // available() 轮询 + isClosed() 判定 + 读取线程静默一小段后收尾。
            // 超时的命令不排空剩余输出 —— 这里没有「排空」这一步，
            // 改超时语义时不要按那个前提推断。
            long closedAt = 0;
            try {
                while (true) {
                    if (cancellation != null) cancellation.check();
                    if (System.nanoTime() - deadline >= 0) {
                        timedOut = true;
                        break;
                    }

                    boolean closed = channel.isClosed();
                    if (closed && closedAt == 0) {
                        closedAt = System.currentTimeMillis();
                    }

                    long idleSince = Math.max(closedAt == 0 ? Long.MAX_VALUE : closedAt,
                                              lastActivityAt.get());
                    if (closed
                        && System.currentTimeMillis() - idleSince >= DRAIN_GRACE_MS) {
                        break;
                    }
                    if (readerDone.get() && closed) {
                        break;
                    }
                    Thread.sleep(10);
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                if (cancellation != null) cancellation.cancel();
                timedOut = true;
            } finally {
                try {
                    channel.disconnect();
                } catch (RuntimeException ignored) {
                }
                reader.interrupt();
            }

            Integer exitCode = timedOut ? null : exitCodeOf(channel);

            String stdoutFinal;
            synchronized (outBuf) {
                stdoutFinal = outBuf.toString(StandardCharsets.UTF_8);
            }
            return new CommandOutput(
                stdoutFinal,
                errBuf.text(),
                exitCode,
                timedOut);
        } catch (IOException e) {
            throw new SshIoException("读取 SSH 输出失败：" + e.getMessage(), e);
        } finally {
            channel.disconnect();
        }
    }

    private static Integer exitCodeOf(ChannelExec channel) {
        try {
            if (!channel.isClosed()) {
                return null;
            }
            int code = channel.getExitStatus();
            return code < 0 ? null : code;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 包内可见以便单测（与 {@link #fingerprintOf} 同一做法）。 */
    static String truncate(String s) {
        if (s == null) {
            return "";
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_OUTPUT_BYTES) {
            return s;
        }
        // 按字节直接截断会切在多字节字符（中文等）中间，解出来是一个替换字符
        // U+FFFD，而这段被污染的内容会进审计库、也会作为证据喂给模型。
        // 从截断点往回退到 UTF-8 字符边界：续字节形如 10xxxxxx。
        int cut = MAX_OUTPUT_BYTES;
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(bytes, 0, cut, StandardCharsets.UTF_8)
            + "\n...（输出过长已截断）";
    }

}
