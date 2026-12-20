package com.aiops.ssh;

import com.aiops.host.Host;
import com.aiops.ssh.SshExecutor.ExecCancellation;
import com.aiops.ssh.SshExecutor.SshConnectResult;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** 建立经过地址与主机指纹校验的 SSH 会话，不处理凭据解密。 */
final class SshSessionFactory {
    private static final Logger log = LoggerFactory.getLogger(SshSessionFactory.class);
    private final int connectTimeoutMs;
    private final com.aiops.security.SecurityService crypto;
    private static final String OS_PROBE_COMMAND =
        ". /etc/os-release 2>/dev/null; echo ${PRETTY_NAME:-unknown}";

    SshSessionFactory(int connectTimeoutMs) {
        this(connectTimeoutMs, null);
    }

    SshSessionFactory(int connectTimeoutMs, com.aiops.security.SecurityService crypto) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.crypto = crypto;
    }

    /** 通过门面打开会话，保留调用方覆盖 openSession 的入口。 */
    @FunctionalInterface
    interface SessionOpener {
        Session open(Host host, String plainPassword, ExecCancellation cancellation) throws JSchException;
    }

    SshConnectResult testConnect(Host host, String plainPassword, SessionOpener sessions,
                                 int defaultExecTimeoutSeconds) {
        long start = System.currentTimeMillis();
        Session session = null;
        try {
            session = sessions.open(host, plainPassword, null);

            HostKey hk = session.getHostKey();
            String keyType = hk == null ? null : hk.getType();
            String fp = hk == null ? null : fingerprintOf(hk);

            if (host.getHostKeyFp() != null && !host.getHostKeyFp().equals(fp)) {
                log.warn("主机 {}:{} 主机密钥与记录不符，疑似被替换", host.getHost(), host.getPort());
                return new SshConnectResult(false, keyType, fp,
                    session.getServerVersion(), null,
                    System.currentTimeMillis() - start,
                    "主机密钥与首次记录的不一致（记录 " + host.getHostKeyFp() + "，实际 " + fp
                        + "）。可能发生了中间人攻击或服务器重装，已拒绝连接。");
            }

            String osDesc = null;
            try {
                var out = new CommandChannelRunner(connectTimeoutMs)
                    .runCommand(session, OS_PROBE_COMMAND, defaultExecTimeoutSeconds, null);
                osDesc = out.stdout() == null || out.stdout().isBlank()
                    ? null : firstLine(out.stdout());
            } catch (Exception e) {
                log.debug("读取系统版本失败：{}", e.getMessage());
            }

            return new SshConnectResult(true, keyType, fp, session.getServerVersion(),
                osDesc, System.currentTimeMillis() - start, null);
        } catch (JSchException e) {
            return SshConnectResult.failed(humanError(e), System.currentTimeMillis() - start);
        } finally {
            closeQuietly(session);
        }
    }

    /**
     * 只取主机指纹，不发送任何口令。
     *
     * <p>这是首次登记主机时必须先做的一步：主机还没保存指纹时，{@link #openSession}
     * 会直接拒绝建连（不给密码），于是用户既测不了连接、也拿不到指纹，形成死锁。
     *
     * <p>做法：在 KEX 阶段用一个「记录型」HostKeyRepository 接住服务端公钥，
     * 拿到之后立刻断开。整个过程在 userauth 之前结束，密码从未离开本机，
     * 因此这一步即使被中间人截获也拿不到任何凭据 —— 只能拿到对方的公钥，
     * 而公钥本来就要用户自己去可信渠道核对。
     */
    SshConnectResult probeFingerprint(Host host) {
        long start = System.currentTimeMillis();
        Session session = null;
        try {
            InetAddress target = resolveChecked(host.getHost());
            JSch jsch = new JSch();
            CapturingHostKeys capture = new CapturingHostKeys();
            jsch.setHostKeyRepository(capture);

            // StrictHostKeyChecking=no + 不接受任何认证方式：JSch 完成 KEX、
            // 拿到主机密钥后就会因为没有可用的认证方法而失败，我们只取那份密钥。
            session = jsch.getSession(host.getUsername(), target.getHostAddress(), host.getPort());
            session.setConfig("StrictHostKeyChecking", "no");
            session.setConfig("PreferredAuthentications", "none");
            try {
                session.connect(connectTimeoutMs);
            } catch (JSchException e) {
                // 预期中的失败：没有任何认证方式必然被拒。只要已经拿到主机密钥就算成功。
                if (capture.key == null) {
                    return SshConnectResult.failed(humanError(e), System.currentTimeMillis() - start);
                }
            }
            if (capture.key == null) {
                return SshConnectResult.failed(
                    "没有拿到主机密钥：对方可能不是 SSH 服务，或端口不通",
                    System.currentTimeMillis() - start);
            }
            return new SshConnectResult(true, capture.key.getType(), fingerprintOf(capture.key),
                session.getServerVersion(), null, System.currentTimeMillis() - start, null);
        } catch (JSchException e) {
            return SshConnectResult.failed(humanError(e), System.currentTimeMillis() - start);
        } catch (RuntimeException e) {
            return SshConnectResult.failed(
                e.getMessage() == null ? "读取主机指纹失败" : e.getMessage(),
                System.currentTimeMillis() - start);
        } finally {
            closeQuietly(session);
        }
    }

    Session openSession(Host host, String plainPassword, ExecCancellation cancellation)
        throws JSchException {
        if (cancellation != null) cancellation.check();
        if (host.getHostKeyFp() == null || host.getHostKeyFp().isBlank()) {
            throw new JSchException("请先从可信渠道核对并保存 SSH 主机指纹");
        }
        // 先解析并校验，再用解析后的 IP 连接：避免校验之后 DNS 重绑定到
        // 内网服务或云元数据地址（169.254.169.254 等）。
        InetAddress target = resolveChecked(host.getHost());

        JSch jsch = new JSch();
        // 在 KEX 阶段就校验主机密钥：JSch 会在 userauth（发送密码）之前
        // 调用这个 repository，因此指纹不符时密码不会被发送。
        jsch.setHostKeyRepository(new PinnedHostKeys(host.getHostKeyFp()));

        Session session = jsch.getSession(host.getUsername(), target.getHostAddress(), host.getPort());
        session.setConfig("StrictHostKeyChecking", "yes");
        if (Host.AUTH_PRIVATE_KEY.equals(host.getAuthType())) {
            byte[] key = null;
            byte[] phrase = null;
            try {
                if (crypto == null) throw new IllegalStateException("凭据解密服务不可用");
                key = crypto.decrypt(host.getPrivateKeyEnc()).getBytes(StandardCharsets.UTF_8);
                if (host.getPassphraseEnc() != null)
                    phrase = crypto.decrypt(host.getPassphraseEnc()).getBytes(StandardCharsets.UTF_8);
                // 独立实例只加载显式私钥，不读取文件、agent 或默认身份。
                jsch.addIdentity("host-" + host.getId(), key, null, phrase);
                session.setConfig("PreferredAuthentications", "publickey");
            } catch (JSchException | RuntimeException e) {
                throw new JSchException("无法加载 SSH 私钥，请检查私钥、口令及凭据加密配置");
            } finally {
                if (key != null) java.util.Arrays.fill(key, (byte) 0);
                if (phrase != null) java.util.Arrays.fill(phrase, (byte) 0);
            }
        } else if (Host.AUTH_PASSWORD.equals(host.getAuthType())) {
            session.setPassword(plainPassword);
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive");
        } else {
            throw new JSchException("不支持的 SSH 认证方式");
        }
        try {
            if (cancellation != null) cancellation.bind(session);
            session.connect(connectTimeoutMs);
            if (cancellation != null) cancellation.check();
            return session;
        } catch (JSchException | RuntimeException e) {
            closeQuietly(session);
            throw e;
        }
    }

    /**
     * 记录型主机密钥仓库：只把服务端公钥接住，不做任何校验。
     *
     * <p>仅用于 {@link #probeFingerprint}。其它所有连接仍必须走
     * {@link PinnedHostKeys}，按已确认的指纹比对。
     */
    static class CapturingHostKeys implements com.jcraft.jsch.HostKeyRepository {
        volatile HostKey key;

        @Override
        public int check(String host, byte[] keyBytes) {
            if (key == null) {
                try {
                    key = new HostKey(host, keyBytes);
                } catch (JSchException e) {
                    log.debug("解析主机密钥失败：{}", e.getMessage());
                }
            }
            // NOT_INCLUDED：让 JSch 继续走它的流程，我们在 connect 失败后自己读 key。
            return NOT_INCLUDED;
        }

        @Override
        public void add(HostKey hostkey, com.jcraft.jsch.UserInfo ui) {
            if (key == null) {
                key = hostkey;
            }
        }

        @Override
        public void remove(String host, String type) {
        }

        @Override
        public void remove(String host, String type, byte[] key) {
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return "capture-only";
        }

        @Override
        public HostKey[] getHostKey() {
            return new HostKey[0];
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            return new HostKey[0];
        }
    }

    /**
     * 固定主机密钥：所有连接均须匹配已由用户确认的指纹。
     */
    static class PinnedHostKeys implements com.jcraft.jsch.HostKeyRepository {
        private final String expectedFingerprint;
        PinnedHostKeys(String expectedFingerprint) {
            this.expectedFingerprint = expectedFingerprint;
        }

        @Override
        public int check(String host, byte[] key) {
            String actual = fingerprintOf(key);
            if (expectedFingerprint != null) {
                return expectedFingerprint.equals(actual) ? OK : CHANGED;
            }
            return NOT_INCLUDED;
        }

        @Override
        public void add(HostKey hostkey, com.jcraft.jsch.UserInfo ui) {
        }

        @Override
        public void remove(String host, String type) {
        }

        @Override
        public void remove(String host, String type, byte[] key) {
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return "aiops-pinned";
        }

        @Override
        public HostKey[] getHostKey() {
            return new HostKey[0];
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            return new HostKey[0];
        }
    }

    private static InetAddress resolveChecked(String host) throws JSchException {
        try {
            InetAddress target = InetAddress.getByName(host);
            // 代理软件（Clash / Surge）开启 TUN 或 DNS 接管后，域名会被解析到 198.18.0.0/15
            // 的 fake-ip 段，由代理在本机还原成真实目标。这一段既不是私网也不是云元数据地址，
            // 连接只会落到用户自己配置的主机上，因此与模型接口采用同一口径放行。
            if (com.aiops.host.HostAddressGuard.isBlocked(target)
                && !com.aiops.host.HostAddressGuard.isProxyFakeIp(target)) {
                throw new JSchException("拒绝连接该地址：" + target.getHostAddress()
                    + "（回环、链路本地、组播、云元数据与保留地址）");
            }
            return target;
        } catch (java.net.UnknownHostException e) {
            throw new JSchException("无法解析主机地址：" + host);
        }
    }

    static String fingerprintOf(HostKey hk) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(hk.getKey());
        } catch (IllegalArgumentException e) {
            raw = hk.getKey().getBytes(StandardCharsets.UTF_8);
        }
        return fingerprintOf(raw);
    }

    static String fingerprintOf(byte[] raw) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(raw);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(sha);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    static String humanError(JSchException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        String lower = m.toLowerCase();
        // 必须放在 unknownhost 之前：UnknownHostKey 也包含 "unknownhost"
        if (lower.contains("hostkey") || lower.contains("host key")
            || lower.contains("unknownhostkey")) {
            return "主机指纹校验未通过。请通过可信渠道核对指纹，再在「主机管理」中保存；"
                + "主机重装后也需先核对新指纹。";
        }
        if (lower.contains("auth fail") || lower.contains("userauth") || lower.contains("invalid password")) {
            return "认证失败：用户名或认证凭据不正确（密码、私钥或口令）";
        }
        if (lower.contains("connection refused")) {
            return "连接被拒绝：目标端口没有 SSH 服务在监听";
        }
        if (lower.contains("timeout")) {
            return "连接超时：主机不可达或被防火墙拦截";
        }
        if (lower.contains("unknownhost")) {
            return "主机名无法解析";
        }
        return "SSH 连接失败：" + m;
    }

    static void closeQuietly(Session session) {
        if (session == null) return;
        try { session.disconnect(); }
        catch (RuntimeException ignored) { /* 取消与正常收尾可能同时关闭同一连接。 */ }
    }

    private static String firstLine(String s) {
        if (s == null || s.isBlank()) {
            return "";
        }
        String[] lines = s.split("\\R");
        return lines.length == 0 ? "" : lines[0].trim();
    }

}
