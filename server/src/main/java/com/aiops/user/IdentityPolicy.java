package com.aiops.user;

import com.aiops.config.SystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 有效平台身份判定。
 *
 * <p>没有「所有者」：个人版里任何账号都是普通用户（遗留 ADMIN/OWNER 数据不产生特权），
 * 团队版才有平台管理员（{@code SysUser.ROLE_ADMIN}）。
 *
 * <p>刻意做成可注入组件而不是静态全局开关：静态模式会让同一实体的权限随
 * 别的上下文/事务变化，也会让单测之间串状态。{@link SysUser#isAdmin()} 保持纯角色判断。
 */
@Component
public class IdentityPolicy {

    private final SystemConfigService config;
    @Autowired(required = false)
    private SharedSettingsPolicy shared;

    @Autowired
    public IdentityPolicy(SystemConfigService config) {
        this.config = config;
    }

    /** 个人版：没有角色概念。 */
    public boolean personalMode() {
        return config != null && config.personalMode();
    }

    /** 有效平台管理员：个人版恒 false；团队版只看平台 ADMIN。团队内 ADMIN 是另一层。 */
    public boolean isPlatformAdmin(SysUser user) {
        if (user == null || personalMode()) {
            return false;
        }
        // 被停用的账号不算管理员：权限判定不能只看角色，状态同样要当前有效
        if (!Integer.valueOf(1).equals(user.getStatus())) {
            return false;
        }
        return SysUser.ROLE_ADMIN.equals(user.getRole());
    }

    /** 对外展示的有效角色：个人版固定 USER。 */
    public String effectiveRole(SysUser user) {
        if (personalMode() || user == null) {
            return SysUser.ROLE_USER;
        }
        // 旧 OWNER 只是迁移兼容标记，对外一律按 ADMIN 展示，避免再出现「所有者」身份
        if (SysUser.ROLE_OWNER.equals(user.getRole())) {
            return SysUser.ROLE_ADMIN;
        }
        return user.getRole();
    }

    /** 个人版共享设置管理人不具有账号管理权限。 */
    public boolean canManagePanelSettings(SysUser user) {
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return false;
        }
        return personalMode() ? shared != null && shared.canWrite(user) : isPlatformAdmin(user);
    }

    /** 账号管理、平台治理这类全平台视图：个人版一律拒绝（没有「管理员账号」这个分区）。 */
    public boolean canGovernPlatform(SysUser user) {
        return !personalMode() && isPlatformAdmin(user);
    }
}
