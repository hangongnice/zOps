package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;

public interface TeamHandoffRepository extends JpaRepository<TeamHandoff, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from TeamHandoff h where h.teamId=:teamId and h.recipientId=:userId and h.status in ('PENDING','ACCEPTED') order by h.id")
    List<TeamHandoff> lockUnfinished(Long teamId, Long userId);

    List<TeamHandoff> findTop100ByTeamIdOrderByCreatedAtDesc(Long teamId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update TeamHandoff h set h.status = 'ACCEPTED', h.acceptedAt = :now where h.id = :id and h.recipientId = :recipient and h.status = 'PENDING'")
    int accept(@Param("id") Long id, @Param("recipient") Long recipient, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update TeamHandoff h set h.status = 'REVIEWED', h.reviewedAt = :now where h.id = :id and h.recipientId = :recipient and h.status = 'ACCEPTED'")
    int review(@Param("id") Long id, @Param("recipient") Long recipient, @Param("now") Instant now);
}
