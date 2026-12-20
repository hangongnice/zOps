package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 团队审批 AI 自动审批策略仓储。 */
public interface TeamApprovalAiPolicyRepository extends JpaRepository<TeamApprovalAiPolicy, Long> {

    Optional<TeamApprovalAiPolicy> findByTeamId(Long teamId);

    List<TeamApprovalAiPolicy> findByEnabledTrue();

    @Transactional @Modifying
    @Query("update TeamApprovalAiPolicy p set p.lastRunAt = :ranAt, p.lastRunSummary = :summary where p.id = :id and p.revision = :revision")
    int finishScan(long id, long revision, Instant ranAt, String summary);

    @Transactional @Modifying
    @Query("update TeamApprovalAiPolicy p set p.totalAutoApproved = p.totalAutoApproved + :approved, p.totalEscalated = p.totalEscalated + :escalated where p.id = :id")
    int countResults(long id, int approved, int escalated);

    @Transactional @Modifying
    @Query("update TeamApprovalAiPolicy p set p.enabled = false, p.revision = p.revision + 1, p.lastRunAt = :ranAt, p.lastRunSummary = :summary where p.id = :id and p.revision = :revision")
    int disableDissolved(long id, long revision, Instant ranAt, String summary);
}
