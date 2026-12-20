package com.aiops.vm;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TeamVmQuotaRepository extends JpaRepository<TeamVmQuota, Long> {

    Optional<TeamVmQuota> findByTeamIdAndUserId(Long teamId, Long userId);

    List<TeamVmQuota> findByTeamId(Long teamId);
}
