package com.aiops.ops;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.ssh.SshExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 大文件下载缓存：先把远端文件流式拉到应用服务器，浏览器再用 Range 分片并发拉取。
 * 远端 SSH 通道是单流，直接透传无法做多线程下载，所以必须缓存这一步。
 */
@Service
public class DownloadCacheService {
    public static final String PREPARING = "PREPARING";
    public static final String READY = "READY";
    public static final String FAILED = "FAILED";
    private static final long IDLE_TTL_SECONDS = 1800;

    private final SshExecutor ssh;
    private final Path root;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public DownloadCacheService(SshExecutor ssh,
                                @Value("${aiops.storage.upload-dir:uploads}") String uploadDir) {
        this.ssh = ssh;
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    public Entry prepare(long ownerId, Host host, String password, String remotePath) {
        cleanup();
        String id = UUID.randomUUID().toString();
        Path file = root.resolve(".downloads").resolve(id + ".bin");
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException e) {
            throw new BizException(500, "创建下载缓存目录失败：" + e.getMessage());
        }
        Entry e = new Entry(id, file.getFileName().toString(), PREPARING, 0, null,
            Instant.now(), ownerId, host.getId());
        entries.put(id, e);
        Thread.ofVirtual().name("download-" + id).start(() -> {
            try {
                long size = ssh.downloadFileToFile(host, password, remotePath, file);
                e.size = size;
                e.status = READY;
                e.touchedAt = Instant.now();
            } catch (RuntimeException ex) {
                e.status = FAILED;
                e.error = ex.getMessage() == null ? "下载失败" : ex.getMessage();
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // 失败文件删不掉不影响用户看到错误信息
                }
            }
        });
        return e;
    }

    public Entry status(long ownerId, String downloadId) {
        Entry e = requireOwned(ownerId, downloadId);
        e.touchedAt = Instant.now();
        return e;
    }

    public Path file(long ownerId, String downloadId) {
        Entry e = status(ownerId, downloadId);
        if (!READY.equals(e.status)) {
            throw new BizException(409, "文件还在准备中，请稍后再试");
        }
        return root.resolve(".downloads").resolve(e.fileName);
    }

    /**
     * 取缓存条目并校验发起人。
     *
     * <p>downloadId 会出现在前端 URL、浏览器历史、反向代理访问日志和截图里，
     * 只凭它就能整份拉走别人从服务器下载的文件属于越权。分片上传
     * （{@code UploadService.owned}）和附件（{@code AttachmentService}）都绑了主人，
     * 这里必须同口径 —— 否则权限被收回后，手里的旧 ID 仍然有效。
     */
    Entry requireOwned(long ownerId, String downloadId) {
        Entry e = entries.get(downloadId);
        if (e == null) {
            throw new BizException(404, "下载已经过期，请重新发起");
        }
        if (e.ownerId != ownerId) {
            throw new BizException(403, "这个下载不属于当前账号");
        }
        return e;
    }

    public void cleanup() {
        Instant cutoff = Instant.now().minusSeconds(IDLE_TTL_SECONDS);
        entries.entrySet().removeIf(entry -> {
            if (entry.getValue().touchedAt.isBefore(cutoff)) {
                deleteQuietly(root.resolve(".downloads").resolve(entry.getValue().fileName));
                return true;
            }
            return false;
        });
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // 清理失败留给下次
        }
    }

    /** 缓存条目；下载线程只改 status/size/error，读方按 volatile 可见。 */
    public static class Entry {
        public final String downloadId;
        final Long hostId;
        public final String fileName;
        /** 发起下载的账号：缓存文件只对本人开放。 */
        public final long ownerId;
        public volatile String status;
        public volatile long size;
        public volatile String error;
        public volatile Instant touchedAt;

        Entry(String downloadId, String fileName, String status, long size,
              String error, Instant touchedAt, long ownerId, Long hostId) {
            this.downloadId = downloadId;
            this.hostId = hostId;
            this.fileName = fileName;
            this.status = status;
            this.size = size;
            this.error = error;
            this.touchedAt = touchedAt;
            this.ownerId = ownerId;
        }
    }
}
