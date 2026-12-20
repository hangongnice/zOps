package com.aiops.collaboration;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * 协作服务（企业版）。
 *
 * <p>核心功能：
 * <ul>
 *   <li>资源锁定：标记资源正在被使用，避免冲突</li>
 *   <li>自动释放：锁超时自动释放（默认 30 分钟）</li>
 *   <li>锁查询：查看谁正在使用哪些资源</li>
 * </ul>
 *
 * <p>这是软锁设计，只做提示不强制阻止，避免用户断线导致资源永久锁死。
 */
@Service
public class CollaborationService {
    private final ResourceLockRepository lockRepo;

    /** 默认锁超时时间（分钟） */
    private static final int DEFAULT_LOCK_TIMEOUT_MINUTES = 30;

    public CollaborationService(ResourceLockRepository lockRepo) {
        this.lockRepo = lockRepo;
    }

    /**
     * 尝试锁定资源。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源 ID
     * @param userId 用户 ID
     * @param username 用户名
     * @param action 操作描述（如"正在诊断"）
     * @return 锁定成功返回 true，资源已被他人锁定返回 false
     */
    @Transactional
    public boolean tryLock(ResourceType resourceType, Long resourceId,
                          Long userId, String username, String action) {
        // 检查是否已有锁
        Optional<ResourceLock> existing = lockRepo.findByResourceTypeAndResourceId(resourceType, resourceId);

        if (existing.isPresent()) {
            ResourceLock lock = existing.get();
            // 如果是同一用户，刷新过期时间
            if (lock.getUserId().equals(userId)) {
                lock.setExpiresAt(Instant.now().plus(DEFAULT_LOCK_TIMEOUT_MINUTES, ChronoUnit.MINUTES));
                lock.setAction(action);
                lockRepo.save(lock);
                return true;
            }
            // 如果锁已过期，删除旧锁并创建新锁
            if (lock.isExpired()) {
                lockRepo.delete(lock);
            } else {
                // 资源被其他用户锁定
                return false;
            }
        }

        // 创建新锁
        ResourceLock lock = new ResourceLock();
        lock.setResourceType(resourceType);
        lock.setResourceId(resourceId);
        lock.setUserId(userId);
        lock.setUsername(username);
        lock.setAction(action);
        lock.setExpiresAt(Instant.now().plus(DEFAULT_LOCK_TIMEOUT_MINUTES, ChronoUnit.MINUTES));
        lockRepo.save(lock);
        return true;
    }

    /**
     * 释放资源锁。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源 ID
     * @param userId 用户 ID（只能释放自己的锁）
     */
    @Transactional
    public void unlock(ResourceType resourceType, Long resourceId, Long userId) {
        Optional<ResourceLock> lock = lockRepo.findByResourceTypeAndResourceId(resourceType, resourceId);
        if (lock.isPresent() && lock.get().getUserId().equals(userId)) {
            lockRepo.delete(lock.get());
        }
    }

    /**
     * 强制释放资源锁（管理员使用）。
     */
    @Transactional
    public void forceUnlock(ResourceType resourceType, Long resourceId) {
        lockRepo.deleteByResourceTypeAndResourceId(resourceType, resourceId);
    }

    /**
     * 获取资源的锁定信息。
     *
     * @return 如果资源被锁定返回锁信息，否则返回空
     */
    public Optional<ResourceLock> getLock(ResourceType resourceType, Long resourceId) {
        Optional<ResourceLock> lock = lockRepo.findByResourceTypeAndResourceId(resourceType, resourceId);
        // 过滤掉已过期的锁
        return lock.filter(l -> !l.isExpired());
    }

    public List<ResourceLock> getActiveLocks(ResourceType type, List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        return lockRepo.findByResourceTypeAndResourceIdInAndExpiresAtAfter(type, ids, Instant.now());
    }

    /**
     * 检查资源是否被锁定。
     */
    public boolean isLocked(ResourceType resourceType, Long resourceId) {
        return lockRepo.isLocked(resourceType, resourceId, Instant.now());
    }

    /**
     * 获取用户持有的所有锁。
     */
    public List<ResourceLock> getUserLocks(Long userId) {
        return lockRepo.findByUserId(userId).stream()
                .filter(lock -> !lock.isExpired())
                .toList();
    }

    /**
     * 释放用户的所有锁（用户下线时调用）。
     */
    @Transactional
    public void releaseAllUserLocks(Long userId) {
        lockRepo.deleteByUserId(userId);
    }

    /**
     * 清理过期的锁（定时任务调用，每 5 分钟一次）。
     */
    @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
    @Transactional
    public void cleanupExpiredLocks() {
        lockRepo.deleteExpiredLocks(Instant.now());
    }

    /**
     * 获取所有活跃的锁（管理员查看）。
     */
    public List<ResourceLock> getAllActiveLocks() {
        return lockRepo.findAllActiveLocks(Instant.now());
    }
}
