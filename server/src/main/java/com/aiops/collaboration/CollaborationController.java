package com.aiops.collaboration;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 协作管理接口（企业版）。
 */
@RestController
@RequestMapping("/api/collaboration")
public class CollaborationController {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private com.aiops.audit.AuditQueryService businessAudit;

    private final CollaborationService collaborationService;
    private final UserRepositories.UserRepo userRepo;
    private final HostService hostService;
    private final InspectRepositories.InspectionPolicyRepo inspectionPolicyRepo;
    private final TaskRepositories.ScheduledTaskRepo scheduledTaskRepo;
    private final HostRepositories.HostGroupRepo hostGroupRepo;

    /** 平台模式：个人版没有管理员，平台级锁的治理能力只在团队版存在。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService configService;

    public CollaborationController(CollaborationService collaborationService,
                                  UserRepositories.UserRepo userRepo,
                                  HostService hostService,
                                  InspectRepositories.InspectionPolicyRepo inspectionPolicyRepo,
                                  TaskRepositories.ScheduledTaskRepo scheduledTaskRepo,
                                  HostRepositories.HostGroupRepo hostGroupRepo) {
        this.collaborationService = collaborationService;
        this.userRepo = userRepo;
        this.hostService = hostService;
        this.inspectionPolicyRepo = inspectionPolicyRepo;
        this.scheduledTaskRepo = scheduledTaskRepo;
        this.hostGroupRepo = hostGroupRepo;
    }

    private SysUser requireUser(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        if (user == null) {
            throw new BizException(401, "未登录");
        }
        return user;
    }

    /**
     * 校验当前用户对目标资源的访问权：写操作用 assertResourceAccess(type, id, user, true)。
     */
    private void assertResourceAccess(ResourceType type, Long id, SysUser user, boolean write) {
        if (type == null || id == null || id <= 0) {
            throw new BizException(400, "资源类型或资源 ID 不合法");
        }
        switch (type) {
            case HOST -> {
                var host = hostService.require(id);
                if (write) {
                    hostService.assertCanUse(host, user.getUsername());
                } else {
                    hostService.assertCanView(host, user.getUsername());
                }
            }
            case INSPECTION -> {
                var policy = inspectionPolicyRepo.findById(id)
                        .orElseThrow(() -> new BizException(404, "巡检策略不存在"));
                boolean owner = user.getUsername().equals(policy.getCreatedBy());
                if (write) {
                    if (!owner) {
                        throw new BizException(403, "无权操作该巡检策略");
                    }
                } else if (!platformAdmin(user) && !owner) {
                    throw new BizException(403, "无权查看该巡检策略");
                }
            }
            case SCHEDULE -> {
                var task = scheduledTaskRepo.findById(id)
                        .orElseThrow(() -> new BizException(404, "定时任务不存在"));
                boolean owner = user.getUsername().equals(task.getCreatedBy());
                if (write) {
                    if (!owner) {
                        throw new BizException(403, "无权操作该定时任务");
                    }
                } else if (!platformAdmin(user) && !owner) {
                    throw new BizException(403, "无权查看该定时任务");
                }
            }
            case GROUP -> {
                var group = hostGroupRepo.findById(id)
                        .orElseThrow(() -> new BizException(404, "主机分组不存在"));
                if (!user.getUsername().equals(group.getCreatedBy())) {
                    throw new BizException(403, "无权操作该主机分组");
                }
            }
        }
    }

    /**
     * 尝试锁定资源。
     */
    @PostMapping("/locks")
    public ApiResponse<LockResult> tryLock(@Valid @RequestBody TryLockRequest req,
                                          HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        assertResourceAccess(req.getResourceType(), req.getResourceId(), user, true);

        boolean success;
        try {
            success = collaborationService.tryLock(
                    req.getResourceType(),
                    req.getResourceId(),
                    user.getId(),
                    user.getUsername(),
                    req.getAction()
            );
        } catch (DataIntegrityViolationException e) {
            // 并发抢锁：唯一约束在 service 事务提交后抛出，此时锁已由他人提交
            Optional<ResourceLock> committed = collaborationService.getLock(
                    req.getResourceType(),
                    req.getResourceId()
            );
            if (committed.isEmpty()) {
                throw e;
            }
            return ApiResponse.ok(new LockResult(false, toLockView(committed.get())));
        }

        if (!success) {
            // 获取当前持锁信息
            Optional<ResourceLock> lock = collaborationService.getLock(
                    req.getResourceType(),
                    req.getResourceId()
            );
            if (lock.isPresent()) {
                return ApiResponse.ok(new LockResult(false, toLockView(lock.get())));
            }
        }

        return ApiResponse.ok(new LockResult(success, null));
    }

    /**
     * 释放资源锁。
     */
    @DeleteMapping("/locks")
    public ApiResponse<Void> unlock(@Valid @RequestBody UnlockRequest req,
                                   HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        collaborationService.unlock(req.resourceType(), req.resourceId(), user.getId());
        return ApiResponse.ok(null);
    }

    /**
     * 查询资源锁定状态。
     */
    @GetMapping("/locks/{type}/{id}")
    public ApiResponse<LockView> getLock(@PathVariable ResourceType type,
                                        @PathVariable Long id,
                                        HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        assertResourceAccess(type, id, user, false);
        Optional<ResourceLock> lock = collaborationService.getLock(type, id);
        return ApiResponse.ok(lock.map(this::toLockView).orElse(null));
    }

