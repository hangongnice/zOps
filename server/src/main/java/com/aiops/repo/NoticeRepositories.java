package com.aiops.repo;

import com.aiops.config.SysConfig;
import com.aiops.notice.AppNotice;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Notice 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class NoticeRepositories {

    public interface NoticeRepo extends JpaRepository<AppNotice, Long> {
        String TEAM_VISIBLE = "(n.type <> 'TEAM_ANNOUNCEMENT' or exists (select r.postId from AnnouncementReceipt r, TeamMember currentMember where r.postId=n.refId and r.userId=n.userId and currentMember.id=r.memberId and currentMember.teamId=n.teamId and currentMember.userId=n.userId)) and "
            + "(n.type <> 'TEAM_HANDOFF' or (:teamMode=true and exists (select h.id from TeamHandoff h, TeamMember hm, Team ht where h.recipientId=n.userId and hm.userId=n.userId and hm.teamId=h.teamId and ht.id=h.teamId and ht.dissolvedAt is null and ((h.id=n.refId and h.teamId=n.teamId) or (n.refId is null and cast(h.id as string)=n.content))))) and "
            + "((n.teamId is null and n.type not in ('DEPLOY_GRANT', 'TEAM_APPROVAL', 'alert', 'ALERT_GOVERNANCE')) "
            + "or (n.teamId is null and n.type = 'DEPLOY_GRANT' and :teamMode = true and exists "
            + "(select tm.id from TeamMember tm, Team t where tm.userId = :userId "
            + "and t.id = tm.teamId and t.dissolvedAt is null)) "
            + "or (n.teamId is null and n.type = 'ALERT_GOVERNANCE' and :teamMode = true and exists "
            + "(select u.id from SysUser u where u.id = :userId and u.role = 'ADMIN' and u.status = 1)) "
            + "or (:teamMode = true and exists "
            + "(select tm.id from TeamMember tm, Team t where tm.teamId = n.teamId "
            + "and tm.userId = :userId and t.id = tm.teamId and t.dissolvedAt is null))) ";

        @Query("select n from AppNotice n where n.userId = :userId and " + TEAM_VISIBLE
            + "and (:read is null or n.read = :read) order by n.createdAt desc")
        List<AppNotice> findVisible(@Param("userId") Long userId, @Param("read") Integer read,
                                    @Param("teamMode") boolean teamMode, Pageable page);

        @Query("select n from AppNotice n where n.userId = :userId and " + TEAM_VISIBLE
            + "and n.id < :beforeId order by n.id desc")
        List<AppNotice> findVisibleBefore(@Param("userId") Long userId, @Param("beforeId") Long beforeId,
                                          @Param("teamMode") boolean teamMode, Pageable page);

        @Query("select count(n) from AppNotice n where n.userId = :userId and " + TEAM_VISIBLE + "and n.read = 0")
        long countVisibleUnread(@Param("userId") Long userId, @Param("teamMode") boolean teamMode);

        List<AppNotice> findTop50ByUserIdOrderByCreatedAtDesc(Long userId);

        Optional<AppNotice> findByIdAndUserId(Long id, Long userId);

        @Query("select n from AppNotice n where n.id=:id and n.userId=:userId and " + TEAM_VISIBLE)
        Optional<AppNotice> visibleOne(@Param("id") Long id, @Param("userId") Long userId, @Param("teamMode") boolean teamMode);

        @Modifying
        @Query("update AppNotice n set n.read = 1 where n.id in :ids and n.userId = :userId and n.read = 0 and " + TEAM_VISIBLE)
        int markReadByIds(@Param("ids") List<Long> ids, @Param("userId") Long userId, @Param("teamMode") boolean teamMode);

        @Modifying
        @Query("delete from AppNotice n where n.id = :id and n.userId = :userId and " + TEAM_VISIBLE)
        int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId, @Param("teamMode") boolean teamMode);

        @Modifying
        @Query("update AppNotice n set n.read = 1 where n.userId = :userId and n.read = 0 and n.id <= :throughId and " + TEAM_VISIBLE)
        int markReadThrough(@Param("userId") Long userId, @Param("throughId") Long throughId, @Param("teamMode") boolean teamMode);

        @Modifying
        @Query("delete from AppNotice n where n.announcementId = :announcementId and n.type = 'ANNOUNCEMENT'")
        int deleteAnnouncement(@Param("announcementId") String announcementId);
    }

    public interface SysConfigRepo extends JpaRepository<SysConfig, String> {
        java.util.List<SysConfig> findByKeyStartingWith(String prefix);
        @org.springframework.data.jpa.repository.Modifying
        @org.springframework.transaction.annotation.Transactional
        @org.springframework.data.jpa.repository.Query(value = "insert ignore into sys_config (config_key, config_value, updated_at) values ('system.owner_user_id', '', current_timestamp)", nativeQuery = true)
        void ensureOwnerSlot();

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @org.springframework.data.jpa.repository.Query("select c from SysConfig c where c.key = 'system.owner_user_id'")
        java.util.Optional<SysConfig> lockOwnerSlot();

        /** 在共享设置锁之后读取当前模式，避开实体缓存和旧事务快照。 */
        @org.springframework.data.jpa.repository.Query(value = "select config_value from sys_config where config_key = 'system.deployment_mode' for update", nativeQuery = true)
        java.util.Optional<String> lockDeploymentMode();

        @org.springframework.data.jpa.repository.Query(value = "select coalesce(config_value, '') from sys_config where config_key = 'system.personal_settings_manager_id' for update", nativeQuery = true)
        java.util.Optional<String> lockPersonalSettingsManager();

        @org.springframework.data.jpa.repository.Query(value = "select coalesce(config_value, '') from sys_config where config_key = :key for update", nativeQuery = true)
        java.util.Optional<String> lockValue(@Param("key") String key);
    }
}
