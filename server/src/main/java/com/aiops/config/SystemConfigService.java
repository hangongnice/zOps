package com.aiops.config;

import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.common.BizException;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** 系统配置的读写与默认值。执行线程池见 {@link ExecutionConfig}。 */
@Service
public class SystemConfigService {
    private static final Logger log = LoggerFactory.getLogger(SystemConfigService.class);
    public static final String KEY_SYSTEM_NAME = "system.name";
    public static final String KEY_SHORT_NAME = "system.short_name";
    public static final String KEY_LOGO_EMOJI = "system.logo_emoji";
    public static final String KEY_LOGO_TYPE = "system.logo_type";
    public static final String KEY_LOGO_FILE = "system.logo_file";
    public static final String KEY_APPROVAL_MODE = "agent.approval_mode";
    /** 团队版是否开启「全自动完全放行」功能（默认关闭；开启后仍需平台管理员按账号审批开放）。 */
    public static final String KEY_TEAM_FULL_AUTO_ENABLED = "agent.team_full_auto_enabled";
    public static final String KEY_AUTO_CHOOSE_ENABLED = "agent.auto_choose_enabled";
    public static final String KEY_AUTO_CHOOSE_SECONDS = "agent.auto_choose_seconds";
    public static final String KEY_REGISTRATION_ENABLED = "system.registration_enabled";
    public static final String KEY_PERSONAL_REGISTRATION_ENABLED = "system.personal_registration_enabled";
    public static final String KEY_TEAM_PORTAL_ENABLED = "system.team_portal_enabled";
    public static final String KEY_TEAM_PORTAL_URL = "system.team_portal_url";
    /** 注册时是否强制邮箱验证码验证。默认关闭：未配置 SMTP 时开启会让注册不可用。 */
    public static final String KEY_REGISTRATION_EMAIL_VERIFY = "system.registration_email_verify";
    public static final String KEY_MAIL_ENABLED = "mail.enabled";
    public static final String KEY_MAIL_SMTP_HOST = "mail.smtp_host";
    public static final String KEY_MAIL_SMTP_PORT = "mail.smtp_port";
    public static final String KEY_MAIL_SMTP_SSL = "mail.smtp_ssl";
    public static final String KEY_MAIL_FROM_ADDRESS = "mail.from_address";
    public static final String KEY_MAIL_FROM_SECRET = "mail.from_secret";
    public static final String KEY_MAIL_DEFAULT_RECIPIENT = "mail.default_recipient";
    public static final String KEY_MAIL_CODE_SUBJECT = "mail.code_subject";
    public static final String KEY_MAIL_CODE_BODY = "mail.code_body";

    // ---- 轻堡垒机能力开关 ----
    // 默认全部关闭：这套系统主要是给个人用的，这些是企业/合规场景才需要的管控。
    // 管理员在「用户权限」页显式开启后才生效。
    /** 终端会话录像。 */
    public static final String KEY_FORTRESS_RECORDING = "fortress.recording_enabled";
    /** 在线会话列表 + 强制断开。 */
    public static final String KEY_FORTRESS_LIVE_SESSIONS = "fortress.live_sessions_enabled";
    /** 会话时长 / 时段限制。 */
    public static final String KEY_FORTRESS_SESSION_LIMITS = "fortress.session_limits_enabled";
    /** 单次终端最长分钟数，0 = 不限制。 */
    public static final String KEY_FORTRESS_SESSION_MAX_MINUTES = "fortress.session_max_minutes";
    /** 允许使用终端的时间段，格式 "8-20"；"0-24" = 不限制。 */
    public static final String KEY_FORTRESS_ALLOWED_HOURS = "fortress.allowed_hours";
    /**
     * 运行模式：personal = 个人版（不区分管理员/运维，单人一句话说清）；
     * enterprise = 团队版（所有者管理平台，成员按团队授权）；空 = 尚未完成选择。
     */
    public static final String KEY_DEPLOYMENT_MODE = "system.deployment_mode";
    /** 部署授权按资产（主机）限定范围。 */
    public static final String KEY_FORTRESS_ASSET_SCOPE = "fortress.asset_scope_enabled";
    /** 文件传输（SFTP 上传 / 下载）。 */
    public static final String KEY_FORTRESS_SFTP = "fortress.sftp_enabled";
    /**
     * 部署模式是否需要管理员审批。
     *
     * <p>默认关闭：个人/课程场景下，普通用户切到部署模式会用安全护栏和
     * 「危险命令逐条确认」兜底，不必再等一个管理员点批准。需要企业式审批时
     * 把它打开，原有的申请/批准/按资产限定都会重新生效。
     */
    public static final String KEY_DEPLOY_GRANT_REQUIRED = "fortress.deploy_grant_required";

