package com.aiops.repo;

import com.aiops.memory.FaultMemory;
import com.aiops.memory.UserMemory;
import com.aiops.memory.MemoryEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Memory 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class MemoryRepositories {

    public interface MemoryEventRepo extends JpaRepository<MemoryEvent, Long> {
        boolean existsByEventKey(String eventKey);
        List<MemoryEvent> findByMemoryIdOrderByIdDesc(Long memoryId, Pageable page);
        List<MemoryEvent> findByUserIdAndTeamIdIsNullOrderByIdDesc(Long userId, Pageable page);
        List<MemoryEvent> findByTeamIdOrderByIdDesc(Long teamId, Pageable page);
        List<MemoryEvent> findBySessionIdAndActionAndCreatedAtGreaterThanEqualOrderByIdDesc(
            Long sessionId, String action, java.time.Instant start, Pageable page);
        @Query("select e.memoryId from MemoryEvent e where e.sessionId=:session and e.action='REFERENCED' "
            + "and e.createdAt between :start and :end order by e.id desc")
        List<Long> referenceIdsInWindow(@Param("session") Long sessionId, @Param("start") java.time.Instant start,
            @Param("end") java.time.Instant end, Pageable page);
        void deleteByMemoryId(Long memoryId);
    }

    public interface FaultMemoryRepo extends JpaRepository<FaultMemory, Long> {

        @Query("select m from FaultMemory m where m.ownerId = :ownerId and m.teamId is null order by m.updatedAt desc")
        List<FaultMemory> findByOwnerIdOrderByUpdatedAtDesc(@Param("ownerId") Long ownerId);

        List<FaultMemory> findByTeamIdOrderByUpdatedAtDesc(Long teamId);

        Optional<FaultMemory> findByFingerprint(String fingerprint);

        /**
         * ngram 全文检索，取最相似的 3 条启用案例。
         *
         * <p>必须按 MATCH 的相关度排序：只写 `order by updated_at desc` 会把相关度得分
         * 整个丢掉，返回的是「最近更新的 3 条」而不是「最相似的 3 条」。
         * 更新时间只作并列时的次序。
         *
         * <p>先限定当前记忆库及主机，再取前三名，避免其他主机的高分案例抢占名额。
         */
        @Query(value = "select * from fault_memory where enabled = 1 and verified = 1"
            + " and ((:team is null and owner_id = :owner and team_id is null) or team_id = :team)"
            + " and (:filterHost = false or host_id is null or host_id = :host)"
            + " and match(symptom) against(:q in natural language mode)"
            + " order by match(symptom) against(:q in natural language mode) desc,"
            + " updated_at desc, id desc limit 3", nativeQuery = true)
        List<FaultMemory> search(@Param("q") String q, @Param("owner") Long owner, @Param("team") Long team,
                                 @Param("filterHost") boolean filterHost, @Param("host") Long host);

        @Query("select m from FaultMemory m where ((:team is null and m.ownerId = :owner and m.teamId is null) or m.teamId = :team)"
            + " and (m.hostId is null or m.hostId = :host) and (:activeOnly = false or (m.verified = 1 and m.enabled = 1))"
            + " order by m.updatedAt desc, m.id desc limit 20")
        List<FaultMemory> candidates(@Param("owner") Long owner, @Param("team") Long team,
                                     @Param("host") Long host, @Param("activeOnly") boolean activeOnly);
    }

    public interface UserMemoryRepo extends JpaRepository<UserMemory, Long> {
        @Query("select m from UserMemory m where m.userId = :userId and m.teamId is null order by m.updatedAt desc")
        List<UserMemory> findByUserIdOrderByUpdatedAtDesc(@Param("userId") Long userId);

        List<UserMemory> findByTeamIdOrderByUpdatedAtDesc(Long teamId);

        List<UserMemory> findByTeamIdAndEnabledOrderByUpdatedAtDesc(Long teamId, Integer enabled);

        @Query("select m from UserMemory m where m.userId = :userId and m.enabled = :enabled and m.teamId is null order by m.updatedAt desc")
        List<UserMemory> findByUserIdAndEnabledOrderByUpdatedAtDesc(@Param("userId") Long userId, @Param("enabled") Integer enabled);
    }
}
