package com.aiops.upload;

import com.aiops.common.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "aiops.storage.upload-dir=target/test-uploads")
class UploadServiceTest {

    @Autowired UploadService service;
    @Autowired UploadSessionRepo repo;
    @Autowired UploadProperties props;

    @BeforeEach
    void clean() throws Exception {
        repo.deleteAll();
        deleteTree(Paths.get("target/test-uploads"));
        props.setChunkSize(5);
    }

    @AfterEach
    void restore() throws Exception {
        props.setChunkSize(8L * 1024 * 1024);
        deleteTree(Paths.get("target/test-uploads"));
    }

    @Test
    void all_chunks_then_complete_merges_in_order() throws Exception {
        UploadSession s = service.init(1L, UploadSession.PURPOSE_ATTACHMENT,
            "a.txt", 10, null, null);
        assertEquals(2, s.getTotalChunks());

        service.putChunk(1L, s.getId(), 1,
            new ByteArrayInputStream("56789".getBytes(StandardCharsets.UTF_8)), 5);
        service.putChunk(1L, s.getId(), 0,
            new ByteArrayInputStream("01234".getBytes(StandardCharsets.UTF_8)), 5);

        Path out = service.complete(1L, s.getId());
        assertEquals("0123456789", Files.readString(out, StandardCharsets.UTF_8));
    }

    @Test
    void put_chunk_rejects_other_owner() {
        UploadSession s = service.init(1L, UploadSession.PURPOSE_ATTACHMENT,
            "a.txt", 10, null, null);

        BizException e = assertThrows(BizException.class, () ->
            service.putChunk(2L, s.getId(), 0,
                new ByteArrayInputStream("01234".getBytes(StandardCharsets.UTF_8)), 5));
        assertEquals(403, e.getCode());
    }

    @Test
    void complete_rejects_missing_chunk() {
        UploadSession s = service.init(1L, UploadSession.PURPOSE_ATTACHMENT,
            "a.txt", 10, null, null);
        service.putChunk(1L, s.getId(), 0,
            new ByteArrayInputStream("01234".getBytes(StandardCharsets.UTF_8)), 5);

        BizException e = assertThrows(BizException.class, () -> service.complete(1L, s.getId()));
        assertEquals(400, e.getCode());
    }

    @Test
    void put_chunk_rejects_wrong_size() {
        UploadSession s = service.init(1L, UploadSession.PURPOSE_ATTACHMENT,
            "a.txt", 10, null, null);

        BizException e = assertThrows(BizException.class, () ->
            service.putChunk(1L, s.getId(), 0,
                new ByteArrayInputStream("0123".getBytes(StandardCharsets.UTF_8)), 4));
        assertEquals(400, e.getCode());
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

    @Test
    void rejects_unknown_purpose_and_duplicate_chunk_with_different_content() {
        assertThrows(BizException.class, () -> service.init(1, "OTHER", "x", 5, null, null));
        UploadSession s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null);
        service.putChunk(1, s.getId(), 0, new ByteArrayInputStream("12345".getBytes()), 5);
        assertThrows(BizException.class, () -> service.putChunk(1, s.getId(), 0, new ByteArrayInputStream("abcde".getBytes()), 5));
    }

    @Test
    void actual_short_chunk_is_not_recorded() {
        UploadSession s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null);
        assertThrows(BizException.class, () -> service.putChunk(1, s.getId(), 0, new ByteArrayInputStream(new byte[2]), 5));
        assertEquals(java.util.List.of(), service.received(1, s.getId()));
    }

    @Test
    void concurrent_complete_only_one_can_merge() throws Exception {
        UploadSession s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null);
        service.putChunk(1, s.getId(), 0, new ByteArrayInputStream("12345".getBytes()), 5);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                start.await();
                try { service.complete(1, s.getId()); return true; }
                catch (BizException e) { assertEquals(409, e.getCode()); return false; }
            };
            var first = executor.submit(attempt);
            var second = executor.submit(attempt);
            start.countDown();
            assertEquals(1, (first.get() ? 1 : 0) + (second.get() ? 1 : 0));
        }
    }

    @Test
    void cleanup_removes_failed_merge_and_session() throws Exception {
        UploadSession s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null);
        service.putChunk(1, s.getId(), 0, new ByteArrayInputStream("12345".getBytes()), 5);
        Path merged = service.complete(1, s.getId());
        service.finish(1, s.getId(), false);
        service.abortInternal(s);
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(merged));
        assertEquals(UploadSession.STATUS_EXPIRED, repo.findById(s.getId()).orElseThrow().getStatus());
    }

    @Test
    void verifies_content_fingerprint_before_delivery() throws Exception {
        Path expected = Files.createTempFile("fingerprint", ".txt");
        try {
            Files.writeString(expected, "12345");
            String hash = ContentFingerprint.compute(expected);
            UploadSession s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null, hash);
            service.putChunk(1, s.getId(), 0, new ByteArrayInputStream("abcde".getBytes()), 5);
            assertThrows(BizException.class, () -> service.complete(1, s.getId()));
            assertEquals(UploadSession.STATUS_FAILED, repo.findById(s.getId()).orElseThrow().getStatus());
        } finally { Files.deleteIfExists(expected); }
    }

    @Test
    void owner_quota_includes_active_reservations() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "ownerQuotaBytes", 10L);
        try {
            service.init(1, UploadSession.PURPOSE_ATTACHMENT, "first", 6, null, null);
            BizException error = assertThrows(BizException.class, () -> service.init(1, UploadSession.PURPOSE_ATTACHMENT, "second", 5, null, null));
            assertEquals(413, error.getCode());
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(service, "ownerQuotaBytes", 10L * 1024 * 1024 * 1024); }
    }

    @Test void expiryDoesNotPreventOwnerFinishingOrUndoSuccess() throws Exception {
        var s = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 5, null, null);
        service.putChunk(1,s.getId(),0,new ByteArrayInputStream("12345".getBytes()),5);
        service.complete(1,s.getId());
        var active = repo.findById(s.getId()).orElseThrow();
        active.setExpiresAt(java.time.Instant.now().minusSeconds(5));
        repo.save(active);
        assertThrows(BizException.class, () -> service.finish(2,s.getId(),false));
        service.finish(1,s.getId(),true);
        service.finish(1,s.getId(),false);
        service.abortInternal(s);
        assertEquals(UploadSession.STATUS_DONE,repo.findById(s.getId()).orElseThrow().getStatus());
    }


    @Test void parallelChunksPreserveFingerprintAndOrder() throws Exception {
        Path expected = Files.createTempFile("fingerprint", ".txt");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            Files.writeString(expected, "0123456789abcdefghij");
            String hash = ContentFingerprint.compute(expected);
            var session = service.init(1, UploadSession.PURPOSE_ATTACHMENT, "x", 20, null, null, hash);
            var bytes = Files.readAllBytes(expected);
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i : java.util.List.of(3,1,0,2)) {
                jobs.add(pool.submit(() -> service.putChunk(1, session.getId(), i,
                    new ByteArrayInputStream(bytes, i*5, 5), 5)));
            }
            for (var job : jobs) job.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(4, service.received(1,session.getId()).size());
            var out = service.complete(1,session.getId());
            assertEquals(-1, Files.mismatch(expected, out));
            assertEquals(hash, ContentFingerprint.compute(out));
        } finally { Files.deleteIfExists(expected); }
    }

}
