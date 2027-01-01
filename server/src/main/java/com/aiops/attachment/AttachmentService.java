package com.aiops.attachment;

import com.aiops.common.BizException;
import com.aiops.upload.UploadSession;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** 对话附件：原文件落盘、解析入库、按需读取与检索。 */
@Service
public class AttachmentService {
    /** 超过这个大小的文档不解析：解析耗时和内存都不可控，原文件仍然保存。 */
    static final long MAX_PARSE_BYTES = 100L * 1024 * 1024;
    static final int MAX_READ_CHARS = 12000;

    private final AttachmentRepo repo;
    private final DocumentParser parser;
    private final Path root;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Instant startedAt = Instant.now();
    private final Object[] locks = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    public AttachmentService(AttachmentRepo repo, DocumentParser parser,
                             @Value("${aiops.storage.upload-dir:uploads}") String uploadDir) {
        this.repo = repo;
        this.parser = parser;
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    public AgentAttachment completeAttachment(long ownerId, Path merged, UploadSession session) {
        AgentAttachment existing = byUpload(ownerId, session.getId());
        if (existing != null) return existing;
        AgentAttachment a = new AgentAttachment();
        a.setOwnerId(ownerId);
        a.setUploadId(session.getId());
        a.setFileName(session.getFileName());
        a.setContentType(contentType(session.getFileName()));
        a.setSize(session.getFileSize());
        a.setCharCount(0);
        a.setPageCount(0);
        a.setParseStatus(AgentAttachment.PARSE_STAGING);
        // 先占位再保存：id 是自增的，路径要等拿到 id 才能确定；列本身不允许 NULL
        a.setStoredPath("");
        a.setCreatedAt(Instant.now());
        a = repo.save(a);

        Path dir = root.resolve("attachments").resolve(String.valueOf(a.getId()));
        try {
            Files.createDirectories(dir.resolve("original"));
            Path stored = dir.resolve("original").resolve(session.getFileName());
            Files.move(merged, stored, StandardCopyOption.REPLACE_EXISTING);
            a.setStoredPath(stored.toString());
            a.setSha256(sha256(stored));

            if (session.getFileSize() > MAX_PARSE_BYTES) {
                a.setParseStatus(AgentAttachment.PARSE_UNSUPPORTED);
            } else {
                a.setParseStatus(AgentAttachment.PARSE_PARSING);
            }
        } catch (IOException | com.aiops.common.BizException e) {
            a.setParseStatus(AgentAttachment.PARSE_FAILED);
        }
        return repo.save(a);
    }

    public AgentAttachment byUpload(long ownerId, String uploadId) {
        if (uploadId == null) return null;
        AgentAttachment a = repo.findByUploadId(uploadId).orElse(null);
        if (a != null && !a.getOwnerId().equals(ownerId)) throw new BizException(403, "附件不属于当前账号");
        return a;
    }

    /** PARSING 是持久化待办，重启后从原文件恢复；数据库事务不覆盖耗时解析。 */
    public void processPending() {
        for (AgentAttachment candidate : repo.findTop10ByParseStatusOrderByCreatedAtAscIdAsc(AgentAttachment.PARSE_PARSING)) {
            synchronized (locks[Math.floorMod(candidate.getId().hashCode(), locks.length)]) {
                AgentAttachment a = repo.findById(candidate.getId()).orElse(null);
                if (a == null || !AgentAttachment.PARSE_PARSING.equals(a.getParseStatus())) continue;
                try {
                    Path stored = originalPath(a);
                    ParsedDocument parsed = parser.parse(stored, a.getFileName());
                    // 停机或中断不算文档失败，保留 PARSING 供下一轮恢复。
                    if (parser.isStopping()) return;
                    Path dir = stored.getParent().getParent();
                    if (AgentAttachment.PARSE_OK.equals(parsed.status())) {
                        Path extracted = dir.resolve("extracted.txt"), pages = dir.resolve("pages.json");
                        Files.writeString(extracted, parsed.text(), StandardCharsets.UTF_8);
                        mapper.writeValue(pages.toFile(), parsed.pages());
                        a.setExtractedPath(extracted.toString());
                        a.setPageIndexPath(pages.toString());
                        a.setCharCount(parsed.text().length());
                        a.setPageCount(parsed.pages().size());
                    }
                    a.setParseStatus(parsed.status());
                } catch (Exception e) { a.setParseStatus(AgentAttachment.PARSE_FAILED); }
                repo.save(a);
            }
        }
    }

    public void recoverStaged() {
        for (var a : repo.findTop10ByParseStatusOrderByCreatedAtAscIdAsc(AgentAttachment.PARSE_STAGING)) {
            if (!a.getCreatedAt().isBefore(startedAt)) continue;
            try {
                Path expected = root.resolve("attachments").resolve(a.getId().toString()).resolve("original").resolve(a.getFileName());
                if (!Files.exists(expected) && a.getUploadId() != null) {
                    Path merged = root.resolve("merged").resolve(a.getUploadId() + ".bin");
                    if (Files.isRegularFile(merged, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        Files.createDirectories(expected.getParent());
                        Files.move(merged, expected);
                    }
                }
                originalPath(a);
                a.setParseStatus(a.getSize() > MAX_PARSE_BYTES ? AgentAttachment.PARSE_UNSUPPORTED : AgentAttachment.PARSE_PARSING);
            } catch (BizException | IOException e) { a.setParseStatus(AgentAttachment.PARSE_FAILED); }
            repo.save(a);
        }
    }

    private Path originalPath(AgentAttachment a) {
        if (a.getStoredPath() == null || a.getStoredPath().isBlank()) {
            Path recovered = root.resolve("attachments").resolve(a.getId().toString()).resolve("original").resolve(a.getFileName()).normalize();
            if (!Files.isRegularFile(recovered, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new BizException(404, "附件原文件不存在");
            a.setStoredPath(recovered.toString());
        }
        Path path = Path.of(a.getStoredPath()).toAbsolutePath().normalize();
        if (!path.startsWith(root.resolve("attachments").resolve(a.getId().toString())) || !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new BizException(404, "附件原文件不存在");
        }
        return path;
    }

    public void retry(long ownerId, long id) {
        synchronized (locks[Math.floorMod(Long.hashCode(id), locks.length)]) {
            AgentAttachment a = owned(ownerId, id);
            if (!AgentAttachment.PARSE_FAILED.equals(a.getParseStatus())) throw new BizException(409, "只有解析失败的附件可以重试");
            originalPath(a);
            if (a.getSize() > MAX_PARSE_BYTES) throw new BizException(400, "文件超过解析大小限制");
            a.setParseStatus(AgentAttachment.PARSE_PARSING);
            repo.save(a);
        }
    }

    public void delete(long ownerId, long id) {
        synchronized (locks[Math.floorMod(Long.hashCode(id), locks.length)]) {
            owned(ownerId, id);
            Path dir = root.resolve("attachments").resolve(Long.toString(id));
            try {
                if (Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    try (var paths = Files.walk(dir)) {
                        for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                    }
                }
                repo.deleteById(id);
            } catch (IOException e) { throw new BizException(500, "删除附件失败，请稍后重试"); }
        }
    }

    public org.springframework.data.domain.Page<AgentAttachment> list(long ownerId, int page) {
        return repo.findByOwnerIdOrderByCreatedAtDesc(ownerId, org.springframework.data.domain.PageRequest.of(Math.max(0, page), 20));
    }

    public long usedBytes(long ownerId) { return repo.totalSize(ownerId); }

    public List<AgentAttachment> listOwned(long ownerId, Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return repo.findByOwnerIdAndIdIn(ownerId, ids);
    }

    /**
     * 把附件绑定到会话：附件工具按 sessionId 限定可见范围。
     * 已经绑定其他会话的附件不重新绑定，但本人仍可读取（属于同一账号）。
     */
    public List<AgentAttachment> bindToSession(long ownerId, Collection<Long> ids, long sessionId) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> unique = ids.stream().distinct().toList();
        List<AgentAttachment> list = listOwned(ownerId, unique);
        if (list.size() != unique.size()) {
            throw new BizException(403, "附件不存在或不属于当前账号");
        }
        for (AgentAttachment a : list) {
            if (a.getSessionId() == null) {
                a.setSessionId(sessionId);
                repo.save(a);
            }
        }
        return list;
    }

    public AgentAttachment owned(long ownerId, long attachmentId) {
        AgentAttachment a = repo.findById(attachmentId)
            .orElseThrow(() -> new BizException(404, "附件不存在"));
        if (!a.getOwnerId().equals(ownerId)) {
            throw new BizException(403, "这个附件不属于当前账号");
        }
        return a;
    }

    private AgentAttachment readable(long ownerId, long attachmentId) {
        AgentAttachment a = owned(ownerId, attachmentId);
        if (!AgentAttachment.PARSE_OK.equals(a.getParseStatus()) || a.getExtractedPath() == null) {
            throw new BizException(400, parseHint(a.getParseStatus()));
        }
        return a;
    }

    public ReadResult read(long ownerId, long attachmentId, int offset, int limit) {
        AgentAttachment a = readable(ownerId, attachmentId);
        int total = Math.toIntExact(a.getCharCount());
        int start = Math.max(0, Math.min(offset, total));
        try (var reader = Files.newBufferedReader(Paths.get(a.getExtractedPath()), StandardCharsets.UTF_8)) {
            // 直接定位到低代理项时，连同前一单元返回，并报告实际起点。
            char previous = 0;
            if (start > 0 && start < total) {
                if (reader.skip(start - 1) != start - 1) throw new java.io.EOFException();
                previous = (char) reader.read();
            }
            boolean rewind = Character.isHighSurrogate(previous);
            if (rewind) start--;
            int size = Math.min(total - start, Math.min(limit <= 0 ? 4000 : limit, MAX_READ_CHARS));
            char[] buffer = new char[Math.max(2, size)];
            int count = 0, n;
            if (rewind) buffer[count++] = previous;
            while (count < size && (n = reader.read(buffer, count, size - count)) != -1) count += n;
            if (count != size) throw new java.io.EOFException();
            if (size > 0 && Character.isHighSurrogate(buffer[size - 1])) {
                if (size > 1) size--;
                else {
                    // limit=1 时仅为完整返回首个字符允许占两个 UTF-16 单元。
                    buffer[1] = (char) reader.read();
                    if (start + 1 >= total || !Character.isLowSurrogate(buffer[1])) throw new java.io.EOFException();
                    size = 2;
                }
            }
            int end = start + size;
            return new ReadResult(a.getFileName(), new String(buffer, 0, size), start, end, total, end < total, a.getPageCount());
        } catch (IOException e) { throw new BizException(500, "读取解析结果失败"); }
    }

    public List<Hit> search(long ownerId, long attachmentId, String keyword, int maxHits) {
        AgentAttachment a = readable(ownerId, attachmentId);
        String needle = keyword == null ? "" : keyword.trim();
        if (needle.isEmpty()) {
            throw new BizException(400, "请输入要检索的关键词");
        }
        if (needle.length() > 1000) throw new BizException(400, "检索关键词不能超过1000字符");
        int limit = Math.max(1, Math.min(maxHits <= 0 ? 10 : maxHits, 30));
        List<Hit> hits = new ArrayList<>();
        try (var reader = Files.newBufferedReader(Paths.get(a.getExtractedPath()), StandardCharsets.UTF_8)) {
            StringBuilder window = new StringBuilder();
            char[] buffer = new char[8192];
            int base = 0, from = 0;
            while (true) {
                int n = reader.read(buffer);
                if (n != -1) window.append(buffer, 0, n);
                int boundary = n == -1 ? window.length() : window.length() - needle.length() - 120;
                int at;
                while ((at = window.indexOf(needle, from)) >= 0 && at < boundary) {
                    int left = Math.max(0, at - 120);
                    int right = Math.min(window.length(), at + needle.length() + 120);
                    if (Character.isLowSurrogate(window.charAt(left))) left++;
                    if (Character.isHighSurrogate(window.charAt(right - 1))) right--;
                    hits.add(new Hit(base + at, window.substring(left, right).replace('\n', ' ')));
                    if (hits.size() == limit) return hits;
                    from = at + needle.length();
                }
                if (n == -1) return hits;
                from = Math.max(from, boundary);
                int discard = Math.max(0, from - 120);
                window.delete(0, discard);
                base += discard;
                from -= discard;
            }
        } catch (IOException e) { throw new BizException(500, "读取解析结果失败"); }
    }

    public static String parseHint(String status) {
        return switch (status == null ? "" : status) {
            case AgentAttachment.PARSE_UNSUPPORTED ->
                "这个文件无法解析成文字（压缩包、音视频、扫描版 PDF 或二进制格式），AI 读不了内容，但文件已保存";
            case AgentAttachment.PARSE_FAILED -> "文件解析失败，AI 读不了内容，但文件已保存";
            case AgentAttachment.PARSE_PARSING -> "文件还在解析中，请稍后再试";
            case AgentAttachment.PARSE_STAGING -> "文件正在恢复，请稍后再试";
            default -> "文件还没有可读取的文字内容";
        };
    }

    public record ReadResult(String fileName, String text, int start, int end,
                             int totalChars, boolean hasMore, int pageCount) {}

    public record Hit(int position, String snippet) {}

    static String contentType(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".doc")) return "application/msword";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (n.endsWith(".xls")) return "application/vnd.ms-excel";
        if (n.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (n.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".xml")) return "application/xml";
        if (n.endsWith(".csv")) return "text/csv";
        if (DocumentParser.isTextExt(n)) return "text/plain";
        return "application/octet-stream";
    }

    private static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }
}
