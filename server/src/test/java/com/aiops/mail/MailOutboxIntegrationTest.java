package com.aiops.mail;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MailOutboxIntegrationTest {
    @Autowired MailOutboxRepo repo;
    @Autowired EntityManager em;

    @Test
    void reloadPreservesAttemptsAndOnlyDuePendingRecordsAreSelected() {
        Instant now = Instant.now();
        MailOutbox due = job("PENDING", now.minusSeconds(60)); due.attempts = 1;
        repo.saveAndFlush(due);
        repo.saveAndFlush(job("PENDING", now.plusSeconds(3600)));
        repo.saveAndFlush(job("SENT", now.minusSeconds(60)));
        repo.saveAndFlush(job("FAILED", now.minusSeconds(60)));
        Long id = due.id;
        em.clear();
        var found = repo.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc("PENDING", now);
        assertTrue(found.stream().anyMatch(j -> j.id.equals(id) && j.attempts == 1));
        assertTrue(found.stream().allMatch(j -> "PENDING".equals(j.status) && !j.nextAttemptAt.isAfter(now)));
    }

    private MailOutbox job(String state, Instant next) {
        var j = new MailOutbox(); j.userId = 123L; j.subjectEnc = "encrypted title";
        j.bodyEnc = "encrypted body"; j.status = state; j.nextAttemptAt = next; return j;
    }
}
