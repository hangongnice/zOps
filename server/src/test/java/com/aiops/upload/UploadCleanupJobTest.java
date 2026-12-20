package com.aiops.upload;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "aiops.storage.upload-dir=target/test-cleanup")
class UploadCleanupJobTest {

    @Autowired UploadCleanupJob job;
    @Autowired UploadService uploads;
    @Autowired UploadSessionRepo repo;

    @BeforeEach
    void clean() throws Exception {
        repo.deleteAll();
        deleteTree(Paths.get("target/test-cleanup"));
    }

    @AfterEach
    void tidy() throws Exception {
        repo.deleteAll();
        deleteTree(Paths.get("target/test-cleanup"));
    }

    @Test
    void expired_upload_session_is_closed_and_chunks_removed() throws Exception {
        UploadSession s = uploads.init(1L, UploadSession.PURPOSE_ATTACHMENT,
            "a.txt", 5, null, null);
        Files.createDirectories(uploads.chunkDir(s.getId()));
        Files.writeString(uploads.chunkDir(s.getId()).resolve("0.part"), "01234");
        s.setExpiresAt(Instant.now().minusSeconds(60));
        repo.save(s);

        job.clean();

        UploadSession after = repo.findById(s.getId()).orElseThrow();
        assertEquals(UploadSession.STATUS_EXPIRED, after.getStatus());
        assertFalse(Files.exists(uploads.chunkDir(s.getId())));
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
