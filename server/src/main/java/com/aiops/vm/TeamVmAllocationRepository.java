package com.aiops.vm;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TeamVmAllocationRepository extends JpaRepository<TeamVmAllocation, Long> {

    Optional<TeamVmAllocation> findByHostIdAndVmName(Long hostId, String vmName);

    List<TeamVmAllocation> findByHostId(Long hostId);

    List<TeamVmAllocation> findByTeamIdOrderByHostIdAscVmNameAsc(Long teamId);

    List<TeamVmAllocation> findByTeamIdAndOwnerUserId(Long teamId, Long ownerUserId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TeamVmAllocation a where a.state = 'RESERVING' and a.updatedAt < :cutoff")
    int deleteExpiredReservations(@Param("cutoff") Instant cutoff);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TeamVmAllocation a where a.hostId = :hostId and a.state = 'ACTIVE' and a.vmName not in :names")
    int deleteMissingOnHost(@Param("hostId") Long hostId, @Param("names") Collection<String> names);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TeamVmAllocation a where a.hostId = :hostId and a.state = 'ACTIVE'")
    int deleteAllActiveOnHost(@Param("hostId") Long hostId);
}