    private static final Map<String, String> DEFAULTS = Map.ofEntries(
        Map.entry(KEY_SYSTEM_NAME, "zOps · 智维 AI 服务器运维平台"),
        Map.entry(KEY_SHORT_NAME, "智维"),
        // 留空 = 使用前端内置的品牌图标（web/public/brand-mark.svg）
        Map.entry(KEY_LOGO_EMOJI, ""),
        Map.entry(KEY_LOGO_TYPE, "emoji"),
        Map.entry(KEY_LOGO_FILE, ""),
        Map.entry(KEY_APPROVAL_MODE, PermissionMode.DEFAULT.wire()),
        Map.entry(KEY_TEAM_FULL_AUTO_ENABLED, "false"),
        Map.entry(KEY_AUTO_CHOOSE_ENABLED, "false"),
        Map.entry(KEY_AUTO_CHOOSE_SECONDS, "60"),
        // 默认关闭：新部署不该对公网开放自助注册，需要时由管理员在设置页显式开启。
        // 管理员账号由启动引导创建，不依赖注册入口。
        Map.entry(KEY_REGISTRATION_ENABLED, "false"),
        Map.entry(KEY_PERSONAL_REGISTRATION_ENABLED, "false"),
        Map.entry(KEY_REGISTRATION_EMAIL_VERIFY, "false"),
        Map.entry(KEY_MAIL_ENABLED, "false"),
        Map.entry(KEY_MAIL_SMTP_HOST, ""),
        Map.entry(KEY_MAIL_SMTP_PORT, "465"),
        Map.entry(KEY_MAIL_SMTP_SSL, "SSL"),
        Map.entry(KEY_MAIL_FROM_ADDRESS, ""),
        Map.entry(KEY_MAIL_FROM_SECRET, ""),
        Map.entry(KEY_MAIL_DEFAULT_RECIPIENT, ""),
        Map.entry(KEY_MAIL_CODE_SUBJECT, "{systemName} · {purpose}验证码"),
        Map.entry(KEY_MAIL_CODE_BODY, "你的{purpose}验证码是 {code}，{minutes} 分钟内有效。\n如非本人操作，请忽略本邮件。"),
        // 轻堡垒机能力默认关闭，个人使用不受打扰
        Map.entry(KEY_FORTRESS_RECORDING, "false"),
        Map.entry(KEY_FORTRESS_LIVE_SESSIONS, "false"),
        Map.entry(KEY_FORTRESS_SESSION_LIMITS, "false"),
        Map.entry(KEY_FORTRESS_SESSION_MAX_MINUTES, "0"),
        Map.entry(KEY_FORTRESS_ALLOWED_HOURS, "0-24"),
        Map.entry(KEY_FORTRESS_ASSET_SCOPE, "false"),
        Map.entry(KEY_FORTRESS_SFTP, "false"),
        Map.entry(KEY_DEPLOY_GRANT_REQUIRED, "false"),
        // 没选过按企业版处理：宁可多挡一次，也不要在升级后悄悄放开管理员的业务入口
        Map.entry(KEY_DEPLOYMENT_MODE, "")
    );

    /** 个人邮件提醒开关。 */
    public static String userMailEnabledKey(Long userId) {
        return "mail.user_" + userId + "_enabled";
    }

    /** 个人通知邮箱。 */
    public static String userMailAddressKey(Long userId) {
        return "mail.user_" + userId + "_address";
    }

    public static String userMailEventKey(Long userId, String event) {
        return "mail.user_" + userId + "_event_" + event;
    }
    private final NoticeRepositories.SysConfigRepo repo;
    private final UserRepositories.UserRepo userRepo;
    private final ApplicationEventPublisher events;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.TaskRepositories.FullAutoAccessRequestRepo fullAutoAccessRepo;

    public void setFullAutoAccessRepo(com.aiops.repo.TaskRepositories.FullAutoAccessRequestRepo repo) {
        this.fullAutoAccessRepo = repo;
    }
    public record TerminalDurationChanged() { }
    private record ConfigSnapshot(Map<String, String> values) { }
    private final AtomicReference<ConfigSnapshot> cache =
        new AtomicReference<>(new ConfigSnapshot(null));
    private boolean multiInstance;

