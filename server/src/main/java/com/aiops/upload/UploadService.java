package com.aiops.upload;

import com.aiops.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** 分片上传：落盘、位图、合并与清理。 */
@Service
public class UploadService {
    // CSV 位图必须能装入 VARCHAR(8000)，10GiB / 8MiB 为 1280 片。
    private static final int MAX_CHUNKS = 1600;
    private final Object[] locks = java.util.stream.IntStream.range(0, 128).mapToObj(i -> new Object()).toArray();

    /** 当前产品只支持单实例；同一上传的写片、合并、交付、清理共享有界锁。 */
    public <T> T withUploadLock(String id, java.util.function.Supplier<T> action) {
        synchronized (locks[Math.floorMod(id.hashCode(), locks.length)]) { return action.get(); }
    }

    private final UploadSessionRepo repo;
    private final UploadProperties props;
    private final Path root;
    private final com.aiops.attachment.AttachmentRepo attachments;
    @Value("${aiops.upload.owner-quota-bytes:10737418240}")
    private long ownerQuotaBytes = 10L * 1024 * 1024 * 1024;

    public UploadService(UploadSessionRepo repo, UploadProperties props,
                         @Value("${aiops.storage.upload-dir:uploads}") String uploadDir,
                         com.aiops.attachment.AttachmentRepo attachments) {
        this.repo = repo;
        this.props = props;
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.attachments = attachments;
    }

    public synchronized UploadSession init(long ownerId, String purpose,
                              String fileName, long fileSize,
                              Long targetHostId, String remotePath) {
        return init(ownerId, purpose, fileName, fileSize, targetHostId, remotePath, null);
    }

    public synchronized UploadSession init(long ownerId, String purpose, String fileName, long fileSize,
                                            Long targetHostId, String remotePath, String contentHash) {
        if (contentHash != null && !contentHash.matches("[a-f0-9]{64}")) throw new BizException(400, "文件摘要格式不正确");
        if (!UploadSession.PURPOSE_ATTACHMENT.equals(purpose) && !UploadSession.PURPOSE_FILE_TRANSFER.equals(purpose)
                && !UploadSession.PURPOSE_RELEASE.equals(purpose)) {
            throw new BizException(400, "上传用途无效");
        }
        long max = UploadSession.PURPOSE_ATTACHMENT.equals(purpose)
            ? props.getMaxAttachmentBytes() : props.getMaxTransferBytes();
        if (fileSize <= 0) {
            throw new BizException(400, "文件是空的");
        }
        if (fileSize > max) {
            throw new BizException(400, "文件超过上限：" + human(max));
        }
        long chunk = props.getChunkSize();
        if (chunk <= 0) {
            throw new BizException(500, "分片大小配置不正确");
        }
        long count = (fileSize - 1) / chunk + 1;
        if (count > MAX_CHUNKS) {
            throw new BizException(400, "分片数量过多，请调大分片或换小文件");
        }
        int total = (int) count;
        try {
            Files.createDirectories(root);
            long usable = Files.getFileStore(root).getUsableSpace();
            var active = repo.findByStatusIn(List.of(UploadSession.STATUS_UPLOADING, UploadSession.STATUS_MERGING));
            long ownerReserved = active.stream().filter(s -> s.getOwnerId().equals(ownerId) && UploadSession.PURPOSE_ATTACHMENT.equals(s.getPurpose()))
                .mapToLong(UploadSession::getFileSize).sum();
            if (UploadSession.PURPOSE_ATTACHMENT.equals(purpose) && (ownerQuotaBytes <= 0 || fileSize > ownerQuotaBytes - attachments.totalSize(ownerId) - ownerReserved)) {
                throw new BizException(413, "账号文件存储额度不足，请先在附件管理中删除不需要的文件");
            }
            if (active.size() >= 32 || active.stream().filter(s -> s.getOwnerId().equals(ownerId)).count() >= 8) {
                throw new BizException(429, "未完成的上传过多，请先完成或取消已有上传");
            }
            // 保守预留所有活跃文件的双份空间；磁盘已用部分再次计入，优先保证安全余量。
            long reserved = active.stream().mapToLong(UploadSession::getFileSize).sum();
            if (fileSize > (usable - 512L * 1024 * 1024) / 2 - reserved) {
                throw new BizException(507, "服务器剩余空间不足，无法接收该文件");
            }
        } catch (IOException e) {
            throw new BizException(500, "无法检查存储目录：" + e.getMessage());
        }
        UploadSession s = new UploadSession();
        s.setId(UUID.randomUUID().toString());
        s.setOwnerId(ownerId);
        s.setPurpose(purpose);
        s.setFileName(sanitize(fileName));
        s.setFileSize(fileSize);
        s.setContentHash(contentHash);
        s.setChunkSize(chunk);
        s.setTotalChunks(total);
        s.setReceivedBitmap("");
        s.setTargetHostId(targetHostId);
        s.setRemotePath(remotePath);
        s.setStatus(UploadSession.STATUS_UPLOADING);
        Instant now = Instant.now();
        s.setCreatedAt(now);
        s.setUpdatedAt(now);
        s.setExpiresAt(now.plusSeconds(props.getSessionTtlHours() * 3600L));
        repo.save(s);
        try {
            Files.createDirectories(chunkDir(s.getId()));
        } catch (IOException e) {
            throw new BizException(500, "创建临时目录失败：" + e.getMessage());
        }
        return s;
    }

