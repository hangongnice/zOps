package com.aiops.ssh;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 主机指纹必须在发送密码之前校验。
 *
 * <p>JSch 会在 userauth 之前调用 {@link HostKeyRepository#check}，所以：
 * 指纹不符 → 返回 CHANGED，密码根本不会发出去；
 * 从未确认过指纹的主机 → 测试连接和执行命令一律拒绝。
 */
class SshHostKeyPinningTest {

    private static final byte[] RAW_KEY =
        "ed25519-test-key-material".getBytes(StandardCharsets.UTF_8);

    /** SSH 公钥 wire format：uint32 len + type + uint32 len + key */
    private static byte[] blob(String type, byte[] key) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] t = type.getBytes(StandardCharsets.UTF_8);
        writeInt(out, t.length);
        out.write(t);
        writeInt(out, key.length);
        out.write(key);
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    @Test
    void rawAndHostKeyFingerprintsAgree() throws Exception {
        byte[] wire = blob("ssh-ed25519", RAW_KEY);
        HostKey hk = new HostKey("host", wire);

        assertEquals(SshExecutor.fingerprintOf(wire), SshExecutor.fingerprintOf(hk));
    }

    @Test
    void pinnedFingerprintMustMatch() throws Exception {
        byte[] wire = blob("ssh-ed25519", RAW_KEY);
        String fp = SshExecutor.fingerprintOf(wire);

        assertEquals(HostKeyRepository.OK,
            new SshExecutor.PinnedHostKeys(fp).check("host", wire));
        assertEquals(HostKeyRepository.CHANGED,
            new SshExecutor.PinnedHostKeys("SHA256:wrong").check("host", wire));
    }

    @Test
    void unknownFingerprintIsNeverTrusted() throws Exception {
        byte[] wire = blob("ssh-ed25519", RAW_KEY);

        assertEquals(HostKeyRepository.NOT_INCLUDED,
            new SshExecutor.PinnedHostKeys(null).check("host", wire));
    }

    @Test
    void unconfirmedHostCannotStartPasswordAuthentication() {
        var host = new com.aiops.host.Host();
        var result = new SshExecutor().testConnect(host, "synthetic-password");
        assertEquals(false, result.isConnected());
        org.junit.jupiter.api.Assertions.assertTrue(result.errorMessage().contains("指纹"));
    }
}
