package com.aiops.repo;

import com.aiops.inspect.InspectionPolicy;
import com.aiops.inspect.InspectionRun;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Inspect 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class InspectRepositories {

    public interface InspectionPolicyRepo extends JpaRepository<InspectionPolicy, Long> {
        List<ResourceOwner> findOwnersByIdIn(List<Long> ids);

        @Modifying @Transactional
        @Query("update InspectionPolicy p set p.lastRunAt = :at where p.id = :id")
        int updateLastRun(@Param("id") Long id, @Param("at") Instant at);

        @Modifying @Transactional
        @Query("update InspectionPolicy p set p.lastRunAt = :at where p.id = :id and p.enabled = 1 "
            + "and (p.lastRunAt = :previous or (p.lastRunAt is null and :previous is null))")
        int claimScheduledRun(@Param("id") Long id, @Param("previous") Instant previous, @Param("at") Instant at);
        List<InspectionPolicy> findAllByOrderByIdAsc();

        List<InspectionPolicy> findByEnabled(Integer enabled);

        List<InspectionPolicy> findByCreatedByOrderByIdAsc(String createdBy);

        Optional<InspectionPolicy> findByCreatedByAndCreationKey(String createdBy, String creationKey);

        @Modifying
        @Query("update InspectionPolicy p set p.createdBy = :newName where p.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("newName") String newName);

        @Modifying
        @Query("update InspectionPolicy p set p.enabled = 0 where p.createdBy = :username")
        int disableByOwner(@Param("username") String username);
    }

    public interface InspectionRunRepo extends JpaRepository<InspectionRun, Long> {
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select r from InspectionRun r where r.id = :id")
        Optional<InspectionRun> lockForNotification(@Param("id") Long id);

        @Modifying @Transactional
        @Query("update InspectionRun r set r.status = 'FAILED', r.finishedAt = :now, "
            + "r.summary = '服务重启，巡检被中断，请重新运行' where r.status = 'RUNNING'")
        int failInterruptedRuns(@Param("now") Instant now);

        @Query("select distinct r.policyId from InspectionRun r where r.status = 'RUNNING'")
        List<Long> findRunningPolicyIds();

        @Modifying @Transactional
        @Query("update InspectionRun r set r.status = 'FAILED', r.finishedAt = :now, "
            + "r.summary = '巡检被中断，请重新运行' where r.status = 'RUNNING' and r.policyId = :policyId")
        int failInterruptedRunsForPolicy(@Param("policyId") Long policyId, @Param("now") Instant now);

        Optional<InspectionRun> findTopByPolicyIdAndHostIdAndStatusNotOrderByStartedAtDescIdDesc(
            Long policyId, Long hostId, String status);

        @Query("select r from InspectionRun r, InspectionPolicy p where p.id = r.policyId "
            + "and (:admin = true or p.createdBy = :owner) and r.status <> 'RUNNING' "
            + "and not exists (select newer.id from InspectionRun newer "
            + "where newer.policyId = r.policyId and newer.hostId = r.hostId and newer.status <> 'RUNNING' "
            + "and (newer.startedAt > r.startedAt or (newer.startedAt = r.startedAt and newer.id > r.id))) "
            + "order by r.startedAt desc, r.id desc")
        List<InspectionRun> latestByPolicyAndHost(@Param("owner") String owner, @Param("admin") boolean admin);

        @Query("select coalesce(max(r.id), 0) from InspectionRun r where r.policyId = :policyId")
        long lastRunId(@Param("policyId") Long policyId);

        List<InspectionRun> findTop30ByHostIdOrderByStartedAtDesc(Long hostId);

        List<InspectionRun> findTop30ByHostIdAndPolicyIdOrderByStartedAtDescIdDesc(Long hostId, Long policyId);

        List<InspectionRun> findTop30ByPolicyIdOrderByStartedAtDesc(Long policyId);

        List<InspectionRun> findTop100ByOrderByStartedAtDesc();

        /** An inspection result is visible only through a policy owned by this user. */
        @Query("select r from InspectionRun r, InspectionPolicy p "
            + "where p.id = r.policyId and p.createdBy = :owner "
            + "and (:hostId is null or r.hostId = :hostId) "
            + "and (:policyId is null or r.policyId = :policyId) "
            + "order by r.startedAt desc")
        List<InspectionRun> findVisibleRuns(@Param("owner") String owner,
            @Param("hostId") Long hostId, @Param("policyId") Long policyId, Pageable pageable);

    }
}
