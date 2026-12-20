package com.aiops.user;

import lombok.Getter;
import lombok.Setter;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.DbRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;
/** 账号的业务逻辑：新建、改资料、改密码、停用，以及防止最后一个管理员被降级或删掉。 */
@Service
public class UserService {
    private static final Logger log = LoggerFactory.getLogger(UserService.class);
    /**
     * 口令下限。商业产品不能接受 4 位 —— 4 位口令在离线爆破面前形同虚设，
     * 而本平台的账号能登录后台、录入 SSH 凭据、在全部主机上执行命令。
     * 前端各处的提示文案也统一成 8 位。
     */
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final String USERNAME_PATTERN = "^[A-Za-z0-9_]{3,32}$";
    // 保留名：这些字符串在系统内部另有含义，绝不能被注册成账号。
    // 「system」是 HostService / HostGroupService 用来表示「平台内部调用」的特权身份，
    // 归属检查遇到它会直接放行。若允许注册同名账号，注册者即可越过归属校验，
    // 看到并操作其他用户的全部主机与资源对象。
    // 注意：不要往里加「admin」—— 系统自带的管理员账号就叫这个名字，
    // 而它在代码里并不是特权身份（只有 system 是），加进去只会让启动自检误报。
    private static final Set<String> RESERVED_USERNAMES =
        Set.of("system", "root", "anonymous", "null", "undefined");
    /**
     * 注册黑名单：与「系统保留名」是两回事。
     *
     * <p>这里管的是「不许被别人抢注」的名字。最要紧的是 admin：
     * 系统的默认管理员就叫这个名字，而唯一索引在 MySQL 默认的大小写不敏感
     * 排序规则下，{@code Admin} 与 {@code admin} 会互撞。若管理员账号被删掉、
     * 又恰好有人注册了 {@code Admin}，启动时按「已存在」跳过建管理员 ——
     * 结果是系统里再也没有管理员。
     */
    private static final Set<String> REGISTER_BLOCKLIST =
        Set.of("admin", "administrator", "root", "system", "superuser", "test", "guest");
    private final UserRepositories.UserRepo repo;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final AuditQueryService audit;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.PlatformAccountService platformAccounts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService systemConfig;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.FullAutoAccessService fullAutoAccess;
    private final HostRepositories.HostRepo hostRepo;
    private final HostRepositories.HostGroupRepo groupRepo;
    private final SessionRepositories.SessionRepo sessionRepo;
    /** 定时任务与批量任务的归属也要跟着改名迁移；测试装配可能不带这两个仓储。 */
    private final TaskRepositories.ScheduledTaskRepo scheduleRepo;
    private final TaskRepositories.BatchTaskRepo batchTaskRepo;
    private final InspectRepositories.InspectionPolicyRepo inspectionRepo;
    /** 数据库实例登记也按用户名存归属；测试装配可能不带这个仓储。 */
    private final DbRepositories.DbInstanceRepo dbInstanceRepo;
    public UserService(UserRepositories.UserRepo repo, AuditQueryService audit,
                       HostRepositories.HostRepo hostRepo, HostRepositories.HostGroupRepo groupRepo,
                       SessionRepositories.SessionRepo sessionRepo) {
        this(repo, audit, hostRepo, groupRepo, sessionRepo, null, null, null, null);
    }

    public UserService(UserRepositories.UserRepo repo, AuditQueryService audit,
                       HostRepositories.HostRepo hostRepo, HostRepositories.HostGroupRepo groupRepo,
                       SessionRepositories.SessionRepo sessionRepo,
                       TaskRepositories.ScheduledTaskRepo scheduleRepo,
                       TaskRepositories.BatchTaskRepo batchTaskRepo) {
        this(repo, audit, hostRepo, groupRepo, sessionRepo, scheduleRepo, batchTaskRepo, null, null);
    }

