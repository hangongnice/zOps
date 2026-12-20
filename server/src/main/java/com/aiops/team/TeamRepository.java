package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 团队数据访问接口（企业版）。
 */
public interface TeamRepository extends JpaRepository<Team, Long> {
    List<Team> findByDissolvedAtIsNullOrderByIdAsc();

    @Query("""
        select t from Team t join TeamMember m on t.id = m.teamId
        where t.id = :teamId and t.dissolvedAt is null and m.userId = :userId and m.role is not null
        """)
    Optional<Team> activeForMember(@Param("teamId") Long teamId, @Param("userId") Long userId);

    interface Membership {
        Team getTeam();
        TeamRole getMemberRole();
    }

    @Query("""
        select t as team, m.role as memberRole from Team t join TeamMember m on t.id = m.teamId
        where m.userId = :userId and ((:archived = false and t.dissolvedAt is null)
                                    or (:archived = true and t.dissolvedAt is not null))
        """)
    List<Membership> memberships(@Param("userId") Long userId, @Param("archived") boolean archived);

    /**
     * 按团队名称查找（名称唯一）。
     */
    Optional<Team> findByName(String name);

    /**
     * 按所有者 ID 查找其创建的所有团队。
     */
    List<Team> findByOwnerId(Long ownerId);

    /**
     * 判断团队名称是否已存在。
     */
    boolean existsByName(String name);

    /**
     * 查询用户参与的所有团队。
     */
    @Query("SELECT t FROM Team t JOIN TeamMember tm ON t.id = tm.teamId WHERE tm.userId = :userId AND t.dissolvedAt IS NULL")
    List<Team> findTeamsByUserId(@Param("userId") Long userId);

    @Query("SELECT t FROM Team t JOIN TeamMember tm ON t.id = tm.teamId WHERE tm.userId = :userId AND t.dissolvedAt IS NOT NULL")
    List<Team> findArchivedTeamsByUserId(@Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Team t WHERE t.id = :id")
    Optional<Team> lockById(@Param("id") Long id);
}