    /** 批量读取当前用户可见资源的锁，不返回无权查看的资源。 */
    @GetMapping("/locks/batch")
    public ApiResponse<List<LockView>> getLocksBatch(@RequestParam ResourceType type,
                                                     @RequestParam List<Long> ids,
                                                     HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        if (ids == null || ids.isEmpty() || ids.size() > 200
                || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BizException(400, "资源 ID 须为 1 至 200 个正整数");
        }
        List<Long> requested = ids.stream().distinct().toList();
        if (type == null) throw new BizException(400, "资源类型或资源 ID 不合法");
        var visible = switch (type) {
            case HOST -> new java.util.HashSet<>(hostService.listVisibleIdsIn(user.getUsername(), requested));
            case GROUP -> visibleIds(hostGroupRepo.findOwnersByIdIn(requested), user, false);
            case INSPECTION -> visibleIds(inspectionPolicyRepo.findOwnersByIdIn(requested), user, platformAdmin(user));
            case SCHEDULE -> visibleIds(scheduledTaskRepo.findOwnersByIdIn(requested), user, platformAdmin(user));
        };
        List<Long> allowed = requested.stream().filter(visible::contains).toList();
        return ApiResponse.ok(collaborationService.getActiveLocks(type, allowed).stream()
            .map(this::toLockView).toList());
    }

    /**
     * 获取我持有的所有锁。
     */
    @GetMapping("/locks/my")
    public ApiResponse<List<LockView>> getMyLocks(HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        List<ResourceLock> locks = collaborationService.getUserLocks(user.getId());
        return ApiResponse.ok(locks.stream()
                .filter(lock -> canStillView(lock, user))
                .map(this::toLockView)
                .collect(Collectors.toList()));
    }

    private boolean canStillView(ResourceLock lock, SysUser user) {
        try {
            assertResourceAccess(lock.getResourceType(), lock.getResourceId(), user, false);
            return true;
        } catch (BizException e) {
            // 资源已删除或已无查看权：列表里过滤掉
            return false;
        }
    }

    /**
     * 获取所有活跃的锁（管理员）。
     */
    @GetMapping("/locks/all")
    public ApiResponse<List<LockView>> getAllLocks(HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        if (!platformAdmin(user)) {
            throw new BizException(403, "只有管理员可以查看所有锁");
        }
        List<ResourceLock> locks = collaborationService.getAllActiveLocks();
        return ApiResponse.ok(locks.stream().map(this::toLockView).collect(Collectors.toList()));
    }

    /**
     * 强制释放锁（管理员）。
     */
    @DeleteMapping("/locks/{type}/{id}/force")
    public ApiResponse<Void> forceUnlock(@PathVariable ResourceType type,
                                        @PathVariable Long id,
                                        HttpServletRequest httpReq) {
        SysUser user = requireUser(httpReq);
        if (!platformAdmin(user)) {
            throw new BizException(403, "只有管理员可以强制释放锁");
        }
        collaborationService.forceUnlock(type, id);
        if (businessAudit != null) businessAudit.business(null,null,user.getUsername(),"强制解除资源锁 " + type + " #" + id);
        return ApiResponse.ok(null);
    }

    private static java.util.Set<Long> visibleIds(List<com.aiops.repo.ResourceOwner> rows, SysUser user, boolean allOwners) {
        return rows.stream().filter(row -> allOwners || user.getUsername().equals(row.createdBy()))
            .map(com.aiops.repo.ResourceOwner::id).collect(java.util.stream.Collectors.toSet());
    }

    /** 平台治理身份：个人版没有管理员，遗留 ADMIN 数据也不给平台级权限。 */
    private boolean platformAdmin(SysUser user) {
        return configService == null ? user.isAdmin()
            : (!configService.personalMode() && user.isAdmin());
    }

    // DTO classes
    public static class TryLockRequest {
        @NotNull(message = "资源类型不能为空")
        private ResourceType resourceType;

        @NotNull(message = "资源 ID 不能为空")
        @Positive(message = "资源 ID 不合法")
        private Long resourceId;

        @NotBlank(message = "操作描述不能为空")
        @Size(max = 50, message = "操作描述最长50字符")
        private String action;

        public ResourceType getResourceType() { return resourceType; }
        public void setResourceType(ResourceType resourceType) { this.resourceType = resourceType; }
        public Long getResourceId() { return resourceId; }
        public void setResourceId(Long resourceId) { this.resourceId = resourceId; }
        public String getAction() { return action; }
        public void setAction(String action) { this.action = action; }
    }

    public record UnlockRequest(
            @NotNull(message = "资源类型不能为空")
            ResourceType resourceType,
            @NotNull(message = "资源 ID 不能为空")
            @Positive(message = "资源 ID 不合法")
            Long resourceId
    ) {}

    public record LockResult(
            boolean success,
            LockView currentLock
    ) {}

    public record LockView(
            Long id,
            String resourceType,
            Long resourceId,
            Long userId,
            String username,
            String action,
            Instant lockedAt,
            Instant expiresAt
    ) {}

    private LockView toLockView(ResourceLock lock) {
        return new LockView(
                lock.getId(),
                lock.getResourceType().name(),
                lock.getResourceId(),
                lock.getUserId(),
                lock.getUsername(),
                lock.getAction(),
                lock.getLockedAt(),
                lock.getExpiresAt()
        );
    }
}