    @org.springframework.beans.factory.annotation.Value("${aiops.cluster.multi-instance-enabled:false}")
    void setMultiInstance(boolean multiInstance) {
        this.multiInstance = multiInstance;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SystemConfigService(NoticeRepositories.SysConfigRepo repo,
                               UserRepositories.UserRepo userRepo, ApplicationEventPublisher events) {
        this.repo = repo;
        this.userRepo = userRepo;
        this.events = events;
    }

    public SystemConfigService(NoticeRepositories.SysConfigRepo repo, UserRepositories.UserRepo userRepo) {
        this(repo, userRepo, null);
    }

    /** 测试 / 无用户仓库场景：不做天花板封顶。 */
    public SystemConfigService(NoticeRepositories.SysConfigRepo repo) {
        this(repo, null);
    }

    public String get(String key) {
        String v = snapshot().get(key);
        return (v == null || v.isBlank()) ? DEFAULTS.getOrDefault(key, "") : v;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String lockedValue(String key) {
        String v = repo.lockValue(key).orElse("");
        return v.isBlank() ? DEFAULTS.getOrDefault(key, "") : v;
    }

    public Map<String, String> all() {
        Map<String, String> out = new LinkedHashMap<>(DEFAULTS);
        out.putAll(snapshot());
        return out;
    }

    @Transactional
    public void set(String key, String value) {
        SysConfig c = repo.findById(key).orElseGet(() -> {
            SysConfig n = new SysConfig();
            n.setKey(key);
            return n;
        });
        c.setValue(value);
        c.setUpdatedAt(Instant.now());
        repo.save(c);
        invalidateCacheAfterCommit(key);
        // 只打键名，不打值：平台模型 Key、用户搜索 Key 这类都是经这里写进去的，
        // 密文进 INFO 日志后，配合日志访问权限就能把密文捞出来离线还原。
        log.info("系统设置已更新：{}（值已隐去）", key);
    }

    /**
     * 缓存失效必须等事务提交后再做。
     *
     * <p>原先在 {@code repo.save()} 之后立刻把 cache 置空 —— 那时事务还没提交，
     * 并发的读线程会把【旧值】重新读出来并缓存回去，新值从此再也没人看得见。
     * {@code agent.approval_mode} 属安全项，滞留在旧档等于权限没降下来。
     */
    private void invalidateCacheAfterCommit(String key) {
        Runnable committed = () -> {
            invalidateCache();
            if (events != null && (KEY_FORTRESS_SESSION_LIMITS.equals(key)
                    || KEY_FORTRESS_SESSION_MAX_MINUTES.equals(key))) {
                events.publishEvent(new TerminalDurationChanged());
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            committed.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
            new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    committed.run();
                }
            });
    }

    private void invalidateCache() {
        // 替换整个状态；失效之前启动的查询无法再用 CAS 发布它的旧结果。
        cache.set(new ConfigSnapshot(null));
    }

    @Transactional
    public void setAll(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : values.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank()) {
                continue;
            }
            set(e.getKey(), e.getValue());
        }
    }

    /** 结论卡超时后是否自动选择方案。默认关闭。 */
    public boolean autoChooseEnabled() {
        return "true".equalsIgnoreCase(get(KEY_AUTO_CHOOSE_ENABLED).trim());
    }

    /** 团队版是否开启「全自动完全放行」模式（默认关闭，需平台管理员显式启用并按账号审批）。 */
    public boolean teamFullAutoEnabled() {
        return flag(KEY_TEAM_FULL_AUTO_ENABLED);
    }

    /** 自动选择等待时长（秒），限制在 30~600。 */
    public int autoChooseSeconds() {
        try {
            int v = Integer.parseInt(get(KEY_AUTO_CHOOSE_SECONDS).trim());
            return Math.max(30, Math.min(600, v));
        } catch (NumberFormatException e) {
            return 60;
        }
    }

    /** 是否允许新用户自助注册。默认开启。 */
    public boolean registrationEnabled() {
        return "true".equalsIgnoreCase(get(KEY_REGISTRATION_ENABLED).trim());
    }

    /** 注册时是否强制邮箱验证码验证。 */
    public boolean registrationEmailVerify() {
        return !personalMode();
    }

    // ---- 轻堡垒机能力开关：默认关闭，管理员在「用户权限」页显式开启 ----

    public boolean fortressRecording() {
        return flag(KEY_FORTRESS_RECORDING);
    }

    public boolean fortressLiveSessions() {
        return flag(KEY_FORTRESS_LIVE_SESSIONS);
    }

    public boolean fortressSessionLimits() {
        return flag(KEY_FORTRESS_SESSION_LIMITS);
    }

    public boolean fortressAssetScope() {
        return flag(KEY_FORTRESS_ASSET_SCOPE);
    }

    /** 部署模式是否仍需要管理员审批（默认否）。 */
    public boolean deployGrantRequired() {
        return flag(KEY_DEPLOY_GRANT_REQUIRED);
    }

    // ---- 运行模式：个人版 / 企业版 ----

    /** 原始值：空串表示还没选过（初始化账号首次登录时会弹窗让他选）。 */
    public String deploymentMode() {
        String v = get(KEY_DEPLOYMENT_MODE).trim().toLowerCase(java.util.Locale.ROOT);
        return "personal".equals(v) || "enterprise".equals(v) ? v : "";
    }

    /**
     * 个人版：只有一个账号，管理员也要能进终端和诊断，业务接口不再按角色拦截。
     *
     * <p>没选过时按企业版处理——升级前的行为是「管理员禁止进业务界面」，
     * 默认保持严格比默认放开安全，选个人版那一次点击本来就要用户自己做。
     */
    public boolean personalMode() {
        return "personal".equals(deploymentMode());
    }

    /** 有效平台身份：个人版一律非管理员（遗留 ADMIN/OWNER 数据不产生特权）。 */
    public boolean effectiveAdmin(com.aiops.user.SysUser user) {
        if (user == null || personalMode()) {
            return false;
        }
        return com.aiops.user.SysUser.ROLE_ADMIN.equals(user.getRole());
    }

    /** 有效角色：个人版固定 USER，团队版返回真实角色（用于对外展示）。 */
    public String effectiveRole(com.aiops.user.SysUser user) {
        if (personalMode() || user == null) {
            return com.aiops.user.SysUser.ROLE_USER;
        }
        return user.getRole();
    }

    /**
     * 审计防篡改始终开启，不提供开关。
     *
     * <p>它只是给每条审计记录多算一个哈希，没有副作用，却能在事后证明记录
     * 有没有被改动；做成开关只会让管理员有机会把审计可信度关掉。
     */
    public boolean fortressAuditChain() {
        return true;
    }

    public boolean fortressSftp() {
        return personalMode() || flag(KEY_FORTRESS_SFTP);
    }

    /** 单次终端最长分钟数；0 表示不限制。 */
    public int fortressSessionMaxMinutes() {
        try {
            return Math.max(0, Integer.parseInt(get(KEY_FORTRESS_SESSION_MAX_MINUTES).trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 允许使用终端的小时区间 [start, end)；"0-24" 表示全天。 */
    public int[] fortressAllowedHours() {
        String raw = get(KEY_FORTRESS_ALLOWED_HOURS).trim();
        String[] parts = raw.split("-");
        if (parts.length == 2) {
            try {
                int start = Math.max(0, Math.min(23, Integer.parseInt(parts[0].trim())));
                int end = Math.max(1, Math.min(24, Integer.parseInt(parts[1].trim())));
                if (start < end) {
                    return new int[]{start, end};
                }
            } catch (NumberFormatException ignored) {
                // 配置写错按全天处理，避免把所有人的终端锁死
            }
        }
        return new int[]{0, 24};
    }

    private boolean flag(String key) {
        return "true".equalsIgnoreCase(get(key).trim());
    }

    /** 用户个人执行模式的配置键。只影响该用户自己的 AI 调用。 */
    public static String userApprovalModeKey(Long userId) {
        return "agent.user." + userId + ".approval_mode";
    }

    /** 用户是否启用「子代理团队」。未配置时按关闭处理。 */
    public static String userSubagentsKey(Long userId) {
        return "agent.user." + userId + ".subagents_enabled";
    }

    /** 子代理个人配置：max=最多并行数 / depth=递归层级 / rounds=每个子代理轮次 / model=子代理模型。 */
    public static String userSubagentsSettingKey(Long userId, String name) {
        return "agent.user." + userId + ".subagents_" + name;
    }

    public PermissionMode permissionMode() {
        // 有用户上下文时先看个人配置；没配或配置非法则回退到全局
        Long userId = com.aiops.llm.LlmUserContext.get();
        if (userId != null) {
            PermissionMode own = PermissionMode.fromWire(get(userApprovalModeKey(userId)));
            if (own != null) {
                return capForUser(own, userId);
            }
        }

        String raw = get(KEY_APPROVAL_MODE);
        PermissionMode m = PermissionMode.fromWire(raw);
        if (m == null) {
            log.warn("执行模式配置值无法识别（{}），回退到默认模式", raw);
            m = PermissionMode.DEFAULT;
        }
        return capForUser(m, userId);
    }

    /**
     * 管理员天花板：用户自选模式不能超过账号上限。管理员本人不受限。
     *
     * <p>账号或上限不可读取时必须拒绝操作，不能以未经封顶的个人模式继续执行。
     */
    private PermissionMode capForUser(PermissionMode mode, Long userId) {
        if (userId == null) {
            return mode;
        }
        if (userRepo == null) {
            throw new BizException(503, "权限配置暂不可用，请稍后重试");
        }
        SysUser user;
        try {
            user = userRepo.findById(userId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("读取用户 {} 的执行模式上限失败，拒绝操作", userId);
            throw new BizException(503, "权限配置暂不可用，请稍后重试");
        }
        if (user == null) {
            throw new BizException(403, "账号不可用，请重新登录");
        }
        PermissionMode max = PermissionMode.fromWire(user.getMaxPermissionMode());
        if (max == null) {
            throw new BizException(503, "权限配置无效，请联系管理员");
        }
        if (mode == PermissionMode.FULL_AUTO) {
            if (personalMode()) {
                // 个人版：默认账号上限 auto 天然允许升到 fullAuto；
                // 但若账号被显式限制到更严档位（plan/dontAsk/default），仍遵守该限制。
                return max.strength() >= PermissionMode.AUTO.strength()
                    ? PermissionMode.FULL_AUTO
                    : max;
            }
            // 团队版：默认关闭，总开关未开时任何人都自动回落到不高于 auto 的上限
            if (!teamFullAutoEnabled()) {
                return max.strength() <= PermissionMode.AUTO.strength() ? max : PermissionMode.AUTO;
            }
            if (com.aiops.user.SysUser.ROLE_ADMIN.equals(user.getRole())) {
                return PermissionMode.FULL_AUTO;
            }
            if (globalPermissionMode() == PermissionMode.FULL_AUTO
                && max.strength() >= PermissionMode.AUTO.strength()) {
                return PermissionMode.FULL_AUTO;
            }
            boolean hasActiveGrant = fullAutoAccessRepo == null
                || fullAutoAccessRepo.findByUserIdAndStatus(userId, FullAutoAccessRequest.STATUS_APPROVED)
                    .stream().anyMatch(r -> r.isActiveAt(Instant.now()));
            if (max == PermissionMode.FULL_AUTO && hasActiveGrant) {
                return PermissionMode.FULL_AUTO;
            }
            return max.strength() <= PermissionMode.AUTO.strength() ? max : PermissionMode.AUTO;
        }
        // 只有团队版的平台管理员不受个人上限约束；个人版一律按自己账号的上限封顶
        if (!personalMode() && com.aiops.user.SysUser.ROLE_ADMIN.equals(user.getRole())) {
            return mode;
        }
        return mode.strength() <= max.strength() ? mode : max;
    }

    /** 指定用户实际生效的执行模式（含账号上限封顶），设置页展示用。 */
    public PermissionMode permissionModeFor(Long userId) {
        if (userId == null) {
            return globalPermissionMode();
        }
        PermissionMode own = PermissionMode.fromWire(get(userApprovalModeKey(userId)));
        PermissionMode base = own != null ? own : globalPermissionMode();
        // 纯展示接口：用户仓库不可用时退回未封顶模式，不能因此让设置页整体 500；
        // 真正的执行链路 permissionMode() 仍然 fail-closed。
        if (userRepo == null) {
            return base;
        }
        return capForUser(base, userId);
    }

    /** 全局默认执行模式，不受当前请求的用户上下文影响（管理员看板用）。 */
    public PermissionMode globalPermissionMode() {
        String raw = get(KEY_APPROVAL_MODE);
        PermissionMode m = PermissionMode.fromWire(raw);
        if (m == null) {
            log.warn("执行模式配置值无法识别（{}），回退到默认模式", raw);
            return PermissionMode.DEFAULT;
        }
        return m;
    }

    private Map<String, String> snapshot() {
        if (multiInstance) {
            return loadAll();
        }
        for (;;) {
            ConfigSnapshot current = cache.get();
            if (current.values() != null) {
                return current.values();
            }
            // 仓储在没有外层事务时自行开启读事务。若调用方已经处于事务中，
            // MySQL REPEATABLE_READ 可能返回旧快照，结果只供该次调用使用。
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                return loadAll();
            }
            synchronized (this) {
                current = cache.get();
                if (current.values() != null) {
                    return current.values();
                }
                Map<String, String> values = loadAll();
                if (cache.compareAndSet(current, new ConfigSnapshot(values))) {
                    return values;
                }
            }
        }
    }

    private Map<String, String> loadAll() {
        Map<String, String> m = new LinkedHashMap<>();
        try {
            for (SysConfig c : repo.findAll()) {
                m.put(c.getKey(), c.getValue());
            }
        } catch (RuntimeException e) {
            log.warn("读取系统设置失败，保留缓存失效状态：{}", e.getMessage());
            throw e;
        }
        return m;
    }

    public List<Map<String, String>> approvalModes() {
        return approvalModes(false);
    }

    /** 面板设置（平台管理员）可见的全部默认审批模式：团队版也始终展示「全自动完全放行」供全局策略选择。 */
    public List<Map<String, String>> approvalModesForAdmin() {
        return approvalModes(true);
    }

    private List<Map<String, String>> approvalModes(boolean includeTeamFullAuto) {
        List<Map<String, String>> modes = new java.util.ArrayList<>(List.of(
            Map.of(
                "value", PermissionMode.DEFAULT.wire(),
                "label", "默认",
                "desc", "查状态、看日志直接执行；部署会话里的改配置、重启服务也直接执行。"
                    + "删除文件、删除容器、格式化、关机等不可逆操作会弹框等你确认。",
                "risk", "低",
                "recommended", "true"
            ),
            Map.of(
                "value", PermissionMode.PLAN.wire(),
                "label", "只读规划",
                "desc", "可以随便查，但**不动手**："
                    + "修改系统的命令一律拒绝，只把方案讲给你听。",
                "risk", "低",
                "recommended", "false"
            ),
            Map.of(
                "value", PermissionMode.DONT_ASK.wire(),
                "label", "不打扰",
                "desc", "不弹审批框：只读照跑，写操作**只执行你在"
                    + "「命令权限规则」里预先放行的**，其余直接拒绝。",
                "risk", "中",
                "recommended", "false"
            ),
            Map.of(
                "value", PermissionMode.AUTO.wire(),
                "label", "自动 + AI 自审",
                "desc", "写操作先由 AI 分级：低风险直接执行；"
                    + "中风险在你本轮明确授权过时才放行，否则问你；高风险直接拒绝。"
                    + "删除数据卷、清空容器、改系统服务开关等不可逆操作，即使 AI 判为可放行也会问你。",
                "risk", "中",
                "recommended", "false"
            )
        ));
        if (personalMode()) {
            modes.add(Map.of(
                "value", PermissionMode.FULL_AUTO.wire(),
                "label", "全自动完全放行",
                "desc", "部署模式下跳过 AI 自审与弹窗审批：常规与危险变更、未知脚本、命令替换及整机重启均可直接执行，"
                    + "仅保留用户自配的「永不执行」规则与最极端毁盘拦截。**必须先为目标主机开启「文件版本」自动保护**以便误操作回滚。",
                "risk", "极高",
                "recommended", "false"
            ));
        } else if (includeTeamFullAuto || teamFullAutoEnabled()) {
            modes.add(Map.of(
                "value", PermissionMode.FULL_AUTO.wire(),
                "label", "全自动完全放行",
                "desc", "部署模式下跳过 AI 自审与弹窗直接执行常规与危险变更（保留团队版硬禁区与「永不执行」规则）。"
                    + "设为全局默认后将自动开启团队版全自动放行总开关；**每次变更前强制校验目标主机已开启「文件版本」自动保护**，高危操作自动审计并通知管理员。",
                "risk", "极高",
                "recommended", "false"
            ));
        }
        return List.copyOf(modes);
    }
}
