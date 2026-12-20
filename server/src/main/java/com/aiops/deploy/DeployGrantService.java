package com.aiops.deploy;

import com.aiops.common.BizException;
import com.aiops.repo.TaskRepositories;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** 部署权限的申请、审批、收回与有效性判定。 */
@Service
public class DeployGrantService {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.UserRepositories.UserRepo users;

    /** 资产归属与团队角色判定所需：可选注入，单测里不装配时退回旧口径。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.HostRepositories.HostRepo hosts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.team.TeamService teams;

    private final TaskRepositories.DeployGrantRepo repo;
    private com.aiops.config.SystemConfigService config;

    /**
     * 审批用的 EntityManager：审批动作靠它做「带状态条件的更新」。
     *
     * <p>刻意用 @PersistenceContext 而不是构造器注入：容器里没有 EntityManager 这个 bean，
     * 只有这个注解读得懂（拿到的是事务内共享的那个代理）。
     */
    @PersistenceContext
    private EntityManager em;

    public DeployGrantService(TaskRepositories.DeployGrantRepo repo) {
        this.repo = repo;
    }

    /** 可选注入：单测里不装配配置服务时，按「未开启按资产授权」处理。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConfig(com.aiops.config.SystemConfigService config) {
        this.config = config;
    }

    /** 单测用：不启动容器时手动塞一个假的 EntityManager（生产环境由容器注入）。 */
    void setEntityManager(EntityManager em) {
        this.em = em;
    }

    /** 当前是否持有有效的部署授权。 */
    @Transactional(readOnly = true)
    public boolean hasValidGrant(Long userId) {
        if (userId == null) {
            return false;
        }
        Instant now = Instant.now();
        return repo.findByUserIdAndStatus(userId, DeployGrant.STATUS_APPROVED).stream()
            .anyMatch(g -> g.isValidAt(now));
    }

