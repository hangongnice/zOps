package com.aiops.ssh;

import com.aiops.host.Host;
import com.aiops.ssh.CommandChannelRunner.BoundedOutputStream;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.aiops.ssh.SshSessionFactory.closeQuietly;

/** 安全文件助手传输与 SFTP 目录浏览。 */
final class RemoteFileTransferClient {
    private static final String FILE_HELPER = loadFileHelper();
    private final int connectTimeoutMs;
    private final SshSessionFactory.SessionOpener sessions;

    RemoteFileTransferClient(int connectTimeoutMs, SshSessionFactory.SessionOpener sessions) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.sessions = sessions;
    }

    /**
     * SFTP 传输的兜底超时。put/get 是纯阻塞 IO，网络半开或对端卡住时会
     * 无限期挂住请求线程（前端 120s 超时只是不再等，服务端线程仍挂着，
     * 可被用来耗尽 Tomcat 线程池）。到点就断开底层会话强制解除阻塞。
     */
    private static final long SFTP_TIMEOUT_MS = 120_000;

    /** 在一次性虚拟线程里跑阻塞的 SFTP 传输，到点未完成就断会话强制中断。 */
    private void runSftp(String action, Runnable io) {
        java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(io, null);
        Thread.ofVirtual().name("sftp-" + action).start(task);
        try {
            task.get(SFTP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException(
                "文件" + action + "超过 " + (SFTP_TIMEOUT_MS / 1000) + " 秒未完成，已强制中断");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("文件" + action + "失败：" + c.getMessage(), c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("文件" + action + "被中断");
        }
    }

    private static String loadFileHelper() {
        try (InputStream in = RemoteFileTransferClient.class.getResourceAsStream("/remote/secure_file_helper.py")) {
            if (in == null) throw new IllegalStateException("缺少安全文件操作脚本");
            return Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException("无法加载安全文件操作脚本", e);
        }
    }

    /** Fixed helper program, with all remote paths passed as shell-quoted arguments. */
    static String secureFileCommand(String action, List<String> arguments) {
        if (!List.of("upload", "download", "compress", "extract", "trash-origin", "trash-restore", "trash-put", "trash-purge",
            "move", "copy", "remove", "mkdir").contains(action)) {
            throw new IllegalArgumentException("unsupported file action");
        }
        StringBuilder cmd = new StringBuilder("python3 -c 'import base64;exec(base64.b64decode(\"")
            .append(FILE_HELPER).append("\"))' ").append(shellArg(action));
        for (String argument : arguments) cmd.append(' ').append(shellArg(argument));
        return cmd.toString();
    }

    private static String shellArg(String value) {
        if (value == null || value.indexOf('\0') >= 0) throw new IllegalArgumentException("invalid file path");
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** Binary-safe helper transport, with a bounded output and a hard deadline. */
    private byte[] secureTransfer(Session session, String action, String remotePath,
                                  InputStream input, int maxBytes) throws JSchException {
        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        BoundedOutputStream output = new BoundedOutputStream(maxBytes);
        BoundedOutputStream errors = new BoundedOutputStream(16 * 1024);
        channel.setCommand(secureFileCommand(action, List.of(remotePath)));
        channel.setPty(false);
        channel.setInputStream(input, true);
        channel.setOutputStream(output, true);
        channel.setErrStream(errors, true);
        try {
            channel.connect(connectTimeoutMs);
            long deadline = System.currentTimeMillis() + ("upload".equals(action) ? LARGE_FILE_TIMEOUT_MS : SFTP_TIMEOUT_MS);
            while (!channel.isClosed()) {
                if (System.currentTimeMillis() >= deadline) {
                    throw new IllegalStateException("文件操作超时，请检查远端主机");
                }
                if (output.isTruncated()) {
                    throw new IllegalStateException("文件超过下载大小限制");
                }
                try { Thread.sleep(10); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("文件操作已中断", e);
                }
            }
            if (channel.getExitStatus() != 0) {
                String detail = errors.text().trim();
                throw new IllegalStateException(detail.isEmpty()
                    ? "远端安全文件操作失败，请确认已安装 Python 3" : detail);
            }
            if (output.isTruncated()) throw new IllegalStateException("文件超过下载大小限制");
            return output.bytes();
        } finally {
            channel.disconnect();
        }
    }

    /** 上传通过远端目录描述符进行，不跟随符号链接。 */
    long uploadFile(Host host, String plainPassword, String remotePath,
                           InputStream data, long size) {
        Session session = null;
        try {
            session = sessions.open(host, plainPassword, null);
            secureTransfer(session, "upload", remotePath, data, 1024);
            return size;
        } catch (JSchException e) {
            throw new IllegalStateException("文件上传失败：" + e.getMessage(), e);
        } finally {
            closeQuietly(session);
        }
    }

    /** 通过 SFTP 下载文件；超过 maxBytes 直接拒绝，避免把内存撑爆。 */
    byte[] downloadFile(Host host, String plainPassword, String remotePath, int maxBytes) {
        Session session = null;
        try {
            session = sessions.open(host, plainPassword, null);
            return secureTransfer(session, "download", remotePath, null, maxBytes);
        } catch (JSchException e) {
            throw new IllegalStateException("文件下载失败：" + e.getMessage(), e);
        } finally {
            closeQuietly(session);
        }
    }

    /** 大文件传输允许一小时，10GiB 上传/下载不沿用普通操作的两分钟超时。 */
    private static final long LARGE_FILE_TIMEOUT_MS = 3_600_000L;

    /**
     * 把远端文件流式写到本地文件，不在内存里攒整份内容。
     * 仍然走远端安全文件助手，继承路径黑名单与符号链接防护。
     */
    long downloadFileToFile(Host host, String plainPassword, String remotePath, Path target) {
        Session session = null;
        ChannelExec channel = null;
        try {
            session = sessions.open(host, plainPassword, null);
            channel = (ChannelExec) session.openChannel("exec");
            channel.setCommand(secureFileCommand("download", List.of(remotePath)));
            channel.setPty(false);
            BoundedOutputStream errors = new BoundedOutputStream(16 * 1024);
            channel.setErrStream(errors, true);
            long[] written = {0};
            try (OutputStream file = Files.newOutputStream(target)) {
                OutputStream counting = new OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        file.write(b);
                        written[0]++;
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        file.write(b, off, len);
                        written[0] += len;
                    }
                };
                channel.setOutputStream(counting, true);
                channel.connect(connectTimeoutMs);
                long deadline = System.currentTimeMillis() + LARGE_FILE_TIMEOUT_MS;
                while (!channel.isClosed()) {
                    if (System.currentTimeMillis() >= deadline) {
                        throw new IllegalStateException("文件下载超时，请检查远端主机或网络");
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("文件下载已中断", e);
                    }
                }
                if (channel.getExitStatus() != 0) {
                    String detail = errors.text().trim();
                    throw new IllegalStateException(detail.isEmpty()
                        ? "远端安全文件操作失败，请确认已安装 Python 3" : detail);
                }
                return written[0];
            }
        } catch (IOException | JSchException e) {
            throw new IllegalStateException("文件下载失败：" + e.getMessage(), e);
        } finally {
            if (channel != null) {
                channel.disconnect();
            }
            closeQuietly(session);
        }
    }

    /** 单次目录浏览最多返回多少条：目录可能几万项，全量传回前端没意义。 */
    private static final int MAX_LIST_ENTRIES = 500;

    /** 通过 SFTP 列目录；返回名称、大小、是否目录、权限、修改时间（秒）。 */
    List<Map<String, Object>> listFiles(Host host, String plainPassword, String remotePath) {
        Session session = null;
        ChannelSftp sftp = null;
        try {
            session = sessions.open(host, plainPassword, null);
            sftp = (ChannelSftp) session.openChannel("sftp");
            sftp.connect(connectTimeoutMs);
            final ChannelSftp ch = sftp;
            final List<Map<String, Object>> out = new ArrayList<>();
            runSftp("列目录", () -> {
                try {
                    ch.ls(remotePath, e -> {
                        String name = e.getFilename();
                        if (".".equals(name) || "..".equals(name)) {
                            return ChannelSftp.LsEntrySelector.CONTINUE;
                        }
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", name);
                        m.put("dir", e.getAttrs().isDir());
                        m.put("size", e.getAttrs().getSize());
                        m.put("perms", e.getAttrs().getPermissionsString());
                        m.put("mtime", e.getAttrs().getMTime());
                        // 属主 id：名字在 RemoteFileMetaService 里用 getent 批量反查，
                        // 这里只带原始数字，避免每列一个文件就多一次 SSH。
                        m.put("uid", e.getAttrs().getUId());
                        m.put("gid", e.getAttrs().getGId());
                        out.add(m);
                        return out.size() == MAX_LIST_ENTRIES
                            ? ChannelSftp.LsEntrySelector.BREAK : ChannelSftp.LsEntrySelector.CONTINUE;
                    });
                } catch (com.jcraft.jsch.SftpException e) {
                    throw new IllegalStateException(e.getMessage(), e);
                }
            });
            return out;
        } catch (JSchException e) {
            throw new IllegalStateException("列目录失败：" + e.getMessage(), e);
        } finally {
            if (sftp != null) {
                sftp.disconnect();
            }
            closeQuietly(session);
        }
    }

}
