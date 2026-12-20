package com.aiops.team;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 团队审批 AI 审阅与暂停反馈记录仓储。 */
public interface TeamApprovalAiReviewRepository extends JpaRepository<TeamApprovalAiReview, Long> {

    List<TeamApprovalAiReview> findByTeamIdOrderByCreatedAtDesc(Long teamId, Pageable pageable);

    List<TeamApprovalAiReview> findByTeamIdAndTargetTypeAndTargetIdInOrderByCreatedAtDesc(
        Long teamId, String targetType, Collection<Long> targetIds);

    Optional<TeamApprovalAiReview> findTopByTargetTypeAndTargetIdOrderByCreatedAtDesc(
        String targetType, Long targetId);
}
