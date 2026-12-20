package com.aiops.repo;

import com.aiops.alert.AlertDiagnosis;
import com.aiops.alert.AlertRule;
import com.aiops.alert.OpsAlert;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 告警规则与告警记录的数据库访问接口。 */
public final class AlertRepositories {

    public interface AlertRuleRepo extends JpaRepository<AlertRule, Long> {
        @org.springframework.data.jpa.repository.Modifying
        @Query("update AlertRule r set r.createdBy = :newName where r.createdBy = :oldName "
            + "and r.scope in ('owned', 'owned_hosts')")
        int renamePersonalOwner(@Param("oldName") String oldName, @Param("newName") String newName);

        List<AlertRule> findAllByOrderByIdAsc();

        @Lock(LockModeType.PESSIMISTIC_READ)
        List<AlertRule> findByEnabledOrderByIdAsc(Integer enabled);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select r from AlertRule r where r.id = :id")
        Optional<AlertRule> lockById(@Param("id") Long id);
    }

    public interface AlertDiagnosisRepo extends JpaRepository<AlertDiagnosis, Long> {
        Optional<AlertDiagnosis> findByUserIdAndAlertId(Long userId, Long alertId);

        List<AlertDiagnosis> findByUserIdAndAlertIdIn(Long userId, List<Long> alertIds);

        @org.springframework.data.jpa.repository.Modifying
        @org.springframework.transaction.annotation.Transactional
        @Query("update AlertDiagnosis d set d.status = :failed, d.summary = :reason where d.status = :running")
        void markInterrupted(@Param("running") AlertDiagnosis.Status running,
                             @Param("failed") AlertDiagnosis.Status failed, @Param("reason") String reason);

        @Query("select d.id from AlertDiagnosis d where d.status = :status")
        List<Long> idsWithStatus(AlertDiagnosis.Status status);

        @org.springframework.data.jpa.repository.Modifying
        @org.springframework.transaction.annotation.Transactional
        @Query("update AlertDiagnosis d set d.status = :failed, d.summary = :reason where d.id = :id and d.status = :running")
        int markInterruptedById(Long id, AlertDiagnosis.Status running, AlertDiagnosis.Status failed, String reason);
    }

    public interface OpsAlertRepo extends JpaRepository<OpsAlert, Long> {
        List<OpsAlert> findByScopeTeamIdAndAlertScopeAndStatusNotOrderByLastAtDesc(
            Long teamId, String scope, String status);


        @org.springframework.data.jpa.repository.Modifying
        @Query("update OpsAlert a set a.status='resolved', a.resolvedAt=:now "
            + "where a.ruleId=:ruleId and a.status <> 'resolved'")
        int resolveForRule(@Param("ruleId") Long ruleId, @Param("now") Instant now);

        String PRIORITY = "coalesce(a.priority,case when a.level='critical' then 'P1' else 'P2' end)";
        String LEVEL_FILTER = "(:level is null or a.level=:level or " + PRIORITY + "=:level)";
        String OVERVIEW = "a.status in ('open','ack') order by " + PRIORITY + ", a.lastAt desc, a.id desc";
        String SCOPE_FILTER = "a.hostId = h.id and h.id in :hostIds and ("
            + "(a.alertScope is null and h.createdBy = :viewer) "
            + "or (a.alertScope in ('PERSONAL', 'OWNER') and a.scopeOwnerId = :userId) "
            + "or (a.alertScope = 'TEAM' and :teamMode = true and a.scopeTeamId = h.teamId)) ";

        @Query("select a from OpsAlert a, Host h where " + SCOPE_FILTER + "and " + OVERVIEW)
        List<OpsAlert> overviewVisible(@Param("hostIds") List<Long> hostIds, @Param("viewer") String viewer,
            @Param("userId") Long userId, @Param("teamMode") boolean teamMode, Pageable page);

