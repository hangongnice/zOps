package com.aiops.upload;

import com.aiops.attachment.AttachmentRepo;
import java.nio.file.*;
import java.time.Instant;
import java.util.Comparator;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

/** 只删除明确无数据库引用且超过 48 小时的文件，不跟随符号链接。 */
@Component
public class OrphanFileCleanup {
    private final UploadService uploads;
    private final UploadSessionRepo sessions;
    private final AttachmentRepo attachments;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OrphanFileCleanup.class);
    public OrphanFileCleanup(UploadService uploads, UploadSessionRepo sessions, AttachmentRepo attachments) {
        this.uploads = uploads; this.sessions = sessions; this.attachments = attachments;
    }
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 120_000)
    public void clean() { sweep(".chunks"); sweep("merged"); sweep("attachments"); }
    private void sweep(String category) {
        Path parent = uploads.root().resolve(category);
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return;
        Instant threshold = Instant.now().minusSeconds(48 * 3600);
        try (var entries = Files.newDirectoryStream(parent)) {
            for (Path path : entries) {
                String name = path.getFileName().toString();
                String key = category.equals("merged") ? name.replaceFirst("\\.bin$", "") : name;
                boolean valid = category.equals("attachments") ? key.matches("[1-9][0-9]{0,17}")
                    : key.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
                if (!valid || Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant().isAfter(threshold)) continue;
                boolean referenced = category.equals("attachments") ? attachments.existsById(Long.parseLong(key)) : sessions.existsById(key);
                if (referenced) continue;
                try (var tree = Files.walk(path)) {
                    for (Path node : tree.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(node);
                }
            }
        } catch (Exception e) { log.warn("孤儿文件清理失败，类别 {}，下轮重试", category); }
    }
}
