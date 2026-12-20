package com.aiops.repo;

import com.aiops.batch.BatchHostResult;
import com.aiops.batch.BatchTask;
import com.aiops.config.FullAutoAccessRequest;
import com.aiops.deploy.DeployGrant;
import com.aiops.schedule.ScheduledTask;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Task 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class TaskRepositories {

    public interface BatchTaskRepo extends JpaRepository<BatchTask, Long> {
        Page<BatchTask> findAllByOrderByIdDesc(Pageable pageable);

        /** 账号改名时迁移批量任务归属（created_by 存的是用户名）。 */
        @Modifying
        @Query("update BatchTask b set b.createdBy = :newName where b.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("newName") String newName);
    }

    public interface BatchHostResultRepo extends JpaRepository<BatchHostResult, Long> {
        @Modifying @Transactional
        @Query("update BatchHostResult r set r.runState='RUNNING',r.hostName=:name,r.hostAddr=:addr "
            + "where r.id=:id and r.runState='NOT_RUN'")
        int beginDispatch(@Param("id") Long id, @Param("name") String name, @Param("addr") String addr);
        @Modifying @Transactional
        @Query("update BatchHostResult r set r.runState='UNKNOWN',r.errorMessage='执行被中断，远端结果未知' "
            + "where r.batchId=:id and r.runState='RUNNING'")
        int interruptInFlight(@Param("id") Long id);
        List<BatchHostResult> findByBatchIdOrderByIdAsc(Long batchId);
    }

    public interface ScheduledTaskRepo extends JpaRepository<ScheduledTask, Long> {
        List<ResourceOwner> findOwnersByIdIn(List<Long> ids);

        @Modifying
        @Query("update ScheduledTask t set t.lastRunAt=:at,t.activeRunId=:runId,t.lastSuccess=null,t.lastResult='执行中' where t.id=:id "
            + "and t.activeRunId is null and (:automatic=false or t.enabled=1) and (t.lastRunAt=:previous or (t.lastRunAt is null and :previous is null))")
        int claimRun(@Param("id") Long id, @Param("runId") String runId, @Param("previous") Instant previous, @Param("at") Instant at,
                     @Param("automatic") boolean automatic);

        @Modifying
        @Query("update ScheduledTask t set t.activeRunId=null,t.lastSuccess=:success,t.lastResult=:result where t.id=:id and t.activeRunId=:runId")
        int finishClaimedRun(@Param("id") Long id, @Param("runId") String runId, @Param("success") Integer success,
                             @Param("result") String result);
        @Modifying @Transactional
        @Query("update ScheduledTask t set t.enabled = 0 where t.id = :id and t.hostId = :hostId")
        int disableMissingHost(@Param("id") Long id, @Param("hostId") Long hostId);
        List<ScheduledTask> findAllByOrderByIdAsc();
        List<ScheduledTask> findByCreatedByOrderByIdAsc(String username);

        List<ScheduledTask> findByEnabled(Integer enabled);

        /** 账号改名时迁移定时任务归属（created_by 存的是用户名）。 */
        @Modifying
        @Query("update ScheduledTask t set t.createdBy = :newName where t.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("newName") String newName);

        @Modifying
        @Query("update ScheduledTask t set t.enabled = 0 where t.createdBy = :username")
        int disableByOwner(@Param("username") String username);
    }

    public interface ScheduleRunRepo extends JpaRepository<com.aiops.schedule.ScheduleRun, String> {
        List<com.aiops.schedule.ScheduleRun> findTop50ByTaskIdInOrderByStartedAtDescIdDesc(List<Long> taskIds);
        List<com.aiops.schedule.ScheduleRun> findTop50ByTaskIdOrderByStartedAtDescIdDesc(Long id);
        List<com.aiops.schedule.ScheduleRun> findByStateAndStartedAtBefore(String state, Instant at);
        @Modifying @Query("update ScheduleRun r set r.state=:state,r.finishedAt=:at,r.result=:result where r.id=:key and r.state='RUNNING'")
        int finish(@Param("key") String key, @Param("state") String state, @Param("result") String result, @Param("at") Instant at);
        @Modifying @Query("delete from ScheduleRun r where r.finishedAt < :at")
        void deleteByFinishedAtBefore(@Param("at") Instant at);
    }

    public interface DeployGrantRepo extends JpaRepository<DeployGrant, Long> {
        List<DeployGrant> findByStatusOrderByRequestedAtDesc(String status);

        List<DeployGrant> findByUserIdOrderByRequestedAtDesc(Long userId);

        List<DeployGrant> findByUserIdAndStatus(Long userId, String status);
    }

    public interface FullAutoAccessRequestRepo extends JpaRepository<FullAutoAccessRequest, Long> {
        List<FullAutoAccessRequest> findAllByOrderByCreatedAtDesc();

        List<FullAutoAccessRequest> findByStatusOrderByCreatedAtDesc(String status);

        List<FullAutoAccessRequest> findByUserIdOrderByCreatedAtDesc(Long userId);

        List<FullAutoAccessRequest> findByUserIdAndStatus(Long userId, String status);

        long countByStatus(String status);
    }
}