    public void putChunk(long ownerId, String uploadId, int index, InputStream in, long size) {
        withUploadLock(uploadId, () -> { putChunkLocked(ownerId, uploadId, index, in, size); return null; });
    }

    private void putChunkLocked(long ownerId, String uploadId, int index, InputStream in, long size) {
        UploadSession s = owned(ownerId, uploadId);
        if (!UploadSession.STATUS_UPLOADING.equals(s.getStatus())) {
            throw new BizException(409, "上传已结束，不能再追加分片");
        }
        if (index < 0 || index >= s.getTotalChunks()) {
            throw new BizException(400, "分片序号越界");
        }
        long expected = index == s.getTotalChunks() - 1
            ? s.getFileSize() - (long) index * s.getChunkSize()
            : s.getChunkSize();
        if (size != expected) {
            throw new BizException(400, "分片大小不符：期望 " + expected + " 字节，收到 " + size);
        }
        Path target = chunkDir(uploadId).resolve(index + ".part");
        Path temporary = target.resolveSibling(index + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temporary,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buffer = new byte[65536];
                long copied = 0;
                int count;
                while ((count = in.read(buffer)) != -1) {
                    copied += count;
                    if (copied > expected) throw new BizException(400, "分片实际大小超过声明长度");
                    out.write(buffer, 0, count);
                }
                if (copied != expected) throw new BizException(400, "分片实际大小不足，请重试");
            }
            if (Files.exists(target) && bitmap(s.getReceivedBitmap()).contains(index)) {
                if (Files.mismatch(target, temporary) != -1) throw new BizException(409, "相同分片序号的内容不一致");
            } else {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (IOException e) {
            throw new BizException(500, "写入分片失败：" + e.getMessage());
        } finally {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
        // 外层已经按上传 ID 串行化分片、合并和取消。
        UploadSession fresh = owned(ownerId, uploadId);
        Set<Integer> got = bitmap(fresh.getReceivedBitmap());
        got.add(index);
        fresh.setReceivedBitmap(join(got));
        fresh.setUpdatedAt(Instant.now());
        repo.save(fresh);
    }

    public List<Integer> received(long ownerId, String uploadId) {
        return new ArrayList<>(bitmap(owned(ownerId, uploadId).getReceivedBitmap()));
    }

    public Path complete(long ownerId, String uploadId) {
        return withUploadLock(uploadId, () -> completeLocked(ownerId, uploadId));
    }

    private Path completeLocked(long ownerId, String uploadId) {
        UploadSession s = owned(ownerId, uploadId);
        if (!UploadSession.STATUS_UPLOADING.equals(s.getStatus())) {
            throw new BizException(409, "该上传已经完成或正在合并");
        }
        Set<Integer> got = bitmap(s.getReceivedBitmap());
        if (got.size() != s.getTotalChunks()) {
            throw new BizException(400, "还有分片未上传，共缺 "
                + (s.getTotalChunks() - got.size()) + " 片");
        }
        Path out = root.resolve("merged").resolve(uploadId + ".bin");
        s.setStatus(UploadSession.STATUS_MERGING);
        s.setUpdatedAt(Instant.now());
        repo.save(s);
        try {
            Files.createDirectories(out.getParent());
            try (OutputStream w = Files.newOutputStream(out,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                for (int i = 0; i < s.getTotalChunks(); i++) {
                    Path part = chunkDir(uploadId).resolve(i + ".part");
                    long expected = Math.min(s.getChunkSize(), s.getFileSize() - (long) i * s.getChunkSize());
                    if (!Files.exists(part) || Files.size(part) != expected) {
                        throw new BizException(400, "分片 " + i + " 丢失，请重新上传");
                    }
                    Files.copy(part, w);
                }
            }
            if (s.getContentHash() != null) {
                try {
                    if (!s.getContentHash().equals(ContentFingerprint.compute(out))) throw new BizException(409, "文件内容摘要不匹配，请取消后重新上传");
                } catch (BizException e) { throw e; }
                catch (Exception e) { throw new BizException(500, "无法校验文件摘要"); }
            }
            return out;
        } catch (IOException | RuntimeException e) {
            s.setStatus(UploadSession.STATUS_FAILED);
            repo.save(s);
            if (e instanceof BizException business) throw business;
            throw new BizException(500, "合并分片失败：" + e.getMessage());
        }
    }

    public void abort(long ownerId, String uploadId) {
        withUploadLock(uploadId, () -> {
            UploadSession s = owned(ownerId, uploadId);
            if (UploadSession.STATUS_MERGING.equals(s.getStatus())) throw new BizException(409, "文件正在处理，请稍后重试");
            abortInternal(s);
            return null;
        });
    }

    /** 内部清理：定时任务也用它，不再校验归属。 */
    public void abortInternal(UploadSession s) {
        withUploadLock(s.getId(), () -> {
            UploadSession fresh = repo.findById(s.getId()).orElse(null);
            if (fresh == null) return null;
            deleteChunks(s.getId());
            Path merged = root.resolve("merged").resolve(s.getId() + ".bin");
            try { Files.deleteIfExists(merged); }
            catch (IOException e) { throw new BizException(500, "临时文件清理失败"); }
            if (Files.exists(chunkDir(s.getId()))) throw new BizException(500, "分片清理未完成");
            if (UploadSession.STATUS_DONE.equals(fresh.getStatus())) return null;
            fresh.setStatus(UploadSession.STATUS_EXPIRED);
            fresh.setUpdatedAt(Instant.now());
            repo.save(fresh);
            return null;
        });
    }

    public void finish(long ownerId, String id, boolean success) {
        withUploadLock(id, () -> {
            UploadSession s = sessionOf(ownerId, id);
            if (!UploadSession.STATUS_MERGING.equals(s.getStatus())) return null;
            s.setStatus(success ? UploadSession.STATUS_DONE : UploadSession.STATUS_FAILED);
            s.setUpdatedAt(Instant.now());
            repo.save(s);
            return null;
        });
    }

    public void saveResult(long ownerId, String id, java.util.Map<String, Object> result) {
        UploadSession s = sessionOf(ownerId, id);
        if (!UploadSession.STATUS_MERGING.equals(s.getStatus()) && !UploadSession.STATUS_DONE.equals(s.getStatus()))
            throw new BizException(409, "上传状态已变化");
        s.setResultJson(new tools.jackson.databind.ObjectMapper().writeValueAsString(result));
        s.setStatus(UploadSession.STATUS_DONE);
        s.setUpdatedAt(Instant.now());
        repo.save(s);
    }

    @SuppressWarnings("unchecked")
    public java.util.Map<String, Object> result(UploadSession session) {
        if (session.getResultJson() == null) return null;
        java.util.Map<String, Object> result = new tools.jackson.databind.ObjectMapper().readValue(session.getResultJson(), java.util.Map.class);
        if (result.get("attachmentId") instanceof Number n) result.put("attachmentId", n.longValue());
        if (result.get("charCount") instanceof Number n) result.put("charCount", n.longValue());
        if (result.get("pageCount") instanceof Number n) result.put("pageCount", n.intValue());
        return result;
    }

    public void deleteChunks(String uploadId) {
        Path dir = chunkDir(uploadId);
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 清理失败不阻断主流程，下轮定时任务会再试
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    public Path chunkDir(String uploadId) {
        return root.resolve(".chunks").resolve(uploadId);
    }

    public Path root() {
        return root;
    }

    private UploadSession sessionOf(long ownerId, String uploadId) {
        UploadSession s = repo.findById(uploadId)
            .orElseThrow(() -> new BizException(404, "上传会话不存在"));
        if (!s.getOwnerId().equals(ownerId)) {
            throw new BizException(403, "这个上传不属于当前账号");
        }
        return s;
    }

    public UploadSession owned(long ownerId, String uploadId) {
        UploadSession s = sessionOf(ownerId, uploadId);
        if (s.getExpiresAt().isBefore(Instant.now())) {
            throw new BizException(410, "上传已过期，请重新选择文件");
        }
        return s;
    }

    static String sanitize(String name) {
        String n = name == null ? "" : name;
        n = n.replaceAll("[\\\\/:*?\"<>|\\r\\n\\u0000]", "_").trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) {
            n = "文件";
        }
        return n.length() > 200 ? n.substring(0, 200) : n;
    }

    static Set<Integer> bitmap(String value) {
        Set<Integer> out = new TreeSet<>();
        if (value == null || value.isBlank()) {
            return out;
        }
        for (String part : value.split(",")) {
            try {
                out.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // 脏数据跳过，不让整条上传卡死
            }
        }
        return out;
    }

    static String join(Set<Integer> got) {
        StringBuilder sb = new StringBuilder();
        for (Integer i : got) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(i);
        }
        return sb.toString();
    }

    static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return (bytes / (1024L * 1024 * 1024)) + "GB";
        }
        if (bytes >= 1024L * 1024) {
            return (bytes / (1024L * 1024)) + "MB";
        }
        return bytes + " 字节";
    }
}
