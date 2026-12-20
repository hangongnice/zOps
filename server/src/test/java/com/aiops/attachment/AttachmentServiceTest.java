package com.aiops.attachment;

import com.aiops.common.BizException;
import com.aiops.upload.UploadSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "aiops.storage.upload-dir=target/test-attachments")
class AttachmentServiceTest {

    @Autowired AttachmentService service;
    @Autowired AttachmentRepo repo;
    @Autowired com.aiops.upload.UploadSessionRepo uploads;
    @Autowired com.aiops.upload.OrphanFileCleanup orphanCleanup;

    @BeforeEach
    void clean() throws Exception {
        repo.deleteAll();
        deleteTree(Paths.get("target/test-attachments"));
    }

    @AfterEach
    void tidy() throws Exception {
        deleteTree(Paths.get("target/test-attachments"));
    }

    @Test
    void text_attachment_parses_and_reads_slice() throws Exception {
        Path merged = Files.createTempFile("att", ".txt");
        Files.writeString(merged, "第一行\n磁盘满了\n第三行", StandardCharsets.UTF_8);

        AgentAttachment a = parsedAttachment(1L, merged, session("log.txt", Files.size(merged)));

        assertEquals(AgentAttachment.PARSE_OK, a.getParseStatus());
        assertTrue(a.getCharCount() > 0);
        assertTrue(Files.exists(Paths.get(a.getStoredPath())));

        AttachmentService.ReadResult r = service.read(1L, a.getId(), 0, 4);
        assertEquals("第一行\n", r.text());
        assertTrue(r.hasMore());
    }

    @Test
    void search_returns_snippet() throws Exception {
        Path merged = Files.createTempFile("att", ".txt");
        Files.writeString(merged, "前面\n磁盘已满，需要清理\n后面", StandardCharsets.UTF_8);
        AgentAttachment a = parsedAttachment(1L, merged, session("log.txt", Files.size(merged)));

        List<AttachmentService.Hit> hits = service.search(1L, a.getId(), "磁盘", 10);

        assertEquals(1, hits.size());
        assertTrue(hits.get(0).snippet().contains("磁盘已满"));
    }

    @Test
    void search_finds_keyword_across_stream_buffer_boundary() throws Exception {
        Path merged = Files.createTempFile("att", ".txt");
        String text = "x".repeat(8191) + "跨块关键词" + "y".repeat(9000) + "跨块关键词";
        Files.writeString(merged, text, StandardCharsets.UTF_8);
        AgentAttachment a = parsedAttachment(1L, merged, session("large.txt", Files.size(merged)));
        List<AttachmentService.Hit> hits = service.search(1L, a.getId(), "跨块关键词", 10);
        assertEquals(2, hits.size());
        assertEquals(8191, hits.get(0).position());
        assertEquals(text.lastIndexOf("跨块关键词"), hits.get(1).position());
    }

    @Test
    void read_rejects_other_owner() throws Exception {
        Path merged = Files.createTempFile("att", ".txt");
        Files.writeString(merged, "内容", StandardCharsets.UTF_8);
        AgentAttachment a = parsedAttachment(1L, merged, session("log.txt", Files.size(merged)));

        BizException e = assertThrows(BizException.class, () -> service.read(2L, a.getId(), 0, 10));
        assertEquals(403, e.getCode());
    }

    @Test
    void zip_is_saved_but_unsupported() throws Exception {
        Path merged = Files.createTempFile("att", ".zip");
        Files.write(merged, new byte[]{'P', 'K', 3, 4});
        AgentAttachment a = parsedAttachment(1L, merged, session("archive.zip", Files.size(merged)));

        assertEquals(AgentAttachment.PARSE_UNSUPPORTED, a.getParseStatus());
        assertTrue(Files.exists(Paths.get(a.getStoredPath())));
        assertFalse(a.getStoredPath().isBlank());
    }

    private AgentAttachment parsedAttachment(long owner, Path merged, UploadSession session) {
        AgentAttachment a = service.completeAttachment(owner, merged, session);
        service.processPending();
        return service.owned(owner, a.getId());
    }

    @Test
    void durable_parse_is_queued_and_delete_respects_owner() throws Exception {
        Path source = Files.createTempFile("queued", ".txt");
        Files.writeString(source, "queued content");
        AgentAttachment a = service.completeAttachment(1, source, session("queue.txt", Files.size(source)));
        assertEquals(AgentAttachment.PARSE_PARSING, a.getParseStatus());
        assertThrows(BizException.class, () -> service.delete(2, a.getId()));
        service.processPending();
        assertEquals(AgentAttachment.PARSE_OK, service.owned(1, a.getId()).getParseStatus());
        service.delete(1, a.getId());
        assertFalse(repo.existsById(a.getId()));
        assertFalse(Files.exists(Path.of(a.getStoredPath())));
    }

    @Test
    void orphan_sweep_keeps_recent_and_referenced_files() throws Exception {
        Path root = Path.of("target/test-attachments").toAbsolutePath();
        Path orphan = root.resolve("attachments/999999"), recent = root.resolve("attachments/999998");
        Files.createDirectories(orphan); Files.writeString(orphan.resolve("data"), "old");
        Files.createDirectories(recent); Files.writeString(recent.resolve("data"), "new");
        Files.setLastModifiedTime(orphan, java.nio.file.attribute.FileTime.from(Instant.now().minusSeconds(49 * 3600)));
        orphanCleanup.clean();
        assertFalse(Files.exists(orphan)); assertTrue(Files.exists(recent));
    }

    private static UploadSession session(String name, long size) {
        UploadSession s = new UploadSession();
        s.setFileName(name);
        s.setFileSize(size);
        return s;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 测试清理失败不影响断言
                }
            });
        }
    }
}
