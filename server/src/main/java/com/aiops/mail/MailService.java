package com.aiops.mail;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.Executors;

/** 邮件的总开关、配置解析、收件人解析与异步发送。 */
@Service
public class MailService {
    public static final java.util.List<String> EVENTS = java.util.List.of("alert", "inspection", "security");

    public java.util.List<String> enabledEvents(Long userId) {
        return EVENTS.stream().filter(event -> eventEnabled(userId, event)).toList();
    }

    private boolean eventEnabled(Long userId, String event) {
        return event == null || !"false".equalsIgnoreCase(config.get(SystemConfigService.userMailEventKey(userId, event)).trim());
    }

    private static final Logger log = LoggerFactory.getLogger(MailService.class);

    private final SystemConfigService config;
    private final SecurityService security;
    private final MailSender sender;
    private final UserRepositories.UserRepo userRepo;

    /** 邮件发送独立线程池：SMTP 慢不能阻塞巡检与请求。 */
    private final java.util.concurrent.ScheduledExecutorService pool = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "mail-sender");
        t.setDaemon(true);
        return t;
    });

    public MailService(SystemConfigService config, SecurityService security,
                       MailSender sender, UserRepositories.UserRepo userRepo) {
        this.config = config;
        this.security = security;
        this.sender = sender;
        this.userRepo = userRepo;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.host.HostService hosts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.AlertRepositories.OpsAlertRepo alerts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.InspectRepositories.InspectionRunRepo runs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.InspectRepositories.InspectionPolicyRepo policies;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.AuditRepositories.SecurityAlertRepo securityAlerts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;
    private MailOutboxRepo outbox;
    private final java.util.concurrent.atomic.AtomicBoolean draining = new java.util.concurrent.atomic.AtomicBoolean();

    @org.springframework.beans.factory.annotation.Autowired
    public void setOutbox(MailOutboxRepo outbox) { this.outbox = outbox; }

    public boolean globallyEnabled() {
        return "true".equalsIgnoreCase(config.get(SystemConfigService.KEY_MAIL_ENABLED).trim());
    }

    /** 读取并解密当前 SMTP 配置。 */
    public MailConfiguration configuration() {
        String secret = decryptSecret(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET));
        int port;
        try {
            port = Integer.parseInt(config.get(SystemConfigService.KEY_MAIL_SMTP_PORT).trim());
        } catch (RuntimeException e) {
            port = 465;
        }
        return new MailConfiguration(
            config.get(SystemConfigService.KEY_MAIL_SMTP_HOST).trim(),
            port,
            config.get(SystemConfigService.KEY_MAIL_SMTP_SSL).trim(),
            config.get(SystemConfigService.KEY_MAIL_FROM_ADDRESS).trim(),
            secret,
            config.get(SystemConfigService.KEY_MAIL_DEFAULT_RECIPIENT).trim());
    }

    /** 调用方须持有共享设置锁，校验即将写入的值而非进程缓存。 */
    public boolean completeForWrite(java.util.Map<String, String> values) {
        java.util.function.Function<String, String> value = key -> values.containsKey(key)
            ? values.get(key) : config.lockedValue(key);
        String host = value.apply(SystemConfigService.KEY_MAIL_SMTP_HOST);
        String from = value.apply(SystemConfigService.KEY_MAIL_FROM_ADDRESS);
        String secret = decryptSecret(value.apply(SystemConfigService.KEY_MAIL_FROM_SECRET));
        return new MailConfiguration(host, 0, "", from, secret, "").complete();
    }

    private String decryptSecret(String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.isBlank()) return "";
        try {
            return security.decrypt(raw);
        } catch (RuntimeException e) {
            log.warn("邮件授权码解密失败：{}", e.getMessage());
            return "";
        }
    }

    /** 是否配置齐全且总开关打开。 */
    public boolean ready() {
        return globallyEnabled() && configuration().complete();
    }

    /**
     * 发给某个用户。
     *
     * <p>没单独配置过通知邮箱时回落到账号邮箱（注册时填的就是它，别让人再填第二遍）；
     * 开关默认开启，只有用户显式关掉才不发——巡检是用户自己建的，异常结果应该主动送达。
     * 全局邮件开关关着、或确实没有可用地址时静默跳过，不打扰。
     */
    public void sendToUser(Long userId, String subject, String body) {
        sendToUser(userId, null, subject, body);
    }

    public void sendToUser(Long userId, String event, String subject, String body) {
        enqueue(userId, event, subject, body, event == null ? "ACCOUNT" : null, null, null);
    }

    public void sendToUserForHost(Long userId, String event, String subject, String body,
                                  String sourceType, Long sourceId, com.aiops.host.Host host) {
        if (sourceId == null || host == null || host.getId() == null) return;
        enqueue(userId, event, subject, body, sourceType, sourceId, host);
    }

    public void sendSecurityAlert(Long userId, String subject, String body, Long sourceId) {
        if (sourceId != null) enqueue(userId, "security", subject, body, "SECURITY", sourceId, null);
    }

    private void enqueue(Long userId, String event, String subject, String body, String sourceType,
                         Long sourceId, com.aiops.host.Host host) {
        if (userId == null || !globallyEnabled() || !eventEnabled(userId, event)) {
            return;
        }
        var user = userRepo.findById(userId).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return;
        }
        String enabledRaw = config.get(SystemConfigService.userMailEnabledKey(userId)).trim();
        boolean wants = enabledRaw.isEmpty() || "true".equalsIgnoreCase(enabledRaw);
        String configuredAddr = config.get(SystemConfigService.userMailAddressKey(userId)).trim();
        String addr = !configuredAddr.isEmpty() ? configuredAddr
            : (user.getEmail() == null ? "" : user.getEmail().trim());
        if (!wants || addr.isBlank()) {
            return;
        }
        // SMTP 尚未配齐时仍入队；调度器等待配置恢复，不消耗重试次数。
        MailOutbox job = new MailOutbox();
        job.userId = userId;
        job.eventType = event;
        job.sourceType = sourceType;
        job.sourceId = sourceId;
        if (host != null) {
            job.sourceHostId = host.getId();
            job.sourceTeamId = host.getTeamId();
            job.sourceHostOwner = host.getCreatedBy();
        }
        job.subjectEnc = security.encrypt(subject);
        job.bodyEnc = security.encrypt(body);
        outbox.save(job); // 入库成功后才返回；进程退出不丢待发邮件。
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 5000, initialDelay = 10000)
    public void dispatchPending() {
        if (!draining.compareAndSet(false, true)) return;
        try {
            pool.execute(() -> {
                try { drainPending(); }
                catch (RuntimeException e) { log.error("邮件队列处理失败", e); }
                finally { draining.set(false); }
            });
        } catch (RuntimeException e) { draining.set(false); throw e; }
    }

    // 单进程部署，同一批次串行处理；SMTP 成功但落库前崩溃可能重复投递。
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.DistributedLeaseService leases;

    synchronized void drainPending() {
        if (!ready()) return;
        if (leases == null) { deliverPending(null); return; }
        leases.reserveWork("mail:outbox").ifPresent(lease -> {
            try { leases.runWhileOwned(lease, () -> { deliverPending(lease); return null; }); }
            finally { leases.releaseWork(lease); }
        });
    }

    private void deliverPending(com.aiops.config.DistributedLeaseService.LeaseHandle lease) {
        for (MailOutbox job : outbox.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(
                "PENDING", java.time.Instant.now())) {
            if (!ready()) return;
            if (lease != null) leases.requireWorkLease(lease);
            var user = userRepo.findById(job.userId).orElse(null);
            String wants = config.get(SystemConfigService.userMailEnabledKey(job.userId)).trim();
            String addr = config.get(SystemConfigService.userMailAddressKey(job.userId)).trim();
            if (addr.isEmpty() && user != null && user.getEmail() != null) addr = user.getEmail().trim();
            String reason = user == null || !Integer.valueOf(1).equals(user.getStatus()) ? "账号不存在或已停用"
                : "false".equalsIgnoreCase(wants) || !eventEnabled(job.userId, job.eventType) ? "邮件通知已关闭"
                : addr.isBlank() ? "收件地址为空" : sourceCancellationReason(job, user);
            if (reason != null) {
                job.status = "CANCELLED"; job.cancelReason = reason;
                job.finishedAt = java.time.Instant.now(); outbox.save(job); continue;
            }
            if (job.attempts >= 3) {
                job.status = "FAILED"; job.finishedAt = java.time.Instant.now(); outbox.save(job); continue;
            }
            job.attempts++;
            job.nextAttemptAt = java.time.Instant.now().plusSeconds(120);
            outbox.save(job); // 先持久化尝试次数，崩溃后有界恢复。
            try {
                sender.send(configuration(), addr, security.decrypt(job.subjectEnc), security.decrypt(job.bodyEnc));
                job.status = "SENT"; job.finishedAt = java.time.Instant.now();
            } catch (RuntimeException e) {
                if (job.attempts >= 3) { job.status = "FAILED"; job.finishedAt = java.time.Instant.now(); }
                else job.nextAttemptAt = java.time.Instant.now().plusSeconds(job.attempts == 1 ? 5 : 30);
                log.warn("邮件投递失败 job={} attempt={}", job.id, job.attempts);
            }
            outbox.save(job);
        }
    }

    /** 数据库故障不转成撤权：异常向上抛出，队列保持待重试。 */
    private String sourceCancellationReason(MailOutbox job, com.aiops.user.SysUser user) {
        if (job.sourceType == null) return "旧邮件缺少来源，无法确认权限";
        if ("ACCOUNT".equals(job.sourceType)) return null;
        if ("SECURITY".equals(job.sourceType)) {
            if (securityAlerts == null || identity == null) throw new IllegalStateException("安全告警鉴权不可用");
            if (job.sourceId == null || securityAlerts.findById(job.sourceId).isEmpty()) return "安全告警已不存在";
            return identity.isPlatformAdmin(user) ? null : "账号已无安全告警查看权限";
        }
        if (!"ALERT".equals(job.sourceType) && !"INSPECTION".equals(job.sourceType)) return "邮件来源未知";
        if (hosts == null || alerts == null || runs == null || policies == null) throw new IllegalStateException("邮件来源鉴权不可用");
        if (job.sourceId == null || job.sourceHostId == null) return "邮件来源不完整";
        if ("ALERT".equals(job.sourceType)) {
            var alert = alerts.findById(job.sourceId).orElse(null);
            if (alert == null || !java.util.Objects.equals(alert.getHostId(), job.sourceHostId)) return "告警已不存在";
            if (com.aiops.alert.OpsAlert.SCOPE_PERSONAL.equals(alert.getAlertScope())
                    && !java.util.Objects.equals(alert.getScopeOwnerId(), user.getId())) return "账号已无告警查看权限";
            if (com.aiops.alert.OpsAlert.SCOPE_TEAM.equals(alert.getAlertScope())
                    && !java.util.Objects.equals(alert.getScopeTeamId(), job.sourceTeamId)) return "告警范围已变化";
        } else {
            var run = runs.findById(job.sourceId).orElse(null);
            if (run == null || !java.util.Objects.equals(run.getHostId(), job.sourceHostId)) return "巡检记录已不存在";
            var policy = policies.findById(run.getPolicyId()).orElse(null);
            if (policy == null || !java.util.Objects.equals(policy.getCreatedBy(), user.getUsername())) return "巡检策略已不存在或归属已变化";
        }
        var host = hosts.find(job.sourceHostId).orElse(null);
        if (host == null) return "主机已不存在";
        if (!java.util.Objects.equals(job.sourceTeamId, host.getTeamId())
                || !java.util.Objects.equals(job.sourceHostOwner, host.getCreatedBy())) return "主机归属已变化";
        try { hosts.assertCanView(host, user.getUsername()); }
        catch (BizException e) { if (e.getCode() == 403 || e.getCode() == 404) return "账号已无主机查看权限"; throw e; }
        return null;
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() { pool.shutdownNow(); }

    /**
     * 直接发给指定地址（注册验证码用，收件人还未注册）。
     * 同步发送，失败抛业务异常，让注册页能提示用户。
     */
    public void sendToAddress(String to, String subject, String body) {
        if (to == null || to.isBlank()) {
            throw new BizException(400, "请填写邮箱");
        }
        if (!ready()) {
            throw new BizException(400, "邮件服务尚未配置，请联系管理员");
        }
        try {
            sender.send(configuration(), to.trim(), subject, body);
        } catch (RuntimeException e) {
            throw new BizException(400, "邮件发送失败：" + rootMessage(e));
        }
    }

    /** 同步测试发送：失败直接把原因抛给界面。 */
    public void sendTest(String to) {        if (to == null || to.isBlank()) {
            throw new BizException(400, "请填写收件地址");
        }
        if (!globallyEnabled()) {
            throw new BizException(400, "邮件总开关未开启");
        }
        MailConfiguration cfg = configuration();
        if (!cfg.complete()) {
            throw new BizException(400, "SMTP 配置不完整，请填写服务器、发件邮箱和授权码");
        }
        try {
            sender.send(cfg, to.trim(),
                "智维 · 邮件通知测试",
                "本邮件为系统邮件通知功能测试。收到本邮件即表示发件配置已生效。");
        } catch (RuntimeException e) {
            throw new BizException(400, "发送失败：" + rootMessage(e));
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return m == null || m.isBlank() ? cur.getClass().getSimpleName() : m;
    }
}
