package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * 团队成员数据访问接口（企业版）。
 */
public interface TeamMemberRepository extends JpaRepository<TeamMember, Long> {
    /**
     * 查询团队的所有成员。
     */
    List<TeamMember> findByTeamId(Long teamId);

    interface MemberDetails {
        TeamMember getMembership();
        String getUsername();
        String getNickname();
    }

    @Query("""
        select m as membership, u.username as username, u.nickname as nickname
        from TeamMember m left join SysUser u on u.id = m.userId where m.teamId = :teamId
        """)
    List<MemberDetails> memberDetails(@Param("teamId") Long teamId);

    interface Presence {
        Long getTeamId();
        Long getUserId();
        java.time.Instant getLastLoginAt();
    }

    @Query("""
        select m.teamId as teamId, m.userId as userId, u.lastLoginAt as lastLoginAt
        from TeamMember m left join SysUser u on u.id = m.userId where m.teamId in :ids
        """)
    List<Presence> presenceByTeam(@Param("ids") List<Long> ids);


    /**
     * 查询用户在某个团队中的成员记录。
     */
    Optional<TeamMember> findByTeamIdAndUserId(Long teamId, Long userId);

    /**
     * 查询用户参与的所有团队成员记录。
     */
    List<TeamMember> findByUserId(Long userId);

    @Query("select m from TeamMember m, Team t where m.teamId=t.id and t.dissolvedAt is null and m.userId=:userId")
    List<TeamMember> findActiveForUser(@Param("userId") Long userId);

    interface ActiveRole {
        Long getTeamId();
        TeamRole getRole();
    }

    /** 只取当前账号在未解散团队中的角色，不加载账号、团队及成员实体。 */
    @Query("""
        select m.teamId as teamId, m.role as role
        from TeamMember m join Team t on t.id = m.teamId join SysUser u on u.id = m.userId
        where u.username = :username and t.dissolvedAt is null
        """)
    List<ActiveRole> findActiveRolesByUsername(@Param("username") String username);

    /** 列表页批量取当前用户在有效团队中的角色。 */
    @Query("select tm from TeamMember tm, Team t where tm.teamId = t.id and t.dissolvedAt is null "
        + "and tm.userId = :userId and tm.teamId in :teamIds")
    List<TeamMember> findActiveByUserIdAndTeamIdIn(@Param("userId") Long userId,
                                                  @Param("teamIds") List<Long> teamIds);

    /**
     * 判断用户是否是团队成员。
     */
    boolean existsByTeamIdAndUserId(Long teamId, Long userId);

    /**
     * 查询团队中指定角色的成员。
     */
    List<TeamMember> findByTeamIdAndRole(Long teamId, TeamRole role);

    /**
     * 删除团队成员。
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM TeamMember tm WHERE tm.teamId = :teamId AND tm.userId = :userId")
    void deleteByTeamIdAndUserId(@Param("teamId") Long teamId, @Param("userId") Long userId);

    /**
     * 删除团队的所有成员（删除团队时使用）。
     */
    @Modifying
    @Transactional
    void deleteByTeamId(Long teamId);

    /**
     * 统计团队成员数量。
     */
    long countByTeamId(Long teamId);
}