        @Query("select a from OpsAlert a where " + OVERVIEW)
        List<OpsAlert> overviewGlobal(Pageable page);

        @Query("select a from OpsAlert a, Host h where " + SCOPE_FILTER
            + "and (:hostId is null or a.hostId = :hostId) "
            + "and (:status is null or a.status = :status) "
            + "and " + LEVEL_FILTER + " order by a.lastAt desc, a.id desc")
        List<OpsAlert> findScopedVisible(@Param("hostIds") List<Long> hostIds, @Param("viewer") String viewer,
            @Param("userId") Long userId, @Param("teamMode") boolean teamMode,
            @Param("hostId") Long hostId, @Param("status") String status, @Param("level") String level,
            Pageable pageable);

        @Query("select a from OpsAlert a where (:status is null or a.status = :status) "
            + "and " + LEVEL_FILTER + " order by a.lastAt desc, a.id desc")
        List<OpsAlert> findGlobalMatching(@Param("status") String status, @Param("level") String level, Pageable page);

        @Query("select count(a) from OpsAlert a where (:status is null or a.status = :status) "
            + "and " + LEVEL_FILTER + "")
        long countGlobalMatching(@Param("status") String status, @Param("level") String level);

        @Query("select count(a) from OpsAlert a, Host h where " + SCOPE_FILTER
            + "and (:status is null or a.status = :status) and " + LEVEL_FILTER + "")
        long countScopedMatching(@Param("hostIds") List<Long> hostIds, @Param("viewer") String viewer,
            @Param("userId") Long userId, @Param("teamMode") boolean teamMode,
            @Param("status") String status, @Param("level") String level);

        @Query("select count(a) from OpsAlert a, Host h where " + SCOPE_FILTER
            + "and a.status = :status and " + LEVEL_FILTER + " "
            + "and (:recentOnly = false or a.resolvedAt >= :since)")
        long countScopedVisible(@Param("hostIds") List<Long> hostIds, @Param("viewer") String viewer,
            @Param("userId") Long userId, @Param("teamMode") boolean teamMode,
            @Param("status") String status, @Param("level") String level,
            @Param("recentOnly") boolean recentOnly, @Param("since") Instant since);

        @Query("select a.hostId, count(a) from OpsAlert a, Host h where " + SCOPE_FILTER
            + "and a.status <> :resolved group by a.hostId")
        List<Object[]> countScopedOpenByHostIds(@Param("hostIds") List<Long> hostIds,
            @Param("viewer") String viewer, @Param("userId") Long userId,
            @Param("teamMode") boolean teamMode, @Param("resolved") String resolved);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select a from OpsAlert a where a.id = :id")
        Optional<OpsAlert> lockById(@Param("id") Long id);

        /** 同规则同主机仍未关闭的记录（合并累加的目标，含已确认但未恢复的）。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        Optional<OpsAlert> findFirstByRuleIdAndHostIdAndStatusNotOrderByIdDesc(Long ruleId, Long hostId,
                                                                              String status);

        long countByStatus(String status);

        /** 某台主机当前未恢复的告警数（监控总览用）。 */
        long countByHostIdAndStatusNot(Long hostId, String status);

        @Query("select count(a) from OpsAlert a where a.status=:status and " + LEVEL_FILTER)
        long countByStatusAndLevel(@Param("status") String status,@Param("level") String level);

        @Query("select count(a) from OpsAlert a where a.status = :status and a.resolvedAt >= :after")
        long countResolvedSince(@Param("status") String status, @Param("after") Instant after);

        @Query("select count(a) from OpsAlert a where a.status = :status and " + LEVEL_FILTER + " and a.resolvedAt >= :after")
        long countResolvedSinceByLevel(@Param("status") String status, @Param("level") String level,
                                       @Param("after") Instant after);

        /** 某台主机的告警（详情页用）。 */
        List<OpsAlert> findByHostIdOrderByLastAtDesc(Long hostId, Pageable pageable);
    }
}
