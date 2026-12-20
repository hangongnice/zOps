package com.aiops.attachment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface AttachmentRepo extends JpaRepository<AgentAttachment, Long> {
    java.util.Optional<AgentAttachment> findByUploadId(String uploadId);
    List<AgentAttachment> findTop10ByParseStatusOrderByCreatedAtAscIdAsc(String status);
    org.springframework.data.domain.Page<AgentAttachment> findByOwnerIdOrderByCreatedAtDesc(Long ownerId, org.springframework.data.domain.Pageable pageable);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(a.size),0) from AgentAttachment a where a.ownerId=:ownerId")
    long totalSize(@org.springframework.data.repository.query.Param("ownerId") Long ownerId);
    List<AgentAttachment> findByOwnerIdAndIdIn(Long ownerId, Collection<Long> ids);

    List<AgentAttachment> findBySessionIdOrderByCreatedAtAsc(Long sessionId);

    List<AgentAttachment> findByOwnerIdOrderByCreatedAtDesc(Long ownerId);
}
