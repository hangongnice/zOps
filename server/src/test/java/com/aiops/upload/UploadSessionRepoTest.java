package com.aiops.upload;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class UploadSessionRepoTest {

    @Autowired
    UploadSessionRepo repo;

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    @Test
    void savesAndFindsExpiredSessions() {
        UploadSession s = new UploadSession();
        s.setId("11111111-1111-1111-1111-111111111111");
        s.setOwnerId(7L);
        s.setPurpose(UploadSession.PURPOSE_ATTACHMENT);
        s.setFileName("log.txt");
        s.setFileSize(1024);
        s.setChunkSize(8L * 1024 * 1024);
        s.setTotalChunks(1);
        s.setReceivedBitmap("");
        s.setStatus(UploadSession.STATUS_UPLOADING);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        s.setExpiresAt(Instant.now().plusSeconds(60));
        repo.save(s);

        assertEquals(1, repo.findByStatusAndExpiresAtBefore(
            UploadSession.STATUS_UPLOADING, Instant.now().plusSeconds(120)).size());
        assertTrue(repo.findById(s.getId()).isPresent());
    }
}
