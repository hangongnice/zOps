package com.aiops.vm;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface TeamVmQuotaRequestRepository extends JpaRepository<TeamVmQuotaRequest, Long> {

    List<TeamVmQuotaRequest> findByTeamIdOrderByCreatedAtDesc(Long teamId);

    List<TeamVmQuotaRequest> findByTeamIdAndStatusOrderByCreatedAtDesc(Long teamId, String status);

    List<TeamVmQuotaRequest> findByTeamIdAndApplicantIdOrderByCreatedAtDesc(Long teamId, Long applicantId);

    long countByTeamIdAndStatus(Long teamId, String status);

    boolean existsByTeamIdAndApplicantIdAndStatus(Long teamId, Long applicantId, String status);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update TeamVmQuotaRequest r set r.status = 'EXPIRED', r.updatedAt = :now "
        + "where r.teamId = :teamId and r.status = 'PENDING' and r.expiresAt <= :now")
    int expireOverdue(@Param("teamId") Long teamId, @Param("now") Instant now);
}
