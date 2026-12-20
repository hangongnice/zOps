package com.aiops.security;

import com.aiops.mail.MailService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 护栏告警：把「有人在反复试探」从审计表里捞出来，主动报给管理员。
 *
 * <p>护栏挡命令，这个服务负责让它变成传感器。
 */
@Service
public class SecurityAlertService {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private static final Logger log = LoggerFactory.getLogger(SecurityAlertService.class);

    private static final Duration WINDOW = Duration.ofMinutes(10);
    private static final Duration DEDUP = Duration.ofHours(1);
    /** 单条高危操作的去重窗口：同一人同一命令 10 分钟内只报一次。 */
    private static final Duration HIGH_RISK_DEDUP = Duration.ofMinutes(10);
    private static final long REJECT_THRESHOLD = 5;
    private static final long HARD_THRESHOLD = 2;

    /** 高危操作去重表：operator + command → 上次通知时间。 */
    private final java.util.concurrent.ConcurrentHashMap<String, Instant> highRiskSeen =
        new java.util.concurrent.ConcurrentHashMap<>();

    private final AuditRepositories.AuditRepo auditRepo;
    private final AuditRepositories.SecurityAlertRepo alertRepo;
    private final NoticeService notice;
    private MailService mailService;
    private UserRepositories.UserRepo userRepo;

    public SecurityAlertService(AuditRepositories.AuditRepo auditRepo,
                                AuditRepositories.SecurityAlertRepo alertRepo,
                                NoticeService notice) {
        this.auditRepo = auditRepo;
        this.alertRepo = alertRepo;
        this.notice = notice;
    }

    @Autowired(required = false)
    public void setMailService(MailService mailService) {
        this.mailService = mailService;
    }

    @Autowired(required = false)
    public void setUserRepo(UserRepositories.UserRepo userRepo) {
        this.userRepo = userRepo;
    }

    /**
     * 单条高危操作实时告警：危险命令或硬底线被护栏拦下时立即通知管理员。
     *
     * <p>与定时扫描的「连续拦截」互补：这条不等到 5 分钟聚合窗口。
     * 失败只记日志，绝不影响审计写入。
     */
    public void notifyHighRisk(String operator, Long hostId, String command, String reason) {
        if (operator == null || operator.isBlank()) {
            return;
        }
        Instant now = Instant.now();
        String key = operator + "|" + (command == null ? "" : command);
        Instant last = highRiskSeen.get(key);
        if (last != null && now.isBefore(last.plus(HIGH_RISK_DEDUP))) {
            return;
        }
        highRiskSeen.put(key, now);
        // 防止内存无限增长：过期的键顺手清掉
        if (highRiskSeen.size() > 2000) {
            highRiskSeen.entrySet().removeIf(e -> now.isAfter(e.getValue().plus(HIGH_RISK_DEDUP)));
        }

        String cmd = command == null ? "" : command;
        if (cmd.length() > 120) {
            cmd = cmd.substring(0, 120) + "…";
        }
        String detail = (hostId == null ? "" : "主机 #" + hostId + " · ")
            + cmd + "（" + (reason == null || reason.isBlank() ? "被护栏拦截" : reason) + "）";

        SecurityAlert a = new SecurityAlert();
        a.setOperator(operator);
        a.setKind(SecurityAlert.KIND_HIGH_RISK);
        a.setHitCount(1);
        a.setDetail(detail.length() > 500 ? detail.substring(0, 500) : detail);
        a.setCreatedAt(now);
        alertRepo.save(a);

        String title = "安全告警：高危操作被拦截";
        String content = "账号「" + operator + "」执行了高危命令：" + detail;
        try {
            notice.pushTextToAdmins(title, content, "security");
        } catch (RuntimeException e) {
            log.warn("高危操作站内信发送失败：{}", e.getMessage());
        }
        notifyAdminsByMail(title, content, a.getId());
    }

    /** 每 5 分钟扫一次最近 10 分钟的审计。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 90_000)
    public void check() {
        Instant since = Instant.now().minus(WINDOW);
        scan(auditRepo.operatorsWithRejectsSince(since, REJECT_THRESHOLD),
            SecurityAlert.KIND_REPEATED_REJECT,
            "10 分钟内被护栏拦截 %d 次");
        scan(auditRepo.operatorsWithHardBlocksSince(since, HARD_THRESHOLD),
            SecurityAlert.KIND_HARD_BLOCK_PROBE,
            "10 分钟内试探硬底线命令 %d 次");
    }

    @Transactional
    public void scan(List<Object[]> rows, String kind, String format) {
        if (rows == null) {
            return;
        }
        for (Object[] row : rows) {
            String operator = String.valueOf(row[0]);
            long count = ((Number) row[1]).longValue();

            // 同一用户同一类型 1 小时内只报一次，避免刷屏
            if (alertRepo.existsByOperatorAndKindAndCreatedAtAfter(
                    operator, kind, Instant.now().minus(DEDUP))) {
                continue;
            }

            String detail = String.format(format, count);
            SecurityAlert a = new SecurityAlert();
            a.setOperator(operator);
            a.setKind(kind);
            a.setHitCount((int) count);
            a.setDetail(detail);
            a.setCreatedAt(Instant.now());
            alertRepo.save(a);

            String title = SecurityAlert.KIND_HARD_BLOCK_PROBE.equals(kind)
                ? "安全告警：硬底线试探" : "安全告警：护栏连续拦截";
            String content = "账号「" + operator + "」" + detail + "。详情见安全中心。";
            try {
                notice.pushTextToAdmins(title, content, "security");
            } catch (RuntimeException e) {
                log.warn("安全告警站内信发送失败：{}", e.getMessage());
            }
            notifyAdminsByMail(title, content, a.getId());
        }
    }

    private void notifyAdminsByMail(String title, String content, Long alertId) {
        if (mailService == null || userRepo == null) {
            return;
        }
        try {
            for (var u : userRepo.findAllByOrderByIdAsc()) {
                if (effectiveAdmin(u)) {
                    mailService.sendSecurityAlert(u.getId(), title, content, alertId);
                }
            }
        } catch (RuntimeException e) {
            log.warn("安全告警邮件发送失败：{}", e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<SecurityAlert> recent() {
        return alertRepo.findTop50ByOrderByCreatedAtDesc();
    }
}
