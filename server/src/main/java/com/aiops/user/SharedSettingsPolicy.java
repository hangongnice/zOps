package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 共享护栏、全局模式和 SMTP 的写入权限；不改变账号角色或个人设置。 */
@Component
public class SharedSettingsPolicy {
    public static final String PERSONAL_MANAGER_ID_KEY = "system.personal_settings_manager_id";
    private final UserRepositories.UserRepo users;
    private final com.aiops.repo.NoticeRepositories.SysConfigRepo settings;
    private final String personalManager;

    @org.springframework.beans.factory.annotation.Autowired
    public SharedSettingsPolicy(UserRepositories.UserRepo users,
            com.aiops.repo.NoticeRepositories.SysConfigRepo settings,
            @Value("${AIOPS_PERSONAL_SETTINGS_MANAGER:}") String personalManager) {
        this.users = users;
        this.settings = settings;
        this.personalManager = personalManager == null ? "" : personalManager.trim();
    }

    public SharedSettingsPolicy(IdentityPolicy identity, UserRepositories.UserRepo users,
            com.aiops.repo.NoticeRepositories.SysConfigRepo settings, String personalManager) {
        this(users, settings, personalManager);
    }

    public boolean canWrite(SysUser requester) {
        try { requireWrite(requester); return true; }
        catch (BizException denied) {
            if (denied.getCode() == 403) return false;
            throw denied;
        }
    }

    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.SERIALIZABLE,
        propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void write(SysUser requester, Runnable action) {
        settings.lockOwnerSlot().orElseThrow(() -> new BizException(503, "共享设置锁不可用"));
        String mode = settings.lockDeploymentMode().orElse("");
        requireWriteForMode(requester, mode);
        action.run();
    }

    public void requireWrite(SysUser requester) {
        String mode;
        try {
            mode = settings.findById(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE)
                .map(com.aiops.config.SysConfig::getValue).orElse("");
        } catch (RuntimeException e) {
            throw new BizException(503, "无法核实运行模式，请稍后重试");
        }
        requireWriteForMode(requester, mode, false);
    }

    /** 调用方持有切版锁时使用锁后从数据库读取的模式。空模式沿用旧个人库规则。 */
    public void requireWriteForMode(SysUser requester, String mode) {
        requireWriteForMode(requester, mode, true);
    }

    private void requireWriteForMode(SysUser requester, String mode, boolean locked) {
        String currentMode = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!currentMode.isEmpty() && !"personal".equals(currentMode) && !"enterprise".equals(currentMode)) {
            throw new BizException(503, "运行模式配置无效，请联系部署者");
        }
        if (requester == null || requester.getId() == null) throw new BizException(403, "账号不可用，无法修改共享设置");
        UserRepositories.UserRepo.CurrentIdentity snapshot;
        try { snapshot = (locked ? users.lockCurrentIdentity(requester.getId()) : users.findCurrentIdentity(requester.getId())).orElse(null); }
        catch (RuntimeException e) { throw new BizException(503, "无法核实账号状态，请稍后重试"); }
        if (snapshot == null || !Integer.valueOf(1).equals(snapshot.getStatus())
                || requester.getUsername() == null || !requester.getUsername().equals(snapshot.getUsername())) {
            throw new BizException(403, "当前账号不能修改共享设置");
        }
        SysUser current = new SysUser();
        current.setId(snapshot.getId()); current.setUsername(snapshot.getUsername());
        current.setStatus(snapshot.getStatus()); current.setRole(snapshot.getRole());
        if ("enterprise".equals(currentMode)) {
            if (SysUser.ROLE_ADMIN.equals(current.getRole())) return;
            throw new BizException(403, "当前账号不能修改共享设置");
        }
        java.util.Optional<String> recorded;
        try { recorded = locked ? settings.lockPersonalSettingsManager() : settings.findById(PERSONAL_MANAGER_ID_KEY)
            .map(record -> record.getValue() == null ? "" : record.getValue()); }
        catch (RuntimeException e) { throw new BizException(503, "无法核实共享设置管理人，请稍后重试"); }
        if (recorded.isPresent()) {
            long managerId;
            try {
                String raw = recorded.get();
                managerId = Long.parseLong(raw == null ? "" : raw.trim());
                if (managerId <= 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw new BizException(503, "共享设置管理人记录无效，请联系部署者");
            }
            if (managerId == current.getId()) return;
            throw new BizException(403, "只有首装时确定的共享安全管理人可以修改共享设置");
        }
        // 旧实例没有首装记录时，使用部署者显式指定的账号作为兼容路径。
        if (!personalManager.isBlank()) {
            if (personalManager.equalsIgnoreCase(current.getUsername())) return;
            throw new BizException(403, "只有部署者指定的可信管理账号可以修改共享设置");
        }
        long count;
        try { count = locked ? users.lockNonRetiredIds(SysUser.STATUS_RETIRED).size() : users.countByStatusNot(SysUser.STATUS_RETIRED); }
        catch (RuntimeException e) { throw new BizException(503, "无法核实账号数量，请稍后重试"); }
        if (count == 1) return;
        throw new BizException(403, "个人版多账号需要部署者设置 AIOPS_PERSONAL_SETTINGS_MANAGER 后才能修改共享设置");
    }
}
