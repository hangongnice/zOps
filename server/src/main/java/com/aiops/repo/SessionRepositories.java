package com.aiops.repo;

import com.aiops.agent.AgentSession;
import com.aiops.agent.AgentMessage;
import com.aiops.agent.RemediationTask;
import com.aiops.agent.SessionEvent;
import com.aiops.security.RevokedToken;
import com.aiops.workspace.Workspace;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Session 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class SessionRepositories {

    public interface AuditSessionSummary {
        Long getId(); String getTitle(); String getCreatedBy(); Long getHostId();
        Integer getRoundCount(); String getModelUsed(); String getStatus();
        Instant getCreatedAt(); Instant getUpdatedAt();
    }
    public interface SessionDetailSummary extends AuditSessionSummary {
        Long getGroupId(); String getTaskMode(); String getCollabMode(); String getActiveExpertKey();
    }

    public interface SessionRepo extends JpaRepository<AgentSession, Long>,
            org.springframework.data.jpa.repository.JpaSpecificationExecutor<AgentSession> {
        Optional<SessionDetailSummary> findProjectedById(Long id);

        @Query("select s.messageFormat from AgentSession s where s.id = :id")
        Optional<Integer> findMessageFormat(@Param("id") Long id);
        @Modifying @Transactional
        @Query("update AgentSession s set s.workspaceId = null where s.workspaceId = :workspaceId")
        int clearWorkspace(@Param("workspaceId") Long workspaceId);

        List<AgentSession> findTop50ByOrderByUpdatedAtDesc();

        @Query("select count(s) from AgentSession s where s.createdBy = :owner and s.taskMode = 'DIAGNOSE' "
            + "and s.createdAt >= :start and s.createdAt < :end")
        long countDiagnoses(@Param("owner") String owner, @Param("start") Instant start, @Param("end") Instant end);

        /**
         * 追加消息前锁住会话行。
         *
         * <p>{@code transcript} 是「读整列 JSON → 追加一条 → 整列写回」，
         * 两个并发追加（多标签页、SSE 重连后立刻再发）各读同一份快照时，
         * 后提交的会把先提交的那条覆盖掉，用户看到的是消息凭空消失。
         * 同一会话的追加本来就应该串行，这里用行锁把它变成串行。
         */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select s from AgentSession s where s.id = :id")
        Optional<AgentSession> lockById(@Param("id") Long id);

        @Query(value = "select message_format, next_message_seq from agent_session where id = :id for update", nativeQuery = true)
        List<Object[]> lockMessageState(@Param("id") Long id);

        @Modifying
        @Query("update AgentSession s set s.nextMessageSeq = :next, s.updatedAt = :now where s.id = :id")
        int advanceMessageSeq(@Param("id") Long id, @Param("next") long next, @Param("now") Instant now);

        List<AgentSession> findTop50ByCreatedByOrderByUpdatedAtDesc(String createdBy);

        /**
         * 侧栏会话列表：只取需要的 11 个标量字段。
         *
         * <p>原先返回完整实体，而 {@code transcript} 是 MEDIUMTEXT —— 一次列 50 条
         * 就把 50 份完整对话记录读进堆再丢掉（{@code sessionRow} 只用标量字段）。
         * 会话越长这个浪费越大。
         *
         * <p>字段顺序必须与 {@code AgentController.sessionRow(Object[])} 一致。
         */
        @Query("select s.id, s.title, s.hostId, s.groupId, s.taskMode, s.collabMode, "
            + "s.status, s.roundCount, s.modelUsed, s.createdAt, s.updatedAt "
            + "from AgentSession s where s.createdBy = :createdBy order by s.updatedAt desc")
        List<Object[]> listRowsByOwner(@Param("createdBy") String createdBy, Pageable pageable);

        /** 侧栏按工作区过滤（字段顺序同上）。 */
        @Query("select s.id, s.title, s.hostId, s.groupId, s.taskMode, s.collabMode, "
            + "s.status, s.roundCount, s.modelUsed, s.createdAt, s.updatedAt "
            + "from AgentSession s where s.createdBy = :createdBy and s.workspaceId = :workspaceId "
            + "order by s.updatedAt desc")
        List<Object[]> listRowsByOwnerAndWorkspace(@Param("createdBy") String createdBy,
                                                   @Param("workspaceId") Long workspaceId,
                                                   Pageable pageable);

        /** 「未分组」：升级前的历史会话，workspace_id 为空。 */
        @Query("select s.id, s.title, s.hostId, s.groupId, s.taskMode, s.collabMode, "
            + "s.status, s.roundCount, s.modelUsed, s.createdAt, s.updatedAt "
            + "from AgentSession s where s.createdBy = :createdBy and s.workspaceId is null "
            + "order by s.updatedAt desc")
        List<Object[]> listRowsByOwnerUngrouped(@Param("createdBy") String createdBy,
                                                Pageable pageable);

        /** 按创建人统计会话数、轮次和最后活动时间（管理员总览用，不加载 transcript）。 */
        @Query("select s.createdBy, count(s), coalesce(sum(s.roundCount), 0), max(s.updatedAt) " +
               "from AgentSession s group by s.createdBy")
        List<Object[]> statsByOwner();

        /** 近 30 天按天汇总：只取创建人与创建时间，不加载 transcript。 */
        @Query("select s.createdBy, s.createdAt from AgentSession s where s.createdAt >= :since")
        List<Object[]> findOwnerAndCreatedAtSince(@Param("since") Instant since);

        /** 账号改名时把历史会话的归属一起迁走，否则本人看不到之前的排查记录。 */
        @Modifying
        @Query("update AgentSession s set s.createdBy = :newName where s.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("newName") String newName);

        /** 按模型统计会话数（运营分析用，不加载 transcript）。 */
        @Query("select s.modelUsed, count(s) from AgentSession s group by s.modelUsed")
        List<Object[]> countByModel();

        /** 发起过排查的用户名（运营分析漏斗用）。 */
        @Query("select distinct s.createdBy from AgentSession s")
        List<String> distinctOwners();
    }

    public interface SessionEventRepo extends JpaRepository<com.aiops.agent.SessionEvent, Long> {
        @Query("select e from SessionEvent e, AgentSession s where s.id=e.sessionId and s.createdBy=:owner "
            + "and e.eventType in ('Report','MemoryReviewEnd') order by e.id desc")
        List<com.aiops.agent.SessionEvent> memoryReviews(@Param("owner") String owner, Pageable limit);

        @Query("select e from SessionEvent e, AgentSession s where s.id=e.sessionId and s.taskMode in ('DIAGNOSE','DEPLOY') "
            + "and e.eventType='Report' and e.createdAt>=:since and e.payload not like '%\"memoryReview\":%' "
            + "and exists (select m.id from SessionEvent m where m.sessionId=e.sessionId and m.eventType='MemoryReviewStarted' and m.id<e.id) "
            + "and not exists (select i.id from InspectionRun i where i.sessionId=e.sessionId) order by e.id desc")
        List<com.aiops.agent.SessionEvent> unreviewedReports(@Param("since") Instant since, Pageable limit);

        Optional<com.aiops.agent.SessionEvent> findFirstBySessionIdAndEventTypeOrderByIdDesc(Long sessionId, String type);
        Optional<com.aiops.agent.SessionEvent> findFirstBySessionIdAndEventTypeInAndIdLessThanOrderByIdDesc(
            Long sessionId, List<String> types, Long before);
        @Query("select e.createdAt from SessionEvent e where e.sessionId=:sessionId and e.id=:id")
        Optional<java.time.Instant> eventTime(@Param("sessionId") Long sessionId, @Param("id") Long id);
        @Query("select e from SessionEvent e where e.sessionId=:sessionId and e.id>:start and e.id<:end "
            + "and e.eventType in ('ToolCall','ToolResult') order by e.id")
        List<com.aiops.agent.SessionEvent> reviewEvidence(@Param("sessionId") Long sessionId,
            @Param("start") long start, @Param("end") long end);
        java.util.Optional<com.aiops.agent.SessionEvent> findFirstBySessionIdAndEventTypeOrderByIdAsc(Long sessionId, String eventType);
        List<com.aiops.agent.SessionEvent> findBySessionIdOrderByIdAsc(Long sessionId);
        void deleteBySessionId(Long sessionId);
    }

    public interface MessageRepo extends JpaRepository<AgentMessage, Long> {
        List<AgentMessage> findBySessionIdOrderBySeqAsc(Long sessionId);
        List<AgentMessage> findBySessionIdOrderBySeqDesc(Long sessionId, Pageable pageable);
        List<AgentMessage> findBySessionIdAndSeqLessThanOrderBySeqDesc(Long sessionId, long seq, Pageable pageable);
        List<AgentMessage> findBySessionIdAndRoleOrderBySeqDesc(Long sessionId, String role, Pageable pageable);
        @Modifying
        @Query("delete from AgentMessage m where m.sessionId = :sessionId")
        int deleteBySessionId(@Param("sessionId") Long sessionId);
    }

    public interface RemediationRepo extends JpaRepository<com.aiops.agent.RemediationTask, Long> {
        Optional<com.aiops.agent.RemediationTask> findByReportId(Long reportId);
        List<com.aiops.agent.RemediationTask> findBySessionIdOrderByIdAsc(Long sessionId);
        void deleteBySessionId(Long sessionId);
    }

    public interface WorkspaceRepo extends JpaRepository<com.aiops.workspace.Workspace, Long> {
        List<com.aiops.workspace.Workspace> findByOwnerIdOrderByIdAsc(Long ownerId);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select w from Workspace w where w.ownerId = :ownerId order by w.id")
        List<com.aiops.workspace.Workspace> lockByOwner(@Param("ownerId") Long ownerId);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        Optional<com.aiops.workspace.Workspace> findByIdAndOwnerId(Long id, Long ownerId);
    }

    public interface RevokedTokenRepo extends JpaRepository<RevokedToken, String> {
        @Modifying
        @Transactional
        @Query(value = "insert ignore into revoked_token (token_hash, expires_at) values (:hash, :expiresAt)",
            nativeQuery = true)
        int insertIfAbsent(@Param("hash") String hash, @Param("expiresAt") Instant expiresAt);

        @Modifying
        @Transactional
        @Query("delete from RevokedToken r where r.expiresAt < :now")
        int deleteExpired(@Param("now") Instant now);
    }
}
