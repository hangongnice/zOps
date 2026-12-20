package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** 团队审批数据访问。 */
public interface TeamApprovalRepository extends JpaRepository<TeamApproval, Long> {

    List<TeamApproval> findByTeamIdOrderByCreatedAtDesc(Long teamId);

    List<TeamApproval> findByTeamIdAndStatusOrderByCreatedAtDesc(Long teamId, String status);

    List<TeamApproval> findByStatusOrderByCreatedAtDesc(String status);

    List<TeamApproval> findByApplicantIdOrderByCreatedAtDesc(Long applicantId);

    long countByTeamIdAndStatus(Long teamId, String status);

    long countByTeamIdAndStatusIn(Long teamId, List<String> statuses);
    List<TeamApproval> findByTeamIdAndStatusInOrderByCreatedAtDesc(Long teamId, List<String> statuses);

    /**
     * 原子占用一条待审批记录：只有仍是 PENDING 且未过期的记录能被改成 EXECUTING。
     * 并发审批时只有一个调用方拿到 1，其余拿到 0，据此避免同一条命令被执行两次。
     */
    String CLAIM = "update TeamApproval a set a.status = 'EXECUTING', a.reviewerId = :reviewerId, "
        + "a.reviewerName = :reviewerName, a.reviewNote = :note, a.reviewedAt = :now, a.updatedAt = :now "
        + "where a.id = :id and a.status = 'PENDING' "
        + "and (a.expiresAt is null or a.expiresAt > :now)";

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(CLAIM)
    int claimPending(@Param("id") Long id,
                     @Param("reviewerId") Long reviewerId,
                     @Param("reviewerName") String reviewerName,
                     @Param("note") String note,
                     @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(CLAIM + " and (exists (select p.id from TeamApprovalAiPolicy p where p.teamId = a.teamId and p.revision = :revision)"
        + " or (:revision = 0 and not exists (select p.id from TeamApprovalAiPolicy p where p.teamId = a.teamId)))")
    int claimPendingAtRevision(@Param("id") Long id,
                     @Param("reviewerId") Long reviewerId,
                     @Param("reviewerName") String reviewerName,
                     @Param("note") String note,
                     @Param("now") Instant now, @Param("revision") long revision);

    /**
     * 把一条待审批记录直接推到某个终态（驳回 / 取消 / 过期）。
     * 条件里带 status = 'PENDING'，因此已被占成 EXECUTING 的记录不会被改回去。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("update TeamApproval a set a.status = :status, a.updatedAt = :now "
        + "where a.id = :id and a.status = 'PENDING'")
    int changePending(@Param("id") Long id,
                      @Param("status") String status,
                      @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("update TeamApproval a set a.status='REJECTED', a.reviewerId=:reviewerId, a.reviewerName=:reviewer, "
        + "a.reviewedAt=:now, a.reviewNote=:note, a.updatedAt=:now where a.id=:id and a.status='PENDING' "
        + "and (a.expiresAt is null or a.expiresAt>:now)")
    int rejectPending(Long id, Long reviewerId, String reviewer, String note, Instant now);

    /** 批量把团队内已过期的待审批记录置为 EXPIRED，返回处理条数。 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("update TeamApproval a set a.status = 'EXPIRED', a.updatedAt = :now "
        + "where a.teamId = :teamId and a.status = 'PENDING' and a.expiresAt <= :now")
    int expireOverdue(@Param("teamId") Long teamId, @Param("now") Instant now);

    /**
     * 把停在 EXECUTING 的记录恢复成 UNKNOWN：命中这条记录意味着上次进程在命令执行途中没了，
     * 或者结果落库失败。命令到底跑没跑完说不清，所以只标「待核实」，绝不改回 PENDING 重放。
     */
    String RECOVER = "update TeamApproval a set a.status = 'UNKNOWN', "
        + "a.execError = '上次执行已中断，结果无法确认，请核对审计与主机状态；系统不会自动重试', "
        + "a.updatedAt = :now where a.status = 'EXECUTING'";

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(RECOVER)
    int recoverInterruptedExecutions(@Param("now") Instant now);

    @Query("select a.id from TeamApproval a where a.status = 'EXECUTING'")
    List<Long> executingIds();

    @Modifying
    @Transactional
    @Query(RECOVER + " and a.id = :id")
    int recoverExecution(Long id, Instant now);
}