    /** 兼容既有单测夹具：不带数据库登记仓储时，改名迁移会跳过 db_instance。 */
    public UserService(UserRepositories.UserRepo repo, AuditQueryService audit,
                       HostRepositories.HostRepo hostRepo, HostRepositories.HostGroupRepo groupRepo,
                       SessionRepositories.SessionRepo sessionRepo,
                       TaskRepositories.ScheduledTaskRepo scheduleRepo,
                       TaskRepositories.BatchTaskRepo batchTaskRepo,
                       InspectRepositories.InspectionPolicyRepo inspectionRepo) {
        this(repo, audit, hostRepo, groupRepo, sessionRepo, scheduleRepo, batchTaskRepo,
            inspectionRepo, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public UserService(UserRepositories.UserRepo repo, AuditQueryService audit,
                       HostRepositories.HostRepo hostRepo, HostRepositories.HostGroupRepo groupRepo,
                       SessionRepositories.SessionRepo sessionRepo,
                       TaskRepositories.ScheduledTaskRepo scheduleRepo,
                       TaskRepositories.BatchTaskRepo batchTaskRepo,
                       InspectRepositories.InspectionPolicyRepo inspectionRepo,
                       DbRepositories.DbInstanceRepo dbInstanceRepo) {
        this.repo = repo;
        this.audit = audit;
        this.hostRepo = hostRepo;
        this.groupRepo = groupRepo;
        this.sessionRepo = sessionRepo;
        this.scheduleRepo = scheduleRepo;
        this.batchTaskRepo = batchTaskRepo;
        this.inspectionRepo = inspectionRepo;
        this.dbInstanceRepo = dbInstanceRepo;
    }

    /** 只读视图；字段顺序就是 JSON 字段顺序，改名会改变接口合同。 */
    public record UserView(Long id, String username, String nickname, String role,
                           Integer status, String lastLoginAt, Integer mustChangePassword,
                           String createdAt, String maxPermissionMode, Boolean fileAccess,
                           String filePerms, String email, boolean activeBan) {
    }

    private static UserView toView(SysUser u, boolean activeBan) {
        return new UserView(u.getId(), u.getUsername(), u.getNickname(), u.getRole(),
            u.getStatus(),
            u.getLastLoginAt() == null ? null : u.getLastLoginAt().toString(),
            u.getMustChangePassword(),
            u.getCreatedAt() == null ? null : u.getCreatedAt().toString(),
            u.getMaxPermissionMode(),
            u.getFileAccess(),
            u.getFilePerms(),
            u.getEmail(), activeBan);
    }

    @Transactional(readOnly = true)
    public List<UserView> list() {
        List<SysUser> all = repo.findAllByOrderByIdAsc();
        Set<Long> bans = Set.copyOf(repo.activeBanUserIds());
        List<UserView> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (!Integer.valueOf(SysUser.STATUS_RETIRED).equals(all.get(i).getStatus())) {
                out.add(toView(all.get(i), bans.contains(all.get(i).getId())));
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public SysUser require(Long id) {
        SysUser u = repo.findById(id).orElse(null);
        if (u == null || Integer.valueOf(SysUser.STATUS_RETIRED).equals(u.getStatus())) {
            throw new BizException(404, "账号不存在：" + id);
        }
        return u;
    }

    public static void validatePasswordStrength(String raw) {
        if (raw == null || raw.length() < MIN_PASSWORD_LENGTH) {
            throw new BizException(400, "密码至少 " + MIN_PASSWORD_LENGTH + " 位");
        }
        if (raw.length() > 64) {
            throw new BizException(400, "密码最长 64 位");
        }
        if (raw.trim().isEmpty()) {
            throw new BizException(400, "密码不能全是空白字符");
        }

        boolean allDigits = true;
        for (int i = 0; i < raw.length(); i++) {
            if (!Character.isDigit(raw.charAt(i))) {
                allDigits = false;
                break;
            }
        }
        if (allDigits) {
            throw new BizException(400, "密码不能是纯数字，请混合字母或符号");
        }
    }

    /** 该名字是否为系统保留名（见 {@link #RESERVED_USERNAMES}）。大小写不敏感。 */
    public static boolean isReservedUsername(String username) {
        return username != null && RESERVED_USERNAMES.contains(username.toLowerCase());
    }

    /**
     * 该名字是否禁止自助注册（见 {@link #REGISTER_BLOCKLIST}）。大小写不敏感。
     *
     * <p>与 {@link #isReservedUsername} 分开：保留名是「代码里的特权身份」，
     * 黑名单是「不许被别人抢注的名字」，两者的后果不同。
     */
    public static boolean isRegisterBlocked(String username) {
        return username != null && REGISTER_BLOCKLIST.contains(username.toLowerCase());
    }

    public static void validateUsername(String username) {
        if (username == null || !username.matches(USERNAME_PATTERN)) {
            throw new BizException(400, "账号名需为 3~32 位的字母、数字或下划线");
        }
        // 大小写不敏感地比对保留名：登录校验按原样比对，但提前挡掉可避免歧义与后续改动踩坑。
        if (RESERVED_USERNAMES.contains(username.toLowerCase())) {
            throw new BizException(400, "该账号名是系统保留名，请换一个");
        }
    }

    @Transactional
    public void changeOwnPassword(String username, String oldPassword, String newPassword) {
        SysUser u = repo.findByUsername(username).orElse(null);
        if (u == null) {
            throw new BizException(404, "账号不存在");
        }

        if (oldPassword == null || !encoder.matches(oldPassword, u.getPassword())) {
            throw new BizException(400, "当前密码不正确");
        }
        if (encoder.matches(newPassword, u.getPassword())) {
            throw new BizException(400, "新密码不能与当前密码相同");
        }
        validatePasswordStrength(newPassword);

        u.setPassword(encoder.encode(newPassword));
        u.setMustChangePassword(0);
        bumpPwdVersion(u);
        repo.save(u);

        audit.record(null, username, "[账号操作] 修改自己的密码", "SYSTEM",
            true, null, null, null, null, 0);
        log.info("用户 {} 修改了自己的密码", username);
    }

    @Transactional
    public void changeOwnEmail(String username, String email, String password) {
        SysUser u = repo.findByUsername(username).orElse(null);
        if (u == null || !Integer.valueOf(1).equals(u.getStatus())) {
            throw new BizException(401, "账号不可用，请重新登录");
        }
        if (password == null || !encoder.matches(password, u.getPassword())) {
            throw new BizException(400, "当前密码不正确");
        }
        if (email == null || email.isBlank()) {
            throw new BizException(400, "请输入邮箱地址");
        }
        if (email.trim().length() > 120) {
            throw new BizException(400, "邮箱地址最长 120 个字符");
        }
        String changed = applyEmail(u, email);
        if (changed == null) return;
        repo.save(u);
        audit.record(null, username, "[账号操作] 修改自己的绑定邮箱", "SYSTEM",
            true, null, null, null, null, 0);
    }

    @Transactional
    public void updateOwnNickname(String username, String nickname) {
        SysUser u = repo.findByUsername(username).orElse(null);
        if (u == null) {
            throw new BizException(404, "账号不存在");
        }
        String trimmed = nickname == null ? "" : nickname.trim();
        if (trimmed.isEmpty()) {
            throw new BizException(400, "请输入昵称");
        }
        if (trimmed.length() > 64) {
            throw new BizException(400, "昵称最长 64 个字符");
        }
        u.setNickname(trimmed);
        repo.save(u);
        audit.record(null, username, "[账号操作] 修改自己的昵称", "SYSTEM",
            true, null, null, null, null, 0);
        log.info("用户 {} 修改了自己的昵称", username);
    }

    /**
     * 改密/重置密码必须递增 pwd_version，使该用户已签发的 token 全部作废，
     * 被盗号的会话可通过改密夺回。
     */
    private static void bumpPwdVersion(SysUser u) {
        int cur = u.getPwdVersion() == null ? 0 : u.getPwdVersion();
        u.setPwdVersion(cur + 1);
    }

    public static class CreateUserRequest {
        @Getter @Setter
        private String username;
        @Getter @Setter
        private String nickname;
        @Getter @Setter
        private String password;
        @Getter @Setter
        private String role;

        public CreateUserRequest() {
        }

        public CreateUserRequest(String username, String nickname, String password, String role) {
            this.username = username;
            this.nickname = nickname;
            this.password = password;
            this.role = role;
        }
    }

    @Transactional
    public UserView create(CreateUserRequest req, String operator) {
        if (platformAccounts != null) platformAccounts.assertCanCreateAccount();
        validateUsername(req.getUsername());
        validatePasswordStrength(req.getPassword());
        String role = (req.getRole() == null || req.getRole().isBlank()) ? SysUser.ROLE_USER : req.getRole();
        if (platformAccounts != null && !SysUser.ROLE_USER.equals(role))
            throw new BizException(403, "平台管理权由所有者保留，请在团队中分配组长或组员");
        if (!SysUser.isLegalRole(role)) {
            throw new BizException(400, "角色只能是 ADMIN 或 USER");
        }
        if (repo.findByUsername(req.getUsername()).isPresent()
            || audit.wasUsernameRetired(req.getUsername())) {
            throw new BizException(400, "账号名已存在：" + req.getUsername());
        }

        SysUser u = new SysUser();
        u.setUsername(req.getUsername());
        u.setNickname(req.getNickname() == null || req.getNickname().isBlank()
            ? req.getUsername() : req.getNickname());
        u.setPassword(encoder.encode(req.getPassword()));
        u.setRole(role);
        u.setStatus(1);
        repo.save(u);

        audit.record(null, operator,
            "[账号操作] 新建账号 " + req.getUsername() + "（角色 " + role + "）", "SYSTEM",
            true, null, null, null, null, 0);
        log.info("{} 新建了账号 {}（角色 {}）", operator, req.getUsername(), role);

        return toView(u, false);
    }

    /** 合法的文件权限项，顺序即前端展示顺序。 */
    public static final java.util.List<String> FILE_PERMS =
        java.util.List.of("list", "upload", "download", "compress", "extract");

    /**
     * 清洗权限集：只保留已知项、去重、按固定顺序排列。
     *
     * <p>未知值一律丢弃，避免把拼错的权限名写进库里、之后永远不生效又查不出原因。
     */
    static String cleanFilePerms(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        java.util.Set<String> want = new java.util.HashSet<>();
        for (String p : raw.split(",")) {
            String t = p.trim().toLowerCase(java.util.Locale.ROOT);
            if (FILE_PERMS.contains(t)) {
                want.add(t);
            }
        }
        return FILE_PERMS.stream().filter(want::contains)
            .collect(java.util.stream.Collectors.joining(","));
    }

    public static class UpdateUserRequest {
        @Getter @Setter
        private String username;
        @Getter @Setter
        private String nickname;
        @Getter @Setter
        private String role;
        @Getter @Setter
        private Integer status;
        /** 审批模式上限：plan / default / auto 等。 */
        @Getter @Setter
        private String maxPermissionMode;
        /** 是否允许使用文件管理；null 表示不改。 */
        @Getter @Setter
        private Boolean fileAccess;
        /** 具体文件权限集，逗号分隔；null 表示不改。 */
        @Getter @Setter
        private String filePerms;

        /** 绑定邮箱；空字符串表示解绑。 */
        @Getter @Setter
        private String email;

        public UpdateUserRequest() {
        }

        public UpdateUserRequest(String username, String nickname, String role, Integer status) {
            this.username = username;
            this.nickname = nickname;
            this.role = role;
            this.status = status;
        }
    }

    @Transactional
    public UpdateResult update(Long id, UpdateUserRequest req, String operator) {
        SysUser u = repo.lockById(id)
                .filter(row -> !Integer.valueOf(SysUser.STATUS_RETIRED).equals(row.getStatus()))
                .orElseThrow(() -> new BizException(404, "账号不存在"));
        boolean activeBan = repo.activeBanCount(id) > 0;
        if (req.getStatus() != null && activeBan)
            throw new BizException(409, "账号存在生效中的封禁，请先到账号限制页面核对并解除");
        StringBuilder changes = new StringBuilder();

        RenameOutcome rename = applyUsername(u, req.getUsername(), operator);
        String retiredUsername = rename.retiredName();
        boolean selfRenamed = rename.selfRenamed();
        appendChange(changes, rename.change());

        appendChange(changes, applyNickname(u, req.getNickname()));
        appendChange(changes, applyRole(u, req.getRole()));
        appendChange(changes, applyStatus(u, req.getStatus(), operator));
        appendChange(changes, applyEmail(u, req.getEmail()));
        appendChange(changes, applyMaxPermissionMode(u, req.getMaxPermissionMode(), operator));
        appendChange(changes, applyFileAccess(u, req.getFileAccess()));
        appendChange(changes, applyFilePerms(u, req.getFilePerms()));

        if (changes.isEmpty()) {
            return new UpdateResult(toView(u, activeBan), false);
        }
        repo.save(u);
        if (retiredUsername != null) {
            // Preserve the former name so an old JWT or an overlooked legacy resource
            // can never be inherited by a newly registered account with that name.
            repo.flush();
            repo.save(retiredUsername(retiredUsername));
        }

        audit.record(null, operator,
            "[账号操作] 修改账号 " + u.getUsername() + "：" + changes.toString().trim(), "SYSTEM",
            true, null, null, null, null, 0);
        log.info("{} 修改了账号 {}：{}", operator, u.getUsername(), changes.toString().trim());

        return new UpdateResult(toView(u, activeBan), selfRenamed);
    }

    /** 只在确实改了东西时才往变更摘要里追加。 */
    private static void appendChange(StringBuilder changes, String change) {
        if (change != null && !change.isEmpty()) {
            changes.append(change);
        }
    }

    /** 改名的结果：变更描述、需要保留的旧名、以及「改的是不是自己」。 */
    private record RenameOutcome(String change, String retiredName, boolean selfRenamed) {}

    /** 改账号名；真正改名时顺带迁移归属，并返回旧名用于占位。 */
    private RenameOutcome applyUsername(SysUser u, String raw, String operator) {
        if (raw == null || raw.isBlank() || raw.equals(u.getUsername())) {
            return new RenameOutcome(null, null, false);
        }
        String newName = raw.trim();
        validateUsername(newName);
        if (repo.findByUsername(newName).isPresent() || audit.wasUsernameRetired(newName)) {
            throw new BizException(400, "账号名已被占用：" + newName);
        }
        String old = u.getUsername();
        u.setUsername(newName);
        migrateOwnedResources(old, newName);
        return new RenameOutcome("账号名 " + old + "→" + newName + " ", old, old.equals(operator));
    }

    /**
     * 把按用户名存储的归属迁到新名字。
     *
     * <p>但**审计不迁移**：command_audit 是「只增不改不删」的追溯依据，批量改写历史记录的
     * operator 会让事后分不清「改名前的操作」与「改名后的操作」，界面承诺给管理员的
     * "审计不可篡改"也就落空了。
     * 代价（如实说明）：该账号在自己视图里只能看到改名之后的审计记录；
     * 改名之前的记录仍以旧名保留在审计中，管理员可见并可据此查询。
     * 改名动作本身会作为一条新的审计记录留下，新旧名据此可以对上。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.repo.AlertRepositories.AlertRuleRepo alertRules;

    private void migrateOwnedResources(String old, String newName) {
        // 与主机归属一起迁移个人规则；全局规则的历史创建人不改写。
        if (alertRules != null) alertRules.renamePersonalOwner(old, newName);
        List<Host> owned = hostRepo.findByCreatedBy(old);
        for (Host h : owned) {
            h.setCreatedBy(newName);
        }
        if (!owned.isEmpty()) {
            hostRepo.saveAll(owned);
        }
        groupRepo.renameOwner(old, newName);
        sessionRepo.renameOwner(old, newName);
        // 定时任务与批量任务也按用户名存归属。漏迁的后果是「改名后自己的
        // 定时任务全部 403」，而 tick() 每分钟静默失败一次，界面上毫无提示。
        if (scheduleRepo != null) {
            scheduleRepo.renameOwner(old, newName);
        }
        if (batchTaskRepo != null) {
            batchTaskRepo.renameOwner(old, newName);
        }
        if (inspectionRepo != null) {
            inspectionRepo.renameOwner(old, newName);
        }
        // 数据库实例登记也按用户名归属；漏迁会让改名后的本人看不到自己的实例。
        if (dbInstanceRepo != null) {
            dbInstanceRepo.renameOwner(old, newName);
        }
    }

    private static String applyNickname(SysUser u, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        u.setNickname(raw);
        return "昵称 ";
    }

    private String applyRole(SysUser u, String raw) {
        if (platformAccounts != null && platformAccounts.personalMode()) {
            throw new BizException(403, "个人版没有角色区分；团队角色请在团队里分配");
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (!SysUser.isLegalRole(raw)) {
            throw new BizException(400, "角色只能是 ADMIN 或 USER");
        }
        if (platformAccounts != null && !SysUser.ROLE_USER.equals(raw))
            throw new BizException(403, "请在团队中分配组长或组员");
        if (raw.equals(u.getRole())) {
            return null;
        }
        if (u.isAdmin() && SysUser.ROLE_USER.equals(raw)) {
            ensureNotLastAdmin(u, "降级");
        }
        u.setRole(raw);
        return "角色→" + raw + " ";
    }

    private String applyStatus(SysUser u, Integer raw, String operator) {
        if (raw == null) {
            return null;
        }
        if (raw != 0 && raw != 1) {
            throw new BizException(400, "状态只能是 1（启用）或 0（禁用）");
        }
        if (raw.equals(u.getStatus())) {
            return null;
        }
        if (raw == 0) {
            if (u.getUsername().equals(operator)) {
                throw new BizException(400, "不能禁用自己当前登录的账号");
            }
            if (u.isAdmin()) {
                ensureNotLastAdmin(u, "禁用");
            }
        }
        u.setStatus(raw);
        return raw == 1 ? "启用 " : "禁用 ";
    }

    private String applyEmail(SysUser u, String raw) {
        if (raw == null) {
            return null;
        }
        String email = raw.trim();
        if (email.isEmpty()) {
            if (u.getEmail() != null && !u.getEmail().isBlank()) {
                u.setEmail(null);
                return "解绑邮箱 ";
            }
            return null;
        }
        if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new BizException(400, "邮箱格式不正确");
        }
        if (email.equalsIgnoreCase(u.getEmail() == null ? "" : u.getEmail())) {
            return null;
        }
        // 与注册同一条规则：一个邮箱只能绑一个账号。注册端在应用层挡了，
        // 这里不挡的话，管理员改资料就能制造重复绑定 —— 之后这个邮箱
        // 无法用于找回密码（按邮箱定位到多个账号时系统会拒绝猜测是谁）
        boolean takenByOther = repo.findAllByEmailIgnoreCase(email).stream()
            .anyMatch(other -> !other.getId().equals(u.getId()));
        if (takenByOther) {
            throw new BizException(409, "这个邮箱已被其他账号绑定");
        }
        u.setEmail(email);
        return "邮箱→" + email + " ";
    }

    private String applyMaxPermissionMode(SysUser u, String raw, String operator) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        com.aiops.config.PermissionMode m = com.aiops.config.PermissionMode.fromWire(raw);
        if (m == null) {
            throw new BizException(400, "不支持的审批模式：" + raw);
        }
        if (m == com.aiops.config.PermissionMode.FULL_AUTO
            && systemConfig != null && !systemConfig.personalMode() && !systemConfig.teamFullAutoEnabled()) {
            throw new BizException(400, "请先开启团队版「全自动完全放行」总开关，再给成员开放该权限");
        }
        String previous = u.getMaxPermissionMode();
        if (m.wire().equals(previous)) {
            if (m == com.aiops.config.PermissionMode.FULL_AUTO && fullAutoAccess != null) {
                fullAutoAccess.ensureDirectGrant(u, operator);
            }
            return null;
        }
        u.setMaxPermissionMode(m.wire());
        if (fullAutoAccess != null) {
            if (m == com.aiops.config.PermissionMode.FULL_AUTO) {
                fullAutoAccess.ensureDirectGrant(u, operator);
            } else if (com.aiops.config.PermissionMode.FULL_AUTO.wire().equalsIgnoreCase(previous)) {
                fullAutoAccess.revokeAllForUser(u.getId(), operator, "管理员调低审批模式上限");
            }
        }
        return "审批模式上限→" + m.wire() + " ";
    }

    private static String applyFileAccess(SysUser u, Boolean raw) {
        if (raw == null) {
            return null;
        }
        boolean want = raw;
        boolean now = Boolean.TRUE.equals(u.getFileAccess());
        if (want == now) {
            return null;
        }
        u.setFileAccess(want);
        // 总开关与权限集保持一致：关掉就清空权限，打开就恢复全开
        u.setFilePerms(want ? "list,upload,download,compress,extract" : "");
        return want ? "文件管理→开启 " : "文件管理→关闭 ";
    }

    private static String applyFilePerms(SysUser u, String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = cleanFilePerms(raw);
        if (cleaned.equals(u.getFilePerms())) {
            return null;
        }
        u.setFilePerms(cleaned);
        // 有任意一项权限就等于总开关打开
        u.setFileAccess(!cleaned.isEmpty());
        return "文件权限→" + (cleaned.isEmpty() ? "无" : cleaned) + " ";
    }

    public static class UpdateResult {
        @Getter
        private final UserView user;
        @Getter
        private final boolean selfRenamed;

        public UpdateResult(UserView user, boolean selfRenamed) {
            this.user = user;
            this.selfRenamed = selfRenamed;
        }
    }

    public static class ResetPasswordRequest {
        @Getter @Setter
        private String newPassword;

        public ResetPasswordRequest() {
        }

        public ResetPasswordRequest(String newPassword) {
            this.newPassword = newPassword;
        }
    }

    @Transactional
    public void resetPassword(Long id, String newPassword, String operator) {
        SysUser u = require(id);
        validatePasswordStrength(newPassword);

        boolean self = u.getUsername().equals(operator);
        u.setPassword(encoder.encode(newPassword));
        // 重置后不再强制用户下次登录改密：管理员设的密码可以直接使用。
        // 同时把历史上可能残留的「待改密」标记清掉，避免用户被旧标记卡住。
        u.setMustChangePassword(0);
        bumpPwdVersion(u);
        repo.save(u);

        if (self) {
            audit.record(null, operator, "[账号操作] 修改自己的密码", "SYSTEM",
                true, null, null, null, null, 0);
            log.info("用户 {} 修改了自己的密码", operator);
        } else {
            audit.record(null, operator,
                "[账号操作] 重置账号 " + u.getUsername() + " 的密码", "SYSTEM",
                true, null, null, null, null, 0);
            log.info("{} 重置了账号 {} 的密码", operator, u.getUsername());
        }
    }

    @Transactional
    public void delete(Long id, String operator) {
        // 与团队创建争用同一账号行，避免检查之后又产生新的所有权。
        SysUser u = repo.lockById(id).filter(user -> !Integer.valueOf(SysUser.STATUS_RETIRED).equals(user.getStatus()))
            .orElseThrow(() -> new BizException(404, "账号不存在：" + id));
        if (u.getUsername().equals(operator)) {
            throw new BizException(400, "不能删除自己当前登录的账号");
        }
        if (u.isAdmin()) {
            ensureNotLastAdmin(u, "删除");
        }

        String name = u.getUsername();

        List<String> ownedTeams = repo.activeTeamNamesOwnedBy(id);
        if (!ownedTeams.isEmpty()) {
            throw new BizException(409, "该账号仍是以下团队的所有者，请由本人先处理团队再删除账号：" + String.join("、", ownedTeams));
        }

        // 主机归属按用户名存，而「只有添加者本人能改删、管理员也不例外」是硬规则
        // （见 HostService.assertCanManage）。直接删账号会让这些主机变成谁也管不了的
        // 孤儿：不能编辑、不能删除、也不能拿它执行命令 —— 只能进数据库改。
        // 所以先拦住，让管理员显式处理这些主机，而不是留下一个看不见的坑。
        List<Host> owned = hostRepo.findByCreatedBy(name);
        if (owned != null && !owned.isEmpty()) {
            throw new BizException(400,
                "这个账号名下还有 " + owned.size() + " 台主机。删除后它们会变成没人能管理的孤儿，"
                    + "所以先拒绝这次删除。请先在「主机管理」里把这些主机删除（或改用其他账号重新录入），"
                    + "再回来删除账号。");
        }

        // Retain the unique username as a permanent tombstone. Deleting the row
        // would let a later account inherit username-owned SSH hosts and revive
        // an unexpired username/pwd_version token.
        u.setStatus(SysUser.STATUS_RETIRED);
        u.setPassword(encoder.encode(java.util.UUID.randomUUID().toString()));
        bumpPwdVersion(u);
        u.setEmail(null);
        repo.save(u);
        repo.deleteRetiredAvatar(id);
        if (scheduleRepo != null) {
            scheduleRepo.disableByOwner(name);
        }
        if (inspectionRepo != null) {
            inspectionRepo.disableByOwner(name);
        }

        audit.record(null, operator, "[账号操作] 删除账号 " + name, "SYSTEM",
            true, null, null, null, null, 0);
        log.warn("{} 删除了账号 {}", operator, name);
    }

    private SysUser retiredUsername(String username) {
        SysUser tombstone = new SysUser();
        tombstone.setUsername(username);
        tombstone.setNickname(username);
        tombstone.setPassword(encoder.encode(java.util.UUID.randomUUID().toString()));
        tombstone.setStatus(SysUser.STATUS_RETIRED);
        tombstone.setRole(SysUser.ROLE_USER);
        return tombstone;
    }

    private void ensureNotLastAdmin(SysUser target, String action) {
        List<SysUser> all = repo.findAll();
        long remaining = 0;
        for (int i = 0; i < all.size(); i++) {
            SysUser x = all.get(i);
            if (x.getId().equals(target.getId())) {
                continue;
            }
            if (!x.isAdmin()) {
                continue;
            }
            if (x.getStatus() == null || x.getStatus() != 1) {
                continue;
            }
            remaining++;
        }
        if (remaining == 0) {
            throw new BizException(400,
                "系统必须保留至少一个启用状态的管理员，不能" + action + "最后一个");
        }
    }
}
