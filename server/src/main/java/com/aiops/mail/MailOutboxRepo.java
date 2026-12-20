package com.aiops.mail;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MailOutboxRepo extends JpaRepository<MailOutbox, Long> {
    List<MailOutbox> findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(String status, Instant now);
}
