package com.aiops.upload;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface UploadSessionRepo extends JpaRepository<UploadSession, String> {
    org.springframework.data.domain.Page<UploadSession> findByStatusNotInAndExpiresAtBefore(
        List<String> status, Instant before, org.springframework.data.domain.Pageable pageable);
    @org.springframework.transaction.annotation.Transactional
    long deleteByStatusAndExpiresAtBefore(String status, Instant before);
    List<UploadSession> findByStatusIn(List<String> statuses);
    List<UploadSession> findByStatusAndExpiresAtBefore(String status, Instant before);
}
