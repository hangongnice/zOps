package com.aiops.auth;

import lombok.Getter;
import lombok.Setter;

import com.aiops.audit.CommandAudit;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.security.DistributedRateLimiter;
import com.aiops.security.DistributedRateLimiter.Window;
import com.aiops.security.InMemoryRateLimiter;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import com.aiops.user.UserService;
import com.aiops.repo.UserRepositories;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 登录、注册与凭证签发；初始化只绑定所有者，不再补建默认管理员。 */
@Service
public class AuthService implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String ENV_TRUSTED_PROXIES = "AIOPS_TRUSTED_PROXIES";

    /** 默认可信代理：只有回环。 */
    private static final Set<String> LOOPBACK_PROXIES =
        Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

    private final UserRepositories.UserRepo userRepo;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecurityService jwt;
    private final Environment env;
    /** 面板安全入口：只用于启动参数恢复，不参与登录判定。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.security.SecurityEntranceService securityEntrances;
    private final SystemConfigService config;
    private final AuditQueryService audit;
    private com.aiops.config.PlatformAccountService platformAccounts;

    @Autowired
    public void setPlatformAccounts(com.aiops.config.PlatformAccountService accounts) {
        this.platformAccounts = accounts;
    }

    // ---- 登录防爆破：窗口内连续失败计数 + 达阈值锁定 ----
    static final int MAX_FAILS = 5;
    static final long WINDOW_MS = 10 * 60 * 1000L;
    static final long LOCK_MS = 10 * 60 * 1000L;
    /**
     * 来源 IP 维度的阈值（比账号维度宽）。
     *
     * <p>只按账号计数挡不住「口令喷洒」：攻击者拿一个弱口令轮流试很多账号，
     * 每个账号的失败次数都到不了 5，账号维度永远不触发。
     * 阈值放宽是因为同一个出口 IP 后面可能真的坐着一整个办公室。
     */
    static final int MAX_IP_FAILS = 20;
    private static final long CLEANUP_INTERVAL_MS = 30 * 60 * 1000L;

    // ---- 自助注册限流：按来源 IP 的一小时滑动窗口 ----
    static final int MAX_REGISTRATIONS = 5;
    static final long REG_WINDOW_MS = 60 * 60 * 1000L;
    static final int MAX_SETUP_FAILURES = 5;
    static final long SETUP_WINDOW_MS = 10 * 60 * 1000L;
    // ---- 找回密码发信限流：同样按来源 IP 的一小时滑动窗口 ----
    static final int MAX_RESET_SENDS_PER_HOUR = 10;
    // ---- 找回密码提交限流：防止把重置接口当作账号枚举器 ----
    static final int MAX_RESET_ATTEMPTS_PER_HOUR = 30;
    private static final Window RESET_SEND_WINDOW = new Window(REG_WINDOW_MS, MAX_RESET_SENDS_PER_HOUR);
    private static final Window RESET_ATTEMPT_WINDOW = new Window(REG_WINDOW_MS, MAX_RESET_ATTEMPTS_PER_HOUR);
    private static final int MAX_NICKNAME_LENGTH = 64;
    private static final String MSG_USERNAME_TAKEN = "账号名已被占用：";

    private static final String ACCOUNT_FAILURE = "login:account:";
    private static final String IP_FAILURE = "login:ip:";
    private AuthStateStore authState = new AuthStateStore.Memory();

    @Autowired(required = false)
    void setAuthStateStore(AuthStateStore authState) {
        this.authState = authState;
    }

    /** 注册邮箱验证码：可选注入，未装配时不做邮箱校验。 */
    private EmailCodeService emailCodes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEmailCodes(EmailCodeService emailCodes) {
        this.emailCodes = emailCodes;
    }

    private static final java.util.regex.Pattern EMAIL =
        java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private final ConcurrentHashMap<String, RateEntry> registrationBuckets =
        new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RateEntry> setupFailureBuckets = new ConcurrentHashMap<>();
    // 首装还需全局限额：代理或容器可能在进入控制器前改写来源地址。
    private final RateEntry setupGlobalFailures = new RateEntry();
    private final AtomicLong setupCleanupAt = new AtomicLong();
    private DistributedRateLimiter resetLimiter = new InMemoryRateLimiter(0, Integer.MAX_VALUE, CLEANUP_INTERVAL_MS);

    @Autowired(required = false)
    public void setRateLimiter(DistributedRateLimiter limiter) {
        this.resetLimiter = limiter;
    }
    private final Clock clock;
    /** 登录日志；测试构造器传 null 时跳过写入。 */
    private final LoginLogService loginLogs;
    private final AtomicLong regCleanupAt = new AtomicLong();

    /** 可注入时钟：测试里推进时间不必真等 10 分钟。 */
    interface Clock {
        long nowMillis();
    }

    private record FailRecord(int count, long firstFailAt, long lockedUntil) {
        static FailRecord decode(String state) {
            String[] fields = state.split(":");
            return new FailRecord(Integer.parseInt(fields[0]), Long.parseLong(fields[1]), Long.parseLong(fields[2]));
        }
    }

    /** 单个来源 IP 的注册限流状态：已完成注册的时间窗口 + 正在处理中的请求数。 */
    private static final class RateEntry {
        final Deque<Long> successes = new ArrayDeque<>();
        int inFlight;
    }

    @Autowired
    public AuthService(UserRepositories.UserRepo userRepo, SecurityService jwt, Environment env,
                       SystemConfigService config, AuditQueryService audit,
                       LoginLogService loginLogs) {
        this(userRepo, jwt, env, config, audit, System::currentTimeMillis, loginLogs);
    }

    /** 测试用：不写登录日志。 */
    public AuthService(UserRepositories.UserRepo userRepo, SecurityService jwt, Environment env,
                       SystemConfigService config, AuditQueryService audit) {
        this(userRepo, jwt, env, config, audit, System::currentTimeMillis, null);
    }

    AuthService(UserRepositories.UserRepo userRepo, SecurityService jwt, Environment env,
                SystemConfigService config, AuditQueryService audit, Clock clock) {
        this(userRepo, jwt, env, config, audit, clock, null);
    }

    AuthService(UserRepositories.UserRepo userRepo, SecurityService jwt, Environment env,
                SystemConfigService config, AuditQueryService audit, Clock clock,
                LoginLogService loginLogs) {
        this.userRepo = userRepo;
        this.jwt = jwt;
        this.env = env;
        this.config = config;
        this.audit = audit;
        this.clock = clock;
        this.loginLogs = loginLogs;
        this.regCleanupAt.set(clock.nowMillis());
        this.setupCleanupAt.set(clock.nowMillis());
    }

    /** 记一条登录日志；没装日志服务（单测）时什么都不做。 */
    private void logLogin(String username, String ip, String userAgent, boolean success, String reason) {
        if (loginLogs != null) {
            loginLogs.record(username, ip, userAgent, success, reason);
        }
    }

    /** 登录请求体（前端传来的账号密码）。 */
    public static class LoginRequest {

        @Getter @Setter
        @NotBlank(message = "账号不能为空")
        @Size(min = 3, max = 32, message = "账号长度需在 3~32 之间")
        @Pattern(regexp = "^[A-Za-z0-9_]+$", message = "仅允许字母、数字、下划线")
        private String username;

        @Getter @Setter
        @NotBlank(message = "密码不能为空")
        @Size(min = 4, max = 64, message = "密码长度需在 4~64 之间")
        private String password;

        public LoginRequest() {
        }

        public LoginRequest(String username, String password) {
            this.username = username;
            this.password = password;
        }
    }

    /** 不带来源地址的登录（单元测试与内部调用）。 */
    public LoginResult login(LoginRequest req) {
        return login(req, null, null);
    }

    /** 不带 UA 的登录（内部调用）。 */
    public LoginResult login(LoginRequest req, String clientIp) {
        return login(req, clientIp, null);
    }

    /**
     * 登录，带来源地址做 IP 维度限流。
     *
     * <p>账号维度与 IP 维度是两把锁：前者挡「盯着一个账号猛试」，
     * 后者挡「一个弱口令轮流试很多账号」（口令喷洒）——
     * 后者在账号维度永远到不了阈值。
     */
    public LoginResult login(LoginRequest req, String clientIp, String userAgent) {
        // 登录防爆破：先检查锁定状态，锁定期内无论密码对错一律拒绝，
        // 提示文案不透露账号是否存在。
        if (isLocked(req.getUsername())) {
            logLogin(req.getUsername(), clientIp, userAgent, false, "账号已锁定");
            throw new BizException(429, "失败次数过多，请稍后再试");
        }
        if (isIpLocked(clientIp)) {
            logLogin(req.getUsername(), clientIp, userAgent, false, "来源地址已锁定");
            throw new BizException(429, "来源地址失败次数过多，请稍后再试");
        }

        SysUser user = userRepo.findByUsername(req.getUsername()).orElse(null);
        if (user == null) {
            // 账号不存在同样计数：不给攻击者"这个用户名不存在"的旁路信号。
            recordFailure(req.getUsername());
            recordIpFailure(clientIp);
            logLogin(req.getUsername(), clientIp, userAgent, false, "账号不存在");
            throw new BizException(401, "用户名或密码错误");
        }

        if (user.getStatus() == null || user.getStatus() != 1) {
            // 状态码与文案都要跟「密码错误」一样：账号存在但被禁用，
            // 与账号不存在返回不同的码/文案，等于给攻击者一个账号枚举的探针。
            // 被禁用的用户由管理员在「用户管理」里告知，登录框不再泄露账号状态。
            recordFailure(req.getUsername());
            recordIpFailure(clientIp);
            logLogin(req.getUsername(), clientIp, userAgent, false, "账号不可用");
            throw new BizException(401, "用户名或密码错误");
        }

        if (!encoder.matches(req.getPassword(), user.getPassword())) {
            recordFailure(req.getUsername());
            recordIpFailure(clientIp);
            logLogin(req.getUsername(), clientIp, userAgent, false, "密码错误");
            throw new BizException(401, "用户名或密码错误");
        }

        recordSuccess(user.getUsername());
        touchLastLogin(user);
        logLogin(user.getUsername(), clientIp, userAgent, true, null);
        // 签发时带上密码版本号，改密后旧 token 自动作废
        String token = jwt.issue(user.getUsername(),
            user.getPwdVersion() == null ? 0 : user.getPwdVersion());
        String nickname = (user.getNickname() == null || user.getNickname().isBlank())
            ? user.getUsername()
            : user.getNickname();
        // 个人版一律按普通用户返回：遗留 ADMIN 数据不能在界面上变成特权身份
        boolean admin = platformAccounts == null ? user.isAdmin() : platformAccounts.effectiveAdmin(user);
        return new LoginResult(token, user.getUsername(), nickname, admin);
    }

    public static class LoginResult {
        @Getter
        private final String token;
        @Getter
        private final String username;
        @Getter
        private final String nickname;
        @Getter
        private final boolean admin;

        public LoginResult(String token, String username, String nickname, boolean admin) {
            this.token = token;
            this.username = username;
            this.nickname = nickname;
            this.admin = admin;
        }
    }

    public static class MeResult {
        @Getter
        private final String username;
        @Getter
        private final String nickname;

        public MeResult(String username, String nickname) {
            this.username = username;
            this.nickname = nickname;
        }
    }

    /** 账号的显示昵称；查不到或没设昵称时退回账号名。 */
    public String nicknameOf(String username) {
        if (username == null || username.isBlank()) {
            return "";
        }
        return userRepo.findByUsername(username)
            .map(u -> {
                String n = u.getNickname();
                return n == null || n.isBlank() ? username : n;
            })
            .orElse(username);
    }

    // ---------------- 登录防爆破 ----------------

    /** 已锁定则返回 true（期间无论密码对错一律拒）。顺带做惰性过期清理。 */
    public boolean isLocked(String username) {
        return isLockedIn(ACCOUNT_FAILURE + accountKey(username));
    }

    /** 来源 IP 是否因失败过多被锁。 */
    boolean isIpLocked(String ip) {
        return ip != null && isLockedIn(IP_FAILURE + ip);
    }

    private boolean isLockedIn(String key) {
        long now = clock.nowMillis();
        String state = authState.get(key, now);
        return state != null && now < FailRecord.decode(state).lockedUntil();
    }

    /** 密码错误记一次失败；窗口内达到阈值则开始锁定。 */
    public void recordFailure(String username) {
        recordFailureIn(ACCOUNT_FAILURE + accountKey(username), MAX_FAILS);
    }

    /** 来源 IP 维度记一次失败（与账号维度各自独立计数）。 */
    void recordIpFailure(String ip) {
        if (ip != null) {
            recordFailureIn(IP_FAILURE + ip, MAX_IP_FAILS);
        }
    }

    private void recordFailureIn(String key, int threshold) {
        for (;;) {
            long now = clock.nowMillis();
            String current = authState.get(key, now);
            FailRecord previous = current == null ? new FailRecord(0, now, 0) : FailRecord.decode(current);
            if (now < previous.lockedUntil()) return;
            boolean sameWindow = now - previous.firstFailAt() <= WINDOW_MS;
            long firstFailAt = sameWindow ? previous.firstFailAt() : now;
            int count = sameWindow ? previous.count() + 1 : 1;
            long lockedUntil = count >= threshold ? now + LOCK_MS : 0;
            long ttl = Math.max(firstFailAt + WINDOW_MS + 1, lockedUntil) - now;
            if (authState.replace(key, current, count + ":" + firstFailAt + ":" + lockedUntil, ttl, now)) return;
        }
    }

    /** 登录成功清零。 */
    public void recordSuccess(String username) {
        authState.remove(ACCOUNT_FAILURE + accountKey(username));
    }

    /** MySQL 的账号唯一索引不区分大小写，限流必须使用同一种账号身份。 */
    private static String accountKey(String username) {
        return username.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 记录最后登录时间；失败只记日志，不影响登录本身。
     *
     * <p>只更新这一个字段，不走 {@code save(user)} —— 登录时取到的实体是游离态，
     * save() 会把全部字段一起 merge 回去，可能悄悄撤销管理员并发的改密 / 改角色 / 停用。
     */
    private void touchLastLogin(SysUser user) {
        try {
            userRepo.touchLastLogin(user.getId(), Instant.now());
        } catch (RuntimeException e) {
            log.warn("记录 {} 最后登录时间失败：{}", user.getUsername(), e.getMessage());
        }
    }

    /** 仅测试可见：当前条目数（验证清理行为用）。 */
    int sizeForTest() {
        return ((AuthStateStore.Memory) authState).size(ACCOUNT_FAILURE, clock.nowMillis());
    }

    // ---------------- 初始管理员 ----------------

    @Override
    public void run(String... args) {
        // 不再需要显式指定迁移账号：旧 OWNER 一律落成 ADMIN，没有 Owner 的旧库也能正常启动
        if (platformAccounts != null) {
            platformAccounts.migrateLegacyOwner();
        }
        applyEntranceReset();
    }

    /**
     * CLI 恢复入口：启动参数 {@code --aiops.security-entrance.reset=off} 清除入口，
     * 或 {@code =<新路径>} 改成新路径。
     *
     * <p>只能由能在本机启动进程的人使用（需要服务器的启动权限或环境变量权限），
     * 平台没有提供任何匿名 HTTP 重置接口。
     */
    private void applyEntranceReset() {
        if (securityEntrances == null) {
            return;
        }
        String raw = env.getProperty(com.aiops.security.SecurityEntranceService.RESTORE_PROPERTY, "").trim();
        if (raw.isEmpty()) {
            return;
        }
        try {
            securityEntrances.restoreAtStartup(raw);
            log.warn("已通过本机启动参数恢复面板安全入口；使用后请移除此参数");
        } catch (RuntimeException e) {
            log.error("启动参数里的面板入口不合法，保持原配置不变：{}", e.getMessage());
        }
    }

    // ==================== 自助注册 ====================

    public static class RegisterRequest {

        @Getter @Setter
        @NotBlank(message = "账号不能为空")
        @Size(min = 3, max = 32, message = "账号长度需在 3~32 之间")
        @Pattern(regexp = "^[A-Za-z0-9_]+$", message = "仅允许字母、数字、下划线")
        private String username;

        @Getter @Setter
        @NotBlank(message = "密码不能为空")
        @Size(min = 4, max = 64, message = "密码长度需在 4~64 之间")
        private String password;

        @Getter @Setter
        @Size(max = MAX_NICKNAME_LENGTH, message = "昵称最长 64 个字符")
        private String nickname;

        @Getter @Setter
        @Size(max = 120, message = "邮箱最长 120 个字符")
        private String email;

        @Getter @Setter
        @Size(max = 12, message = "验证码格式不正确")
        private String code;

        @Getter @Setter
        private String deploymentMode;
        @Getter @Setter
        @Size(max = 256, message = "初始化凭据格式不正确")
        private String setupToken;
        @Getter @Setter
        @Size(max = 64, message = "邀请码格式不正确")
        private String inviteCode;
        public RegisterRequest() {
        }

        public RegisterRequest(String username, String password, String nickname) {
            this.username = username;
            this.password = password;
            this.nickname = nickname;
        }
    }

    public static class RegisterResult {
        @Getter
        private final String token;
        @Getter
        private final String username;
        @Getter
        private final String nickname;
        @Getter
        private final boolean owner;
        @Getter
        private final boolean admin;

        public RegisterResult(String token, String username, String nickname) {
            this(token, username, nickname, false);
        }

        public RegisterResult(String token, String username, String nickname, boolean owner) {
            this(token, username, nickname, owner, false);
        }

        public RegisterResult(String token, String username, String nickname, boolean owner, boolean admin) {
            this.token = token;
            this.username = username;
            this.nickname = nickname;
            this.owner = owner;
            this.admin = admin;
        }
    }

    /** 自助注册：校验、创建普通账号、按来源限流，并写审计。 */
    /** 注册页发送邮箱验证码。 */
    public void sendRegisterEmailCode(String email) {
        sendRegisterEmailCode(email, null);
    }

    public void sendRegisterEmailCode(String email, String inviteCode) {
        if (platformAccounts != null ? !platformAccounts.registrationAllowed() : !config.registrationEnabled()) {
            throw new BizException(403, "管理员已关闭自助注册");
        }
        if (!(config.personalMode() || config.registrationEmailVerify()) || emailCodes == null) {
            throw new BizException(400, "当前未开启邮箱验证");
        }
        if (platformAccounts != null && !config.personalMode()) platformAccounts.validateRegistrationInvite(inviteCode);
        String addr = email == null ? "" : email.trim();
        if (!EMAIL.matcher(addr).matches()) {
            throw new BizException(400, "邮箱格式不正确");
        }
        // 邮箱已被别的账号绑定就别发信了：既省一次邮件，也避免用户白等
        if (emailTaken(addr)) {
            throw new BizException(409, MSG_EMAIL_TAKEN);
        }
        emailCodes.send(addr);
    }

    /**
     * 找回密码：发送重置验证码。
     *
     * <p>账号不存在或未绑定邮箱时也返回成功 —— 否则这个接口会变成账号枚举器。
     *
     * <p>按来源 IP 限流：每个 IP 每小时最多 {@link #MAX_RESET_SENDS_PER_HOUR} 次，
     * 无论目标账号是否存在。没有这一层，脚本可以换着账号名（每个新邮箱各发一封）
     * 把 SMTP 配额打爆，把平台变成垃圾邮件发射器。账号维度只有邮箱级别的
     * 60 秒重发间隔，挡不住「一个 IP、无限个受害者」的发法。
     */
    public void sendResetCode(String account) {
        sendResetCode(account, null);
    }

    public void sendResetCode(String account, String clientIp) {
        String acc = account == null ? "" : account.trim();
        if (acc.isEmpty()) {
            throw new BizException(400, "请填写账号或邮箱");
        }
        if (!tryAcquireResetSend(clientIp)) {
            throw new BizException(429, "找回密码请求过于频繁，请稍后再试");
        }
        if (emailCodes == null) {
            throw new BizException(400, "邮件服务未开启，请联系管理员");
        }
        // 先检查全局配置：所有账号得到同一个错误，不会泄漏账号是否存在
        if (!emailCodes.mailReady()) {
            throw new BizException(400, "邮件服务尚未配置，请联系管理员");
        }
        SysUser u = findUserByAccount(acc);
        if (u != null && u.getEmail() != null && !u.getEmail().isBlank()) {
            emailCodes.send("reset", u.getEmail());
        }
    }

    /** 用邮箱验证码重置密码（内部调用，不按来源限流）。 */
    @org.springframework.transaction.annotation.Transactional
    public void resetPassword(String account, String code, String newPassword) {
        resetPassword(account, code, newPassword, null);
    }

    /** 用邮箱验证码重置密码。 */
    @org.springframework.transaction.annotation.Transactional
    public void resetPassword(String account, String code, String newPassword, String clientIp) {
        if (!tryAcquireResetAttempt(clientIp)) {
            throw new BizException(429, "找回密码请求过于频繁，请稍后再试");
        }
        if (emailCodes == null) {
            throw new BizException(400, "邮件服务未开启，请联系管理员");
        }
        SysUser u = findUserByAccount(account == null ? "" : account.trim());
        // 三种失败必须返回完全相同的文案：账号不存在、未绑定邮箱、验证码错误。
        // 否则这个公开接口会变成账号枚举器，绕过 sendResetCode 的防枚举处理。
        if (u == null || u.getEmail() == null || u.getEmail().isBlank()
            || !emailCodes.verify("reset", u.getEmail(), code)) {
            throw new BizException(400, "验证码不正确或已过期，请重新获取；若无法找回请联系管理员");
        }
        UserService.validatePasswordStrength(newPassword);
        u.setPassword(encoder.encode(newPassword));
        u.setPwdVersion((u.getPwdVersion() == null ? 0 : u.getPwdVersion()) + 1);
        userRepo.save(u);
        // 改密成功即清空登录失败计数：账号已通过邮箱验证找回，
        // 再让本人接着吃「失败次数过多」的锁就不合理了
        recordSuccess(u.getUsername());
        audit.record(null, u.getUsername(), "[账号操作] 通过邮箱验证重置密码",
            CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
    }

    private SysUser findUserByAccount(String account) {
        if (account.isEmpty()) {
            return null;
        }
        SysUser byName = userRepo.findByUsername(account.toLowerCase(java.util.Locale.ROOT))
            .orElse(null);
        if (byName != null) {
            return byName;
        }
        // 历史数据里可能存在同一邮箱绑了多个账号：findByEmailIgnoreCase 会抛
        // NonUniqueResultException 变成 500。这里用列表，多于此 1 个就不猜是谁，
        // 走统一提示（不暴露账号是否存在），由管理员去清理重复邮箱。
        List<SysUser> byEmail = userRepo.findAllByEmailIgnoreCase(account);
        if (byEmail.size() > 1) {
            log.warn("邮箱 {} 绑定了 {} 个账号，跳过按邮箱定位", account, byEmail.size());
            return null;
        }
        return byEmail.isEmpty() ? null : byEmail.get(0);
    }

    /** 注册用：这个邮箱是不是已经被别的账号绑定了。 */
    private boolean emailTaken(String email) {
        return !email.isEmpty() && userRepo.existsByEmailIgnoreCase(email);
    }

    private static final String MSG_EMAIL_TAKEN =
        "这个邮箱已经注册过账号了，请直接登录，或用「找回密码」重置";

    /** 令牌有效期（秒）：给 Cookie 设同样的 Max-Age，过期时间与 JWT 保持一致。 */
    public long tokenTtlSeconds() {
        return jwt.ttlSeconds();
    }

    public RegisterResult register(RegisterRequest req, String clientIp) {
        boolean initial = platformAccounts != null && platformAccounts.initialSetupRequired();
        if (platformAccounts != null ? !platformAccounts.registrationAllowed() : !config.registrationEnabled()) {
            throw new BizException(403, "管理员已关闭自助注册");
        }

        if (initial && !"personal".equals(req.getDeploymentMode()) && !"enterprise".equals(req.getDeploymentMode())) {
            throw new BizException(400, "请选择个人版或团队版");
        }
        boolean personalRegistration = !initial && platformAccounts != null && config.personalMode();
        if (!initial && platformAccounts != null && !personalRegistration) {
            platformAccounts.validateRegistrationInvite(req.getInviteCode());
        }
        boolean emailVerify = !initial && (personalRegistration || config.registrationEmailVerify());
        String email = req.getEmail() == null ? "" : req.getEmail().trim();
        if (initial || emailVerify || !email.isEmpty()) {
            if (email.isEmpty()) {
                throw new BizException(400, "请填写邮箱");
            }
            if (!EMAIL.matcher(email).matches()) {
                throw new BizException(400, "邮箱格式不正确");
            }
            // 邮箱唯一：一个邮箱只能绑一个账号（数据库暂无唯一索引，这里在应用层挡住）
            if (emailTaken(email)) {
                throw new BizException(409, MSG_EMAIL_TAKEN);
            }
        }
        if (emailVerify) {
            if (emailCodes == null) throw new BizException(503, "邮箱验证服务暂不可用");
            if (!emailCodes.verify(email, req.getCode())) {
                throw new BizException(400, "验证码不正确或已过期");
            }
        }

        // 快速拒绝错误凭据，避免匿名请求消耗密码哈希；事务内仍会重新校验。
        if (initial) verifyInitialProof(req.getSetupToken(), clientIp);

        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp;
        if (!tryAcquire(ip)) {
            throw new BizException(429, "注册过于频繁，请稍后再试");
        }

        boolean success = false;
        try {
            UserService.validateUsername(req.getUsername());
            UserService.validatePasswordStrength(req.getPassword());

            // 抢注黑名单：admin 尤其要紧 —— 系统的默认管理员叫这个名字，
            // 而唯一索引在 MySQL 默认排序规则下不区分大小写，Admin 与 admin 互撞。
            // 若管理员账号被删过又恰好被人注册了 Admin，启动时会按「已存在」跳过
            // 建管理员，结果是系统里再也没有管理员。
            if (!initial && UserService.isRegisterBlocked(req.getUsername())) {
                throw new BizException(400, "这个账号名不能使用，请换一个");
            }

            // 用户名统一按小写存：让 Admin / ADMIN / admin 在 Java 侧就撞在一起，
            // 不会等到数据库的唯一索引上才暴露（那时提示会是"名字被占用"这种含糊话）。
            String username = req.getUsername().trim().toLowerCase(java.util.Locale.ROOT);
            if (userRepo.findByUsername(username).isPresent()
                || audit.wasUsernameRetired(username)) {
                throw new BizException(400, MSG_USERNAME_TAKEN + username);
            }

            String nickname = req.getNickname() == null ? "" : req.getNickname().trim();
            if (nickname.isEmpty()) {
                nickname = username;
            }
            if (nickname.length() > MAX_NICKNAME_LENGTH) {
                throw new BizException(400, "昵称最长 64 个字符");
            }

            SysUser u = new SysUser();
            u.setUsername(username);
            u.setNickname(nickname);
            u.setEmail(email.isEmpty() ? null : email);
            u.setPassword(encoder.encode(req.getPassword()));
            u.setRole(SysUser.ROLE_USER);
            u.setStatus(1);
            u.setMustChangePassword(0);
            u.setPwdVersion(0);
            try {
                if (initial) u = platformAccounts.createInitialAccount(u, req.getDeploymentMode(), req.getSetupToken());
                else if (personalRegistration) u = platformAccounts.createPersonalAccount(u);
                else if (platformAccounts != null) u = platformAccounts.createMember(u, req.getInviteCode());
                else userRepo.save(u);
            } catch (DataIntegrityViolationException e) {
                // 并发同名注册：唯一约束兜底，提示与普通重名保持一致
                log.warn("注册保存冲突，按账号名占用处理：{}", username, e);
                throw new BizException(400, MSG_USERNAME_TAKEN + username);
            }
            // 账号已落库，此后的审计/签发失败不应再退还额度
            success = true;

            // 绑定邮箱后默认开启该用户的邮件提醒，省得再进设置页填一遍
            if (!email.isEmpty()) {
                try {
                    config.setAll(Map.of(
                        SystemConfigService.userMailEnabledKey(u.getId()), "true",
                        SystemConfigService.userMailAddressKey(u.getId()), email));
                } catch (RuntimeException e) {
                    log.warn("注册后写入邮件提醒配置失败：{}", e.getMessage());
                }
            }

            try {
                audit.record(null, username, "[账号操作] 自助注册新账号", CommandAudit.SOURCE_SYSTEM,
                    true, null, null, null, null, 0);
            } catch (RuntimeException e) {
                // 审计失败不能把「已建号」变成接口报错，否则客户端重试会提示账号已占用
                log.error("自助注册审计写入失败：{}", username, e);
            }
            log.info("新用户自助注册：{}（来源 {}）", username, ip);

            int pwdVersion = u.getPwdVersion() == null ? 0 : u.getPwdVersion();
            String token = jwt.issue(username, pwdVersion);
            return new RegisterResult(token, username, nickname, false,
                platformAccounts != null && platformAccounts.effectiveAdmin(u));
        } finally {
            release(ip, success);
        }
    }

    // ---------------- 注册频率限制 ----------------

    /** 首装凭据失败单独计数，不影响普通注册和登录的限流口径。 */
    void verifyInitialProof(String token, String clientIp) {
        String ip = clientIp == null || clientIp.isBlank() ? "unknown" : clientIp;
        long now = clock.nowMillis();
        synchronized (setupGlobalFailures) {
            evictSetupFailures(setupGlobalFailures.successes, now);
            if (setupGlobalFailures.successes.size() + setupGlobalFailures.inFlight >= MAX_SETUP_FAILURES) {
                throw new BizException(429, "初始化凭据尝试过于频繁，请稍后重试");
            }
            setupGlobalFailures.inFlight++;
        }
        boolean failed = false;
        try {
            boolean[] acquired = {false};
            setupFailureBuckets.compute(ip, (key, entry) -> {
                RateEntry value = entry == null ? new RateEntry() : entry;
                evictSetupFailures(value.successes, now);
                if (value.successes.size() + value.inFlight < MAX_SETUP_FAILURES) {
                    value.inFlight++; acquired[0] = true;
                }
                return value;
            });
            cleanupSetupFailures(now);
            if (!acquired[0]) throw new BizException(429, "初始化凭据尝试过于频繁，请稍后重试");
            try { platformAccounts.verifyInitialToken(token); }
            catch (BizException e) { failed = e.getCode() == 403; throw e; }
            finally {
                boolean record = failed;
                long completed = clock.nowMillis();
                setupFailureBuckets.computeIfPresent(ip, (key, entry) -> {
                    entry.inFlight--;
                    evictSetupFailures(entry.successes, completed);
                    if (record) entry.successes.addLast(completed);
                    return entry.inFlight == 0 && entry.successes.isEmpty() ? null : entry;
                });
            }
        } finally {
            synchronized (setupGlobalFailures) {
                setupGlobalFailures.inFlight--;
                long completed = clock.nowMillis();
                evictSetupFailures(setupGlobalFailures.successes, completed);
                if (failed) setupGlobalFailures.successes.addLast(completed);
            }
        }
    }

    private static void evictSetupFailures(Deque<Long> failures, long now) {
        while (!failures.isEmpty() && now - failures.peekFirst() >= SETUP_WINDOW_MS) failures.pollFirst();
    }
    private void cleanupSetupFailures(long now) {
        long last = setupCleanupAt.get();
        if (now - last < CLEANUP_INTERVAL_MS || !setupCleanupAt.compareAndSet(last, now)) return;
        for (String key : setupFailureBuckets.keySet()) setupFailureBuckets.computeIfPresent(key, (ignored, entry) -> {
            evictSetupFailures(entry.successes, now);
            return entry.inFlight == 0 && entry.successes.isEmpty() ? null : entry;
        });
    }

    /**
     * 原子占位：清理过期记录、检查已成功次数与在途请求数，未满则 inFlight++。
     * 判断与占位必须在同一个 compute 内完成，否则并发突刺能绕过上限。
     */
    boolean tryAcquire(String ip) {
        long now = clock.nowMillis();
        boolean[] allowed = {false};
        registrationBuckets.compute(ip, (k, entry) -> {
            RateEntry e = entry == null ? new RateEntry() : entry;
            evictExpired(e.successes, now);
            if (e.successes.size() + e.inFlight >= MAX_REGISTRATIONS) {
                allowed[0] = false;
            } else {
                e.inFlight++;
                allowed[0] = true;
            }
            return e;
        });
        cleanupRegistrationIfDue(now);
        return allowed[0];
    }

    /** 完成一次占位：成功则记为一次注册，失败则只释放在途计数。 */
    void release(String ip, boolean success) {
        long now = clock.nowMillis();
        registrationBuckets.compute(ip, (k, entry) -> {
            if (entry == null) {
                return null;
            }
            entry.inFlight--;
            if (success) {
                evictExpired(entry.successes, now);
                entry.successes.addLast(now);
            }
            return (entry.inFlight == 0 && entry.successes.isEmpty()) ? null : entry;
        });
    }

    /** 每 30 分钟惰性清理一次，移除窗口过期且无在途请求的来源条目。 */
    private void cleanupRegistrationIfDue(long now) {
        long last = regCleanupAt.get();
        if (now - last < CLEANUP_INTERVAL_MS || !regCleanupAt.compareAndSet(last, now)) {
            return;
        }
        for (String key : registrationBuckets.keySet()) {
            registrationBuckets.computeIfPresent(key, (k, entry) -> {
                evictExpired(entry.successes, now);
                return (entry.inFlight == 0 && entry.successes.isEmpty()) ? null : entry;
            });
        }
    }

    private static void evictExpired(Deque<Long> q, long now) {
        while (!q.isEmpty() && now - q.peekFirst() >= REG_WINDOW_MS) {
            q.pollFirst();
        }
    }

    // ---------------- 找回密码发信限流 ----------------

    /**
     * 来源 IP 一小时内第 {@link #MAX_RESET_SENDS_PER_HOUR} 次之后拒绝。
     *
     * <p>判定与占位原子完成；无来源信息（内部调用 / 测试）时放行。
     * 占位即计数：发信尝试本身就消耗 SMTP 资源，发失败也不退还额度。
     */
    boolean tryAcquireResetSend(String ip) {
        return ip == null || ip.isBlank()
            || resetLimiter.tryAcquire("auth:reset-send:" + ip, clock.nowMillis(), RESET_SEND_WINDOW);
    }

    /**
     * 提交重置密码的按 IP 限流。
     *
     * <p>判定与占位原子完成；无来源信息（内部调用 / 测试）时放行。
     * 攻击者不能靠「换账号、固定验证码」无限探测账号是否存在。
     */
    boolean tryAcquireResetAttempt(String ip) {
        return ip == null || ip.isBlank()
            || resetLimiter.tryAcquire("auth:reset-attempt:" + ip, clock.nowMillis(), RESET_ATTEMPT_WINDOW);
    }

    /**
     * 识别请求来源 IP。
     *
     * <p>只有直连对端在可信代理名单里时才采信 X-Forwarded-For，且取最后一跳；
     * 否则一律使用连接地址。
     *
     * <p><b>默认名单只有回环。</b>按 README 的部署方式，反代与后端在同一台机器上
     * （Caddy / Nginx 转发到 127.0.0.1:48080），所以直连对端就是 127.0.0.1。
     * 把整个内网（10.0.0.0/8、192.168.0.0/16、172.16.0.0/12）都当可信代理是错的：
     * 任何能连到后端的内网机器都能换着 X-Forwarded-For 值把限流计数键刷掉，
     * 「每小时 5 个」形同虚设。需要信任别的地址时用环境变量显式声明。
     */
    String clientIp(String remoteAddr, String forwardedFor) {
        if (!isTrustedProxy(remoteAddr, trustedProxies())
            || forwardedFor == null || forwardedFor.isBlank()) {
            return remoteAddr;
        }
        String[] hops = forwardedFor.split(",");
        String last = hops[hops.length - 1].trim();
        return last.isEmpty() ? remoteAddr : last;
    }

    /** 可信代理名单：默认只有回环，可用 AIOPS_TRUSTED_PROXIES 追加（逗号分隔）。 */
    private Set<String> trustedProxies() {
        String raw = env.getProperty(ENV_TRUSTED_PROXIES);
        if (raw == null || raw.isBlank()) {
            return LOOPBACK_PROXIES;
        }
        Set<String> out = new LinkedHashSet<>(LOOPBACK_PROXIES);
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    static boolean isTrustedProxy(String ip, Set<String> trusted) {
        if (ip == null) {
            return false;
        }
        // IPv4-mapped IPv6：::ffff:127.0.0.1 先剥掉前缀再按 IPv4 判断
        String addr = ip.regionMatches(true, 0, "::ffff:", 0, 7) ? ip.substring(7) : ip;
        return trusted.contains(addr);
    }
}
