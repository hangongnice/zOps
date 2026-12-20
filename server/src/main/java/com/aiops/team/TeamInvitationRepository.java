package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;

/**
 * 团队邀请数据访问接口（企业版）。
 */
public interface TeamInvitationRepository extends JpaRepository<TeamInvitation, Long> {

    List<TeamInvitation> findByInviteeIdAndStatusOrderByCreatedAtDesc(Long inviteeId, String status);

    List<TeamInvitation> findByTeamIdAndStatusOrderByCreatedAtDesc(Long teamId, String status);

    @Query("select ti.teamId from TeamInvitation ti where ti.id = :id and ti.inviteeId = :inviteeId")
    Optional<Long> findTeamIdForInvitee(@Param("id") Long id, @Param("inviteeId") Long inviteeId);

    @Query("select ti.teamId from TeamInvitation ti where ti.id = :id")
    Optional<Long> findTeamId(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select ti from TeamInvitation ti where ti.id = :id and ti.inviteeId = :inviteeId")
    Optional<TeamInvitation> lockForInvitee(@Param("id") Long id, @Param("inviteeId") Long inviteeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select ti from TeamInvitation ti where ti.id = :id")
    Optional<TeamInvitation> lockById(@Param("id") Long id);

    Optional<TeamInvitation> findByIdAndTeamId(Long id, Long teamId);

    boolean existsByTeamIdAndInviteeIdAndStatus(Long teamId, Long inviteeId, String status);

    List<TeamInvitation> findByTeamIdOrderByCreatedAtDesc(Long teamId);

    @Modifying(flushAutomatically = true)
    @Query("update TeamInvitation ti set ti.status = 'CANCELED', ti.respondedAt = :now "
        + "where ti.teamId = :teamId and ti.status = 'PENDING'")
    int cancelPendingByTeamId(@Param("teamId") Long teamId, @Param("now") java.time.Instant now);

    @Modifying
    @Transactional
    @Query("delete from TeamInvitation ti where ti.teamId = :teamId")
    int deleteByTeamId(@Param("teamId") Long teamId);
}
