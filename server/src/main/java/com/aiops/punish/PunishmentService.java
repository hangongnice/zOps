package com.aiops.punish;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.PermissionMode;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 封禁与处罚：把高危操作的账号禁用或降权，支持到期自动解除。
 */
@Service
public class PunishmentService {

    private static final Logger log = LoggerFactory.getLogger(PunishmentService.class);
    private static final String LIMIT_MODE = "plan";

    private final UserRepositories.UserPunishmentRepo repo;
    private final UserRepositories.UserRepo userRepo;
    private final AuditQueryService audit;
    private TransactionTemplate releaseTransaction;

    public PunishmentService(UserRepositories.UserPunishmentRepo repo,
                             UserRepositories.UserRepo userRepo,
                             AuditQueryService audit) {
        this.repo = repo;
        this.userRepo = userRepo;
        this.audit = audit;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setTransactionManager(PlatformTransactionManager transactionManager) {
        releaseTransaction = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public List<UserPunishment> listActive() {
        return repo.findByActiveOrderByCreatedAtDesc(1);
    }

    /** 执行处罚：BAN=禁用登录，LIMIT=降为只读规划。 */
    @Transactional
    public UserPunishment punish(Long userId, String kind, Long hours, String reason, String operator) {
        return punish(userId, kind, hours, false, reason, operator);
    }

    @Transactional
    public UserPunishment punish(Long userId, String kind, Long hours, boolean permanent,
                                 String reason, String operator) {
        if (permanent ? hours != null : hours == null || hours < 1)
            throw new BizException(400, "请输入正整数小时，或明确选择永久限制");
        if (reason != null && reason.trim().length() > 500) throw new BizException(400, "限制原因不能超过 500 字");
        SysUser u = userRepo.lockById(userId)
            .orElseThrow(() -> new BizException(404, "账号不存在"));
        if (Integer.valueOf(SysUser.STATUS_RETIRED).equals(u.getStatus())) {
            throw new BizException(404, "账号不存在");
        }
        if (u.getUsername().equals(operator)) {
            throw new BizException(400, "无法限制当前登录的账号");
        }
        if (u.isAdmin()) {
            throw new BizException(400, "平台管理员账号不可直接限制");
        }
        if (!UserPunishment.KIND_BAN.equals(kind) && !UserPunishment.KIND_LIMIT.equals(kind)) {
            throw new BizException(400, "限制类型只能是封禁或降权");
        }

        // 已有生效中的同类限制时直接拒绝，避免叠加后无法恢复
        boolean already = repo.findByUserIdAndActive(userId, 1).stream()
            .anyMatch(p -> p.getKind().equals(kind));
        if (already) {
            throw new BizException(400, "该账号已有生效中的同类限制");
        }

        Instant now = Instant.now();
        UserPunishment p = new UserPunishment();
        p.setUserId(userId);
        p.setOperator(operator);
        p.setKind(kind);
        p.setReason(reason == null ? null : reason.trim());
        p.setStartAt(now);
        // 与数据库 DATETIME 范围一致。先比较再换算，避免超大小时数溢出。
        if (!permanent) {
            if (hours > Duration.between(now, Instant.parse("9999-12-31T23:59:59Z")).toHours())
                throw new BizException(400, "到期时间超出可保存范围");
            p.setExpireAt(now.plus(Duration.ofHours(hours)));
        }
        p.setActive(1);
        p.setCreatedAt(now);

        if (UserPunishment.KIND_BAN.equals(kind)) {
            p.setPrevValue(String.valueOf(u.getStatus()));
            u.setStatus(0);
        } else {
            p.setPrevValue(u.getMaxPermissionMode());
            u.setMaxPermissionMode(LIMIT_MODE);
        }
        userRepo.save(u);
        repo.save(p);
        audit.record(null, operator,
                "[账号限制] " + kind + " 目标账号 #" + userId
                        + (permanent ? " 永久" : " 时长 " + hours + " 小时") + " 已生效",
                CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
        log.info("管理员 {} 对 {} 执行处罚 {}", operator, u.getUsername(), kind);
        return p;
    }

    /** 提前解除处罚，并恢复处罚前的状态。 */
    @Transactional
    public void revoke(Long id, String operator) {
        release(id, operator);
    }

    /** 每分钟检查到期处罚并自动解除。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void tick() {
        expireDue(Instant.now());
    }

    void expireDue(Instant now) {
        List<UserPunishment> expired = repo.findByActiveAndExpireAtLessThanEqual(1, now);
        for (UserPunishment p : expired) {
            try {
                // 定时方法的自调用不会经过 @Transactional 代理。每条处罚单独开启
                // 事务，让处罚和账号状态一起提交，并使行锁持续到本次恢复完成。
                if (releaseTransaction != null) {
                    releaseTransaction.executeWithoutResult(status -> release(p.getId(), "system"));
                } else {
                    release(p.getId(), "system");
                }
            } catch (RuntimeException e) {
                log.warn("自动解除处罚失败 id={}：{}", p.getId(), e.getMessage());
            }
        }
    }

    private void release(Long id, String operator) {
        // 与新建处罚和账号管理一致，先锁账号，再锁限制记录。
        Long target = repo.ownerOf(id).orElseThrow(() -> new BizException(404, "账号限制记录不存在"));
        SysUser u = userRepo.lockById(target).orElse(null);
        UserPunishment p = repo.lockById(id)
            .orElseThrow(() -> new BizException(404, "账号限制记录不存在"));
        if (!Integer.valueOf(1).equals(p.getActive())) {
            return;
        }
        // 锁定读取看到最新状态，防止与删除并发时把旧实体写回去恢复账号。
        if (u != null && !Integer.valueOf(SysUser.STATUS_RETIRED).equals(u.getStatus())) {
            if (UserPunishment.KIND_BAN.equals(p.getKind())) {
                if (Integer.valueOf(0).equals(u.getStatus())) {
                    u.setStatus(parsePrevStatus(p));
                }
            } else if (UserPunishment.KIND_LIMIT.equals(p.getKind()) && LIMIT_MODE.equals(u.getMaxPermissionMode())) {
                PermissionMode previous = PermissionMode.fromWire(p.getPrevValue());
                u.setMaxPermissionMode((previous == null ? PermissionMode.DEFAULT : previous).wire());
            }
            userRepo.save(u);
        }
        p.setActive(0);
        repo.save(p);
        audit.record(null, operator,
                "[账号限制] 解除 " + p.getKind() + " 目标账号 #" + target
                        + (p.getExpireAt() == null ? " 永久" : " 原到期时间 " + p.getExpireAt()) + " 已解除",
                CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
        log.info("处罚 {} 已由 {} 解除", p.getId(), operator);
    }

    /**
     * 恢复封禁前的账号状态。prevValue 来自库里的字符串，格式异常（脏数据 / 手工改库）
     * 不能让 release 抛异常 —— 那样 tick() 会每分钟重试、每分钟失败，
     * 这条处罚永远解除不了。解析失败按默认正常状态恢复并留下告警日志。
     */
    private int parsePrevStatus(UserPunishment p) {
        if (p.getPrevValue() == null || p.getPrevValue().isBlank()) {
            return 1;
        }
        try {
            return Integer.parseInt(p.getPrevValue().trim());
        } catch (NumberFormatException e) {
            log.warn("处罚 {} 的 prevValue 无法解析（{}），按默认状态 1 恢复",
                p.getId(), p.getPrevValue());
            return 1;
        }
    }
}
