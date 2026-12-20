package com.aiops.collaboration;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 资源锁数据访问接口（企业版协作）。
 */
public interface ResourceLockRepository extends JpaRepository<ResourceLock, Long> {
    /**
     * 查询指定资源的锁。
     */
    Optional<ResourceLock> findByResourceTypeAndResourceId(ResourceType resourceType, Long resourceId);

    List<ResourceLock> findByResourceTypeAndResourceIdInAndExpiresAtAfter(
        ResourceType resourceType, List<Long> resourceIds, Instant now);

    /**
     * 查询某个用户持有的所有锁。
     */
    List<ResourceLock> findByUserId(Long userId);

    /**
     * 删除指定资源的锁。
     */
    @Modifying
    @Transactional
    void deleteByResourceTypeAndResourceId(ResourceType resourceType, Long resourceId);

    /**
     * 删除某个用户的所有锁（用户下线时使用）。
     */
    @Modifying
    @Transactional
    void deleteByUserId(Long userId);

    /**
     * 删除已过期的锁（定时清理任务使用）。
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM ResourceLock rl WHERE rl.expiresAt < :now")
    void deleteExpiredLocks(@Param("now") Instant now);

    /**
     * 判断资源是否被锁定（且未过期）。
     */
    @Query("SELECT CASE WHEN COUNT(rl) > 0 THEN true ELSE false END FROM ResourceLock rl " +
           "WHERE rl.resourceType = :type AND rl.resourceId = :id AND rl.expiresAt > :now")
    boolean isLocked(@Param("type") ResourceType type, @Param("id") Long id, @Param("now") Instant now);

    /**
     * 查询所有未过期的锁。
     */
    @Query("SELECT rl FROM ResourceLock rl WHERE rl.expiresAt > :now")
    List<ResourceLock> findAllActiveLocks(@Param("now") Instant now);
}
