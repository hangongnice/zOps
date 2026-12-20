package com.aiops.user;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
/** 一个平台账号（数据库表 sys_user）。 */
@Entity
@Table(name = "sys_user")
public class SysUser {
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(nullable = false, unique = true, length = 64)
    private String username;
    @Getter @Setter
    @Column(nullable = false, length = 100)
    private String password;
    @Getter @Setter
    @Column(length = 64)
    private String nickname;
    /** 绑定邮箱：注册时验证，也作为默认的邮件通知地址。 */
    @Getter @Setter
    @Column(length = 120)
    private String email;
    @Column(name = "team_selection_required", nullable = false)
    private Boolean teamSelectionRequired = false;
    public boolean isTeamSelectionRequired() { return Boolean.TRUE.equals(teamSelectionRequired); }
    public void setTeamSelectionRequired(boolean required) { teamSelectionRequired = required; }
    @Getter @Setter
    @Column(nullable = false)
    private Integer status = 1;
    public static final String ROLE_ADMIN = "ADMIN";
    /**
     * 历史角色：旧版本用「唯一所有者」独占平台。
     *
     * <p>现在没有所有者这一说：个人版里每个账号都是普通用户，团队版才有
     * 管理员/运维/只读。启动迁移会把旧 OWNER 落成 ADMIN（供团队版使用），
     * 这个常量只为兼容旧数据与迁移判断而保留，运行时不再给它任何特权。
     */
    public static final String ROLE_OWNER = "OWNER";
    public static final String ROLE_USER = "USER";
    /** Deleted or retired username: never authenticates and is never reassigned. */
    public static final int STATUS_RETIRED = 2;
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String role = ROLE_USER;

    /**
     * 执行模式天花板：用户自选的模式不能超过它。
     *
     * <p>默认 auto：普通写自动执行、危险档由自审把关。
     * 必须与 {@code sql/043_merge_approval_modes.sql} 的列默认值一致
     * （{@code DEFAULT 'auto'}）—— 实体默认值写成别的档位时，Hibernate 插入
     * 的一直是实体的值，数据库默认值永远不生效，新注册账号会被静默钉在更严的档上。
     * 管理员再按账号收紧；管理员本人不受此上限约束。
     */
    @Getter @Setter
    @Column(name = "max_permission_mode", nullable = false, length = 24)
    private String maxPermissionMode = "auto";

    /**
     * 是否允许使用「文件管理」：浏览目录、上传、下载、压缩、解压。
     *
     * <p>默认开启，与引入这个开关之前的行为一致；管理员可以按账号关掉。
     * 关闭后后端会直接拒绝这些接口，不是前端藏个按钮。
     */
    @Getter @Setter
    @Column(name = "file_access", nullable = false)
    private Boolean fileAccess = true;

    /**
     * 文件管理权限集，逗号分隔：list / upload / download / compress / extract。
     *
     * <p>空串表示一项都没有。默认全开，与引入细分之前的「一个总开关」一致。
     */
    @Getter @Setter
    @Column(name = "file_perms", nullable = false, length = 128)
    private String filePerms = "list,upload,download,compress,extract";

    /** 是否具备某一项文件权限。 */
    public boolean hasFilePerm(String perm) {
        if (filePerms == null || filePerms.isBlank()) {
            return false;
        }
        for (String p : filePerms.split(",")) {
            if (p.trim().equalsIgnoreCase(perm)) {
                return true;
            }
        }
        return false;
    }

    /** 角色取值是否合法（防止写进别的字符串）。 */
    public static boolean isLegalRole(String role) {
        return ROLE_ADMIN.equals(role) || ROLE_USER.equals(role);
    }
    @Getter @Setter
    @Column(name = "last_login_at")
    private Instant lastLoginAt;
    @Getter @Setter
    @Column(name = "must_change_password", nullable = false)
    private Integer mustChangePassword = 0;
    /**
     * 密码版本号，用于会话吊销。改密/重置密码时递增，签发 JWT 时写入 payload（pv）；
     * 拦截器校验 token 的 pv 与库中当前值，不一致视为无效，旧 token 全部作废。
     */
    @Getter @Setter
    @Column(name = "pwd_version", nullable = false)
    private Integer pwdVersion = 0;
    /** 企业版：默认团队 ID（NULL = 未设置）。 */
    @Getter @Setter
    @Column(name = "default_team_id")
    private Long defaultTeamId;
    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /**
     * 平台管理员：只在团队版生效，与团队内的 ADMIN/OPERATOR/READONLY 是两层不同概念。
     *
     * <p>OWNER 不在这里：旧角色只做数据兼容（启动迁移落成 ADMIN），
     * 有效权限不能再依赖它，否则等于给遗留标记留了一条绕过。
     */
    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role);
    }

    /** 旧数据的 OWNER 标记。没有运行时特权，仅用于迁移与兼容展示。 */
    public boolean isOwner() {
        return ROLE_OWNER.equals(role);
    }
}
