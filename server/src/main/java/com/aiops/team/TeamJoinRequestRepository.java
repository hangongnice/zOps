package com.aiops.team;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface TeamJoinRequestRepository extends JpaRepository<TeamJoinRequest, Long> {
    List<TeamJoinRequest> findByUserIdAndStatusOrderByIdDesc(Long userId, String status);
    List<TeamJoinRequest> findByTeamIdAndStatusOrderByIdAsc(Long teamId, String status);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from TeamJoinRequest r where r.id = :id and r.teamId = :teamId")
    Optional<TeamJoinRequest> lockByIdAndTeamId(@Param("id") Long id, @Param("teamId") Long teamId);
}
