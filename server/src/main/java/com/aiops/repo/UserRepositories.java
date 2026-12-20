package com.aiops.repo;

import com.aiops.llm.UserLlmUsage;
import com.aiops.punish.UserPunishment;
import com.aiops.user.SysUser;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** User 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class UserRepositories {

    public interface UserRepo extends JpaRepository<SysUser, Long> {
        @Modifying(flushAutomatically = true)
        @Query("delete from UserAvatar a where a.userId = :id")
        void deleteRetiredAvatar(@Param("id") Long id);

        @Query(value = "select distinct user_id from user_punishment where active=1 and kind='BAN'", nativeQuery = true)
        List<Long> activeBanUserIds();

        @Query(value = "select count(*) from user_punishment where user_id=:id and active=1 and kind='BAN'", nativeQuery = true)
        long activeBanCount(@Param("id") Long id);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select u from SysUser u where u.id = :id")
        Optional<SysUser> lockById(@Param("id") Long id);
        @Query(value = "select name from team where owner_id = :id and dissolved_at is null order by id", nativeQuery = true)
        List<String> activeTeamNamesOwnedBy(@Param("id") Long id);
        Optional<SysUser> findByUsername(String username);
        long countByStatusNot(Integer status);
        interface CurrentIdentity {
            Long getId();
            String getUsername();
            String getRole();
            Integer getStatus();
        }
        /** 标量投影强制重新查询，避免请求范围的 JPA 实体缓存沿用撤权前状态。 */
        @Query("select u.id as id, u.username as username, u.role as role, u.status as status from SysUser u where u.id = :id")
        Optional<CurrentIdentity> findCurrentIdentity(@Param("id") Long id);

        /** 事务中锁定当前账号状态，不依赖已建立的一致性读快照。 */
        @Query(value = "select u.id as id, u.username as username, u.role as role, u.status as status from sys_user u where u.id = :id for update", nativeQuery = true)
        Optional<CurrentIdentity> lockCurrentIdentity(@Param("id") Long id);

        @Query(value = "select u.id from sys_user u where u.status = 1 and u.role = 'ADMIN' limit 1 for update", nativeQuery = true)
        List<Long> lockExistingAdminIds();

        @Query(value = "select u.id from sys_user u where u.status <> :retired limit 2 for update", nativeQuery = true)
        List<Long> lockNonRetiredIds(@Param("retired") Integer retired);

        /** 找回密码：按绑定邮箱定位账号。 */
        Optional<SysUser> findByEmailIgnoreCase(String email);

        /** 邮箱是否已被占用（注册时拦截重复邮箱）。 */
        boolean existsByEmailIgnoreCase(String email);

        /** 历史数据可能同一邮箱绑了多个账号，这里用列表避免 NonUniqueResult 直接抛 500。 */
        List<SysUser> findAllByEmailIgnoreCase(String email);

        List<SysUser> findAllByOrderByIdAsc();

        interface UserLabel {
            Long getId();
            String getUsername();
            String getNickname();
        }

        List<UserLabel> findLabelsByIdIn(java.util.Collection<Long> ids);
        List<UserLabel> findLabelsByUsernameIn(java.util.Collection<String> names);

        /**
         * 只更新最后登录时间。
         *
         * <p>刻意不用 {@code save(entity)}：登录流程里取到的是**游离态**实体，
         * save() 会把它的全部字段一起 merge 回去。若这期间管理员刚重置过密码、
         * 改过角色或停用过账号，登录会把旧值原样写回去 —— 等于悄悄撤销了那次操作，
         * 重置后的新密码反而失效。这里只动一个字段，不碰其它列。
         */
        @Modifying
        @Transactional
        @Query("update SysUser u set u.lastLoginAt = :now where u.id = :id")
        void touchLastLogin(@Param("id") Long id, @Param("now") Instant now);

        /** 只改默认团队，避免 save(entity) 把其它字段的旧值一并写回。 */
        @Modifying
        @Transactional
        @Query("update SysUser u set u.defaultTeamId = :teamId where u.id = :id")
        void updateDefaultTeam(@Param("id") Long id, @Param("teamId") Long teamId);

        @Modifying
        @Query("update SysUser u set u.defaultTeamId = null where u.id = :id and u.defaultTeamId = :teamId")
        int clearDefaultTeamForUser(@Param("id") Long id, @Param("teamId") Long teamId);

        @Modifying
        @Query("update SysUser u set u.defaultTeamId = null where u.defaultTeamId = :teamId")
        int clearDefaultTeamForAll(@Param("teamId") Long teamId);
    }

    public interface UserPunishmentRepo extends JpaRepository<UserPunishment, Long> {
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select p from UserPunishment p where p.id = :id")
        Optional<UserPunishment> lockById(@Param("id") Long id);

        List<UserPunishment> findByActiveOrderByCreatedAtDesc(Integer active);

        @Query("select p.userId from UserPunishment p where p.id = :id")
        Optional<Long> ownerOf(@Param("id") Long id);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        List<UserPunishment> findByUserIdAndActive(Long userId, Integer active);

        List<UserPunishment> findByActiveAndExpireAtLessThanEqual(Integer active, Instant now);
    }

    public interface UsageRepo extends JpaRepository<UserLlmUsage, Long> {
        Optional<UserLlmUsage> findByUserIdAndUsageDate(Long userId, LocalDate usageDate);

        /** 行级排他锁：同一用户的并发调用在事务内串行累加，避免计数丢失。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select u from UserLlmUsage u where u.userId = :userId and u.usageDate = :date")
        Optional<UserLlmUsage> findForUpdate(@Param("userId") Long userId,
                                             @Param("date") LocalDate date);

        /**
         * 幂等创建当天用量行。重复键走空更新以获取排他锁，避免多个事务各持
         * INSERT IGNORE 的共享锁后同时升级为 SELECT FOR UPDATE 的排他锁。
         */
        @Modifying
        @Query(value = "insert ignore into user_llm_usage "
            + "(user_id, usage_date, requests, tokens, updated_at) "
            + "values (:userId, :date, 0, 0, current_timestamp) "
            + "on duplicate key update id = user_llm_usage.id", nativeQuery = true)
        void insertIfAbsent(@Param("userId") Long userId, @Param("date") LocalDate date);

        @org.springframework.transaction.annotation.Transactional(readOnly=true, propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
        List<UserLlmUsage> findByUsageDate(LocalDate usageDate);

        /** 全平台累计用量（所有用户、所有日期），供管理员看板展示。 */
        @Query("select coalesce(sum(u.requests), 0), coalesce(sum(u.tokens), 0) from UserLlmUsage u")
        @org.springframework.transaction.annotation.Transactional(readOnly=true, propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
        List<Object[]> sumAllTime();

        /** 指定日期区间内每天的 Token 合计（看板趋势图用）。 */
        @Query("select u.usageDate, coalesce(sum(u.tokens), 0) from UserLlmUsage u " +
               "where u.usageDate >= :start and u.usageDate <= :end group by u.usageDate")
        List<Object[]> sumTokensByDay(@Param("start") LocalDate start,
                                      @Param("end") LocalDate end);

        /** 指定日期区间内每天的请求数与 Token（运营分析趋势用）。 */
        @Query("select u.usageDate, coalesce(sum(u.requests), 0), coalesce(sum(u.tokens), 0) " +
               "from UserLlmUsage u where u.usageDate >= :start and u.usageDate <= :end " +
               "group by u.usageDate")
        List<Object[]> sumByDay(@Param("start") LocalDate start, @Param("end") LocalDate end);

        /** 指定日期区间内按用户聚合的请求数与 Token（运营分析排行用）。 */
        @Query("select u.userId, coalesce(sum(u.requests), 0), coalesce(sum(u.tokens), 0) " +
               "from UserLlmUsage u where u.usageDate >= :start and u.usageDate <= :end " +
               "group by u.userId")
        List<Object[]> sumByUserSince(@Param("start") LocalDate start,
                                      @Param("end") LocalDate end);
    }
}