    /**
     * 该账号此刻是否仍「在使用状态」：存在、未被停用。
     *
     * <p>WebSocket 这类长连接不会重新登录，撤权/禁用之后必须靠每次动作重读库里状态，
     * 否则一条早就该断的连接还能继续执行命令。
     */
    @Transactional(readOnly = true)
    public boolean isActiveAccount(Long userId) {
        if (userId == null || users == null) {
            return false;
        }
        return users.findById(userId)
            .map(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElse(false);
    }

    /** 该账号当前是否可执行变更（不带具体资产）：只判断账号本身仍有效。 */
    @Transactional(readOnly = true)
    public boolean canMakeChanges(com.aiops.user.SysUser user) {
        if (user == null) {
            return false;
        }
        // 用库里的当前状态，而不是可能过期的调用方对象
        return isActiveAccount(user.getId());
    }

    /** 按主机判定。 */
    @Transactional(readOnly = true)
    public boolean canMakeChanges(com.aiops.user.SysUser user, Long hostId) {
        return canWriteHost(user, hostId);
    }

    /** 只有 userId 时的按主机判定（WebSocket 线程里没有 SysUser 实体）。 */
    @Transactional(readOnly = true)
    public boolean canMakeChanges(Long userId, Long hostId) {
        if (!isActiveAccount(userId) || hostId == null) {
            return false;
        }
        return canWriteHost(users.findById(userId).orElse(null), hostId);
    }

    /**
     * 单台资产的写权限。
     *
     * <p>判定顺序刻意是「先看团队，再看个人」：
     * <ul>
     *   <li>主机挂在团队下（teamId 非空）：只由该团队<b>当前</b>成员角色决定。
     *       即使是创建人，被降级成 READONLY 或被移出团队之后也不能再写 ——
     *       否则「撤权」对创建人无效。</li>
     *   <li>个人资产（无团队）：个人版只允许创建人本人；团队版按创建人 + 团队管理员。</li>
     * </ul>
     * 平台管理员不是通行证，团队内的 ADMIN 也只对本团队有效。
     */
    @Transactional(readOnly = true)
    public boolean canWriteHost(com.aiops.user.SysUser user, Long hostId) {
        if (user == null || hostId == null) {
            return false;
        }
        if (!isActiveAccount(user.getId())) {
            return false;
        }
        if (hosts == null) {
            // 依赖没装配就是配置错误：宁可拒绝，也不能悄悄放行所有资产
            return false;
        }
        com.aiops.host.Host host = hosts.findById(hostId).orElse(null);
        if (host == null) {
            return false;
        }
        boolean personal = config != null && config.personalMode();

        if (host.getTeamId() != null) {
            // 团队资产：团队角色主导。个人版忽略团队关系，只认创建人
            if (personal) {
                return host.getCreatedBy() != null && host.getCreatedBy().equals(user.getUsername());
            }
            if (teams == null) {
                return false;
            }
            return teams.getUserRoleInTeam(host.getTeamId(), user.getId())
                .map(r -> r == com.aiops.team.TeamRole.ADMIN || r == com.aiops.team.TeamRole.OPERATOR)
                .orElse(false);
        }

        if (host.getCreatedBy() != null && host.getCreatedBy().equals(user.getUsername())) {
            return true;
        }
        return false;
    }

    /** 指定的授权是否覆盖这台主机（历史记录查询用，不再参与写权限判定）。 */
    @Transactional(readOnly = true)
    public boolean hasValidGrantFor(Long userId, Long hostId) {
        if (userId == null) {
            return false;
        }
        Instant now = Instant.now();
        return repo.findByUserIdAndStatus(userId, DeployGrant.STATUS_APPROVED).stream()
            .anyMatch(g -> g.isValidAt(now) && g.covers(hostId));
    }

    /**
     * 按一组主机判定：必须每一台都可写。
     *
     * <p>一次命令可能打到多台主机（批量终端、资源对象会话），
     * 只要有一台不在权限内就拒绝 —— 不能因为在 A 团队可写就放行 B 团队的机器。
     */
    @Transactional(readOnly = true)
    public boolean canMakeChanges(com.aiops.user.SysUser user,
                                  java.util.Collection<Long> hostIds) {
        if (user == null) {
            return false;
        }
        if (hostIds == null || hostIds.isEmpty()) {
            // 没有具体资产就不谈「写这台机器」；调用方应传主机
            return false;
        }
        return hostIds.stream().allMatch(h -> canWriteHost(user, h));
    }

    /** 提交申请；已有待审记录时直接返回那条，避免重复排队。 */
    @Transactional
    public DeployGrant request(Long userId, String purpose, String planText) {
        return request(userId, purpose, planText, null, null, null);
    }

    @Transactional
    public DeployGrant request(Long userId, String purpose, String planText,
                               Instant requestedStart, Integer requestedHours) {
        return request(userId, purpose, planText, requestedStart, requestedHours, null);
    }

    /**
     * @param hostIds 授权范围；null / 空表示「该用户全部主机」
     */
    @Transactional
    public DeployGrant request(Long userId, String purpose, String planText,
                               Instant requestedStart, Integer requestedHours,
                               java.util.Collection<Long> hostIds) {
        if (purpose == null || purpose.isBlank()) {
            throw new BizException(400, "请填写申请用途");
        }
        if (purpose.length() > 500) {
            throw new BizException(400, "申请用途不能超过 500 字");
        }
        List<DeployGrant> pending = repo.findByUserIdAndStatus(userId, DeployGrant.STATUS_PENDING);
        if (!pending.isEmpty()) {
            return pending.get(0);
        }
        DeployGrant g = new DeployGrant();
        g.setUserId(userId);
        g.setStatus(DeployGrant.STATUS_PENDING);
        g.setPurpose(purpose.trim());
        g.setPlanText(planText);
        g.setRequestedStart(requestedStart);
        g.setRequestedHours(requestedHours);
        g.setRequestedAt(Instant.now());
        applyScope(g, hostIds);
        return repo.save(g);
    }

    /** 申请时记录授权范围；不选主机 = 全部主机（保持原来的轻量用法）。 */
    private static void applyScope(DeployGrant g, java.util.Collection<Long> hostIds) {
        if (hostIds == null || hostIds.isEmpty()) {
            g.setScope("ALL");
            g.setHostIds(null);
            return;
        }
        String csv = hostIds.stream()
            .filter(java.util.Objects::nonNull)
            .distinct()
            .map(String::valueOf)
            .collect(java.util.stream.Collectors.joining(","));
        g.setScope(csv.isEmpty() ? "ALL" : "HOSTS");
        g.setHostIds(csv.isEmpty() ? null : csv);
    }

    @Transactional(readOnly = true)
    public List<DeployGrant> mine(Long userId) {
        return repo.findByUserIdOrderByRequestedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public List<DeployGrant> pending() {
        return repo.findByStatusOrderByRequestedAtDesc(DeployGrant.STATUS_PENDING);
    }

    @Transactional(readOnly = true)
    public List<DeployGrant> listByStatus(String status) {
        return repo.findByStatusOrderByRequestedAtDesc(status);
    }

    /**
     * 批准。expiresAt 为 null 表示永久。
     *
     * <p>落库走「带状态条件的 UPDATE」（只影响 status 仍是 PENDING 的行），
     * 不再是「先查后写」：两个管理员同时处理同一条申请时，先提交的那次会命中，
     * 后提交的那次受影响行数为 0，直接拿到明确的「已经处理过了」，
     * 不会把自己的决定（包括 expiresAt）静默盖在先提交方的结果上。
     */
    @Transactional
    public DeployGrant approve(Long id, String reviewer, Instant expiresAt) {
        Instant now = Instant.now();
        int changed = em.createQuery(
                "update DeployGrant g set g.status = :status, g.reviewedBy = :reviewer, "
                    + "g.reviewedAt = :now, g.expiresAt = :expires, g.updatedAt = :now "
                    + "where g.id = :id and g.status = :pending")
            .setParameter("status", (Object) DeployGrant.STATUS_APPROVED)
            .setParameter("reviewer", (Object) reviewer)
            .setParameter("now", (Object) now)
            .setParameter("expires", (Object) expiresAt)
            .setParameter("id", (Object) id)
            .setParameter("pending", (Object) DeployGrant.STATUS_PENDING)
            .executeUpdate();
        if (changed == 0) {
            throw alreadyHandled(id);
        }
        return require(id);
    }

    /** 拒绝；note 记入审批意见。并发语义与 approve 一致。 */
    @Transactional
    public DeployGrant reject(Long id, String reviewer, String note) {
        Instant now = Instant.now();
        int changed = em.createQuery(
                "update DeployGrant g set g.status = :status, g.reviewedBy = :reviewer, "
                    + "g.reviewedAt = :now, g.reviewNote = :note, g.updatedAt = :now "
                    + "where g.id = :id and g.status = :pending")
            .setParameter("status", (Object) DeployGrant.STATUS_REJECTED)
            .setParameter("reviewer", (Object) reviewer)
            .setParameter("now", (Object) now)
            .setParameter("note", (Object) note)
            .setParameter("id", (Object) id)
            .setParameter("pending", (Object) DeployGrant.STATUS_PENDING)
            .executeUpdate();
        if (changed == 0) {
            throw alreadyHandled(id);
        }
        return require(id);
    }

    /**
     * 条件更新没命中时的两种可能：申请不存在（404），或者已经被别人处理过（400）。
     *
     * <p>区分这两者是为了让「重复点击批准」得到一句人话，而不是一句「找不到」。
     */
    private BizException alreadyHandled(Long id) {
        return repo.findById(id).isEmpty()
            ? new BizException(404, "找不到这条申请")
            : new BizException(400, "这条申请已经处理过了");
    }

    /**
     * 收回已批准的授权。
     *
     * <p>同样走带状态条件的 UPDATE：两个管理员同时点「收回 / 批准」时，
     * 只有一个能命中，另一个拿到明确的错误，不会把状态互相盖掉。
     */
    @Transactional
    public DeployGrant revoke(Long id, String reviewer) {
        Instant now = Instant.now();
        int changed = em.createQuery(
                "update DeployGrant g set g.status = :status, g.reviewedBy = :reviewer, "
                    + "g.reviewedAt = :now, g.updatedAt = :now "
                    + "where g.id = :id and g.status = :approved")
            .setParameter("status", (Object) DeployGrant.STATUS_REVOKED)
            .setParameter("reviewer", (Object) reviewer)
            .setParameter("now", (Object) now)
            .setParameter("id", (Object) id)
            .setParameter("approved", (Object) DeployGrant.STATUS_APPROVED)
            .executeUpdate();
        if (changed == 0) {
            if (repo.findById(id).isEmpty()) {
                throw new BizException(404, "找不到这条申请");
            }
            throw new BizException(400, "只有已批准的授权可以收回");
        }
        return require(id);
    }

    /** 管理员直接授予，跳过申请流程。 */
    @Transactional
    public DeployGrant grantDirectly(Long userId, String purpose, String reviewer, Instant expiresAt) {
        DeployGrant g = new DeployGrant();
        g.setUserId(userId);
        g.setStatus(DeployGrant.STATUS_APPROVED);
        g.setPurpose(purpose == null || purpose.isBlank() ? "管理员直接授予" : purpose.trim());
        g.setRequestedAt(Instant.now());
        g.setReviewedBy(reviewer);
        g.setReviewedAt(Instant.now());
        g.setExpiresAt(expiresAt);
        return repo.save(g);
    }

    /** 当前持有有效授权的用户 id（去重），供管理台显示状态。 */
    @Transactional(readOnly = true)
    public List<Long> validUserIds() {
        Instant now = Instant.now();
        return repo.findByStatusOrderByRequestedAtDesc(DeployGrant.STATUS_APPROVED).stream()
            .filter(g -> g.isValidAt(now))
            .map(DeployGrant::getUserId)
            .distinct()
            .toList();
    }

    /**
     * 收回某个用户的全部有效授权，返回收回条数。
     *
     * <p>一条带条件的批量 UPDATE（只命中仍处于已批准且未过期的行），
     * 与逐条「先查后写」相比，既不会在并发下把别人刚批准的那条盖掉，
     * 也不会因为读到的旧快照把已过期的行一起收掉。
     */
    @Transactional
    public int revokeAllForUser(Long userId, String reviewer) {
        Instant now = Instant.now();
        return em.createQuery(
                "update DeployGrant g set g.status = :status, g.reviewedBy = :reviewer, "
                    + "g.reviewedAt = :now, g.updatedAt = :now "
                    + "where g.userId = :userId and g.status = :approved "
                    + "and (g.expiresAt is null or g.expiresAt > :now)")
            .setParameter("status", (Object) DeployGrant.STATUS_REVOKED)
            .setParameter("reviewer", (Object) reviewer)
            .setParameter("now", (Object) now)
            .setParameter("userId", (Object) userId)
            .setParameter("approved", (Object) DeployGrant.STATUS_APPROVED)
            .executeUpdate();
    }

    private DeployGrant require(Long id) {
        return repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这条申请"));
    }
}
