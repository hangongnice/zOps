package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * 初始化、个人/团队模式准入与全平台版本切换。
 *
 * <p>没有「所有者」这一说：
 * <ul>
 *   <li>个人版：每个已启用的账号都是普通用户（有效身份固定 USER、admin=false），
 *       资源仍按账号与资产归属隔离；个人版不出现角色概念。</li>
 *   <li>团队版：角色分两层 —— 平台管理员（ADMIN）与团队内 ADMIN/OPERATOR/READONLY。</li>
 * </ul>
 *
 * <p>旧版本的 {@code system.owner_user_id} 与 OWNER 角色只做数据兼容：
 * 启动时把 OWNER 落成 ADMIN（供团队版使用），并清掉独占绑定，不再据此放行或拒绝任何人。
 */
@Service
public class PlatformAccountService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PlatformAccountService.class);
    /** 历史配置键：仅用于启动时清理与旧库判重，不再作为准入依据。 */
    public static final String OWNER_KEY = "system.owner_user_id";
    /** 初始化并发锁用的固定配置行，不再表示「谁独占平台」。 */
    private static final String INIT_LOCK_KEY = "system.owner_user_id";
    public static final String INITIAL_SETUP_COMPLETED = "system.initial_setup_completed";
    public static final String PERSONAL_SETTINGS_MANAGER_KEY = "system.personal_settings_manager_id";
    @org.springframework.beans.factory.annotation.Value("${AIOPS_INITIAL_SETUP_TOKEN:}")
    private String initialSetupToken;
    @org.springframework.beans.factory.annotation.Value("${AIOPS_INSTANCE_EDITION:}")
    private String instanceEdition = "";
    public record ModeChanged(String mode) { }

    private final UserRepositories.UserRepo users;
    private final NoticeRepositories.SysConfigRepo settings;
    private final SystemConfigService config;
    private final TransactionTemplate tx;
    private final TransactionTemplate modeTx;
    private final ExecutionActivity activity;
    private final ApplicationEventPublisher events;
    @Autowired(required = false)
    private com.aiops.audit.AuditQueryService audit;

    /** 切版判定要在锁内读最新值：用它清一级缓存。 */
    @Autowired(required = false)
    private jakarta.persistence.EntityManager entityManager;
    @Autowired
    private com.aiops.auth.RegistrationInvitationService registrationInvitations;
    @Autowired(required = false)
    private com.aiops.user.SharedSettingsPolicy sharedSettingsPolicy;

    public PlatformAccountService(UserRepositories.UserRepo users, NoticeRepositories.SysConfigRepo settings,
                                  SystemConfigService config, PlatformTransactionManager transactions,
                                  ExecutionActivity activity, ApplicationEventPublisher events) {
        this.users = users;
        this.settings = settings;
        this.config = config;
        this.tx = new TransactionTemplate(transactions);
        this.modeTx = new TransactionTemplate(transactions);
        this.modeTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.modeTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_SERIALIZABLE);
        this.activity = activity;
        this.events = events;
    }

    /**
     * 启动兼容：旧库里的 OWNER 一律落成 ADMIN，并清掉独占绑定。
     *
     * <p>幂等：没有 OWNER 也没有绑定值时什么都不做；重复启动不会重复迁移，
     * 也不会因为旧库缺 Owner 记录而拒绝启动。
     */
    public void migrateLegacyOwner() {
        verifyConfiguredEdition();
        tx.executeWithoutResult(status -> {
            // 锁住固定行，避免多实例同时迁移；行不存在时 ensureOwnerSlot 会补一行空值
            settings.ensureOwnerSlot();
            settings.lockOwnerSlot();
            List<SysUser> all = users.findAll();
            if (!all.isEmpty() && !setupCompleted()) config.set(INITIAL_SETUP_COMPLETED, "true");
            int migrated = 0;
            for (SysUser user : all) {
                if (SysUser.ROLE_OWNER.equals(user.getRole())) {
                    user.setRole(SysUser.ROLE_ADMIN);
                    users.save(user);
                    migrated += 1;
                }
            }
            // 绑定值只表示"初始化过"，不再指向特权账号
            String slot = settings.findById(OWNER_KEY).map(SysConfig::getValue).orElse("");
            if (slot != null && !slot.isBlank()) {
                config.set(OWNER_KEY, "");
            }
            if (migrated > 0) {
                log.info("历史 OWNER 角色已迁移为 ADMIN（{} 个账号），不删除任何账号与历史", migrated);
            }
        });
    }

    /** 首次使用：还没有任何账号。初始化锁仍保留，但它不再代表独占所有权。 */
    public boolean initialSetupRequired() {
        return users.count() == 0 && !setupCompleted();
    }

    private boolean setupCompleted() {
        return settings.findById(INITIAL_SETUP_COMPLETED).map(SysConfig::getValue)
            .map(value -> "true".equalsIgnoreCase(value)).orElse(false);
    }

    public boolean registrationAllowed() {
        if (initialSetupRequired()) return true;
        return switch (config.deploymentMode()) {
            case "personal" -> Boolean.parseBoolean(config.get(SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED).trim());
            case "enterprise" -> config.registrationEnabled();
            default -> false;
        };
    }

    public String setupMode() {
        if (!instanceEdition.isBlank() && !List.of("personal", "enterprise").contains(instanceEdition)) {
            throw new IllegalStateException("AIOPS_INSTANCE_EDITION 必须为 personal 或 enterprise");
        }
        return instanceEdition;
    }

    public void verifyConfiguredEdition() {
        String expected = setupMode();
        if (!expected.isBlank() && !initialSetupRequired() && !expected.equals(config.deploymentMode())) {
            throw new IllegalStateException("部署版本不匹配：请核对独立数据库与实例配置");
        }
    }

    public boolean personalMode() { return config.personalMode(); }

    /**
     * 有效平台身份：个人版一律视为普通用户。
     *
     * <p>遗留的 ADMIN/OWNER 数据留着（团队版要用），但个人版不因它们获得任何特殊
     * 放行，因此对外展示与权限判断都按 USER 处理。
     */
    public boolean effectiveAdmin(SysUser user) {
        return !config.personalMode() && user != null && user.isAdmin();
    }

    /** 对外展示的有效角色：个人版固定 USER，团队版返回真实角色。 */
    public String effectiveRole(SysUser user) {
        if (config.personalMode()) return SysUser.ROLE_USER;
        return user == null ? SysUser.ROLE_USER : user.getRole();
    }

    /** 首个账号：在同一个事务里占住初始化锁并创建，避免并发抢出两个「初始化账号」。 */
    public SysUser createInitialAccount(SysUser user, String mode, String suppliedToken) {
        if (!"personal".equals(mode) && !"enterprise".equals(mode)) {
            throw new BizException(400, "请选择个人版或团队版");
        }
        String expected = setupMode();
        if (!expected.isBlank() && !expected.equals(mode)) {
            throw new BizException(409, "此实例未启用所选版本");
        }
        return tx.execute(status -> {
            SysConfig slot = settings.lockOwnerSlot().orElseThrow();
            if (users.count() != 0 || setupCompleted())
                throw new BizException(409, "平台已经完成初始化，请使用已有账号登录");
            if (slot == null) throw new IllegalStateException("初始化锁行缺失");
            verifyInitialToken(suppliedToken);
            user.setRole("enterprise".equals(mode) ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER);
            SysUser saved = users.saveAndFlush(user);
            if ("personal".equals(mode)) config.set(PERSONAL_SETTINGS_MANAGER_KEY, Long.toString(saved.getId()));
            config.set(INITIAL_SETUP_COMPLETED, "true");
            config.set(OWNER_KEY, "");
            config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, mode);
            if ("enterprise".equals(mode)) {
                config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "true");
            }
            return saved;
        });
    }

    public void verifyInitialToken(String supplied) {
        if (initialSetupToken == null || initialSetupToken.length() < 32 || initialSetupToken.length() > 256)
            throw new BizException(503, "部署者尚未配置有效的初始化凭据，请联系部署者");
        if (supplied == null || supplied.length() > 256) throw new BizException(403, "初始化凭据不正确");
        try {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            byte[] expected = sha.digest(initialSetupToken.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] actual = sha.digest(supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!java.security.MessageDigest.isEqual(expected, actual)) throw new BizException(403, "初始化凭据不正确");
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** 个人版不限制账号数量：每人一个普通账号，各自的数据互不可见。 */
    public void assertCanCreateAccount() {
        // 保留方法签名给调用方复用；个人版不再限制建号。
    }

    public void validateRegistrationInvite(String code) { registrationInvitations.validate(code); }

    public SysUser createPersonalAccount(SysUser user) {
        return tx.execute(status -> {
            settings.lockOwnerSlot().orElseThrow();
            if (!"personal".equals(currentModeFromDb()) || !setupCompleted()
                || !Boolean.parseBoolean(config.lockedValue(SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED))
                || settings.lockPersonalSettingsManager().isEmpty()) {
                throw new BizException(403, "当前未开放个人版注册");
            }
            user.setRole(SysUser.ROLE_USER);
            user.setTeamSelectionRequired(false);
            return users.saveAndFlush(user);
        });
    }

    public SysUser createMember(SysUser user, String inviteCode) {
        return tx.execute(status -> {
            settings.lockOwnerSlot().orElseThrow();
            if (!"enterprise".equals(currentModeFromDb()) || !"true".equalsIgnoreCase(settings
                .findById(SystemConfigService.KEY_REGISTRATION_ENABLED).map(SysConfig::getValue).orElse(""))) {
                throw new BizException(403, "当前未开放团队版注册");
            }
            user.setRole(SysUser.ROLE_USER);
            user.setTeamSelectionRequired(true);
            SysUser saved = users.saveAndFlush(user);
            registrationInvitations.consume(inviteCode, saved.getId());
            return saved;
        });
    }

    /**
     * 谁能切全平台模式。
     *
     * <p>团队版由平台管理员操作；个人版及尚未选版的旧库由共享设置管理人操作。
     * 首次从个人版切到团队版时，若还没有任何有效团队管理员，执行切换的账号
     * 会被设为平台管理员 —— 否则新装的团队版没人能管理。已有团队管理员时不提权任何人。
     */
    public String changeMode(SysUser operator, String mode) {
        if (!List.of("personal", "enterprise").contains(mode)) {
            throw new BizException(400, "运行模式只能是 personal 或 enterprise");
        }
        if (operator == null || operator.getId() == null) {
            throw new BizException(401, "账号不可用");
        }
        final Long operatorId = operator.getId();
        return activity.changeWhenIdle(() -> {
            boolean[] changed = {false};
            String applied = modeTx.execute(status -> {
                // 锁住初始化配置行：所有切版串行化，之后读到的模式/角色才是当前值
                SysConfig slot = settings.lockOwnerSlot().orElseThrow();
                if (slot == null) throw new IllegalStateException("运行模式配置行缺失");
                // 锁内直接读库来判断当前模式：SystemConfigService 的进程内缓存
                // 是「提交后才失效」的，并发切版时可能读到旧值，据此判权会放过越权请求。
                entityManagerClear();
                String currentMode = currentModeFromDb();
                SysUser fresh = users.lockById(operatorId)
                    .orElseThrow(() -> new BizException(401, "账号不可用"));
                if (!Integer.valueOf(1).equals(fresh.getStatus())) {
                    throw new BizException(401, "账号不可用");
                }
                boolean unset = currentMode.isEmpty();
                boolean currentPersonal = "personal".equals(currentMode);
                if (sharedSettingsPolicy == null) throw new IllegalStateException("共享设置授权策略不可用");
                sharedSettingsPolicy.requireWriteForMode(fresh, currentMode);
                if (mode.equals(currentMode)) return mode;
                if (!unset || !"enterprise".equals(mode)) {
                    throw new BizException(409, "此实例的数据已绑定当前版本，请使用独立环境部署另一版");
                }

                config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, mode);
                changed[0] = true;
                if ("enterprise".equals(mode)) {
                    config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "true");
                }
                if ("enterprise".equals(mode) && (currentPersonal || unset) && !hasPlatformAdmin()) {
                    // 首次进入团队版：把执行切换的账号设为管理员，账号与历史都不动
                    fresh.setRole(SysUser.ROLE_ADMIN);
                    users.save(fresh);
                    log.info("首次切换到团队版：{} 被设为平台管理员", fresh.getUsername());
                }
                if ("personal".equals(mode)) {
                    // 个人版的有效身份固定 USER；ADMIN 数据保留给团队版使用
                    log.info("已切到个人版：所有账号按普通用户使用，角色数据保留但不再生效");
                }
                return mode;
            });
            if (!changed[0]) return applied;
            String username = users.findById(operatorId).map(SysUser::getUsername).orElse("");
            record(username, "[平台模式] 切换为 " + applied + "，账号和历史数据保留");
            try { events.publishEvent(new ModeChanged(applied)); }
            catch (RuntimeException e) { log.warn("版本已切换，但连接清理失败：{}", e.toString()); }
            return applied;
        });
    }

    /** 直接读库拿当前模式（不经进程内缓存），只用于锁内的切版判定。 */
    private String currentModeFromDb() {
        String raw = settings.lockDeploymentMode().orElse("");
        String v = raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
        return v;
    }

    /** 清一级缓存：切版判定必须看到别的事务已提交的模式值。 */
    private void entityManagerClear() {
        if (entityManager == null) throw new IllegalStateException("无法刷新运行模式授权状态");
        entityManager.clear();
    }

    /**
     * 团队版里是否已有平台管理员。
     *
     * <p>只认已启用的 SysUser.ADMIN：团队内的 TeamRole.ADMIN 是另一层概念，
     * 把它算进来会造成「看起来有管理员、实际没人能管全局」的死局，
     * 首次 bootstrap 也就永远不会发生。
     */
    private boolean hasPlatformAdmin() {
        return !users.lockExistingAdminIds().isEmpty();
    }

    private void record(String operator, String action) {
        try { if (audit != null) audit.record(null, operator, action, "SYSTEM", true, null, null, null, null, 0); }
        catch (RuntimeException e) { log.warn("账号/模式变更已提交，但审计失败：{}", e.toString()); }
    }
}
