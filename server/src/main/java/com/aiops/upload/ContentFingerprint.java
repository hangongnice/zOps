package com.aiops.upload;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

/** v1: SHA256(每个固定 8MiB 块的 SHA256 字节串)。浏览器和服务端均保持有界内存。 */
public final class ContentFingerprint {
    private ContentFingerprint() { }
    public static String compute(Path path) throws Exception {
        MessageDigest root = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536];
            MessageDigest chunk = MessageDigest.getInstance("SHA-256");
            int remaining = 8 * 1024 * 1024, n;
            boolean pending = false;
            while ((n = in.read(buffer, 0, Math.min(buffer.length, remaining))) != -1) {
                chunk.update(buffer, 0, n);
                pending = true;
                remaining -= n;
                if (remaining == 0) { root.update(chunk.digest()); remaining = 8 * 1024 * 1024; pending = false; }
            }
            if (pending) root.update(chunk.digest());
        }
        return HexFormat.of().formatHex(root.digest());
    }
}
