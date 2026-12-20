package com.aiops.config;

import com.aiops.llm.LlmUserContext;
import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 管理员天花板：用户自选的执行模式不能超过账号上限，管理员本人不受限。 */
class SystemConfigServiceCapTest {

    private final Map<String, SysConfig> rows = new LinkedHashMap<>();
    private final Map<Long, SysUser> users = new LinkedHashMap<>();

    private SystemConfigService service() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenAnswer(inv -> List.copyOf(rows.values()));
        when(repo.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get(inv.getArgument(0))));
        when(repo.save(any(SysConfig.class))).thenAnswer(inv -> {
            SysConfig c = inv.getArgument(0);
            rows.put(c.getKey(), c);
            return c;
        });
        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        when(userRepo.findById(any()))
            .thenAnswer(inv -> Optional.ofNullable(users.get(inv.getArgument(0))));
        return new SystemConfigService(repo, userRepo);
    }

    private SysUser user(long id, String role, String maxMode) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername("u" + id);
        u.setRole(role);
        u.setMaxPermissionMode(maxMode);
        users.put(id, u);
        return u;
    }

    @AfterEach
    void tearDown() {
        LlmUserContext.clear();
        users.clear();
        rows.clear();
    }

    @Test
    void userChoiceAboveCap_isClamped() {
        user(7L, SysUser.ROLE_USER, "default");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(7L), "bypassPermissions");

        LlmUserContext.set(7L);
        assertEquals(PermissionMode.DEFAULT, config.permissionMode(),
            "用户自选 bypass，但天花板是 default，应被压到 default");
    }

    @Test
    void userChoiceBelowCap_isKept() {
        user(7L, SysUser.ROLE_USER, "auto");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(7L), "default");

        LlmUserContext.set(7L);
        assertEquals(PermissionMode.DEFAULT, config.permissionMode());
    }

    @Test
    void adminIsNotCapped() {
        user(1L, SysUser.ROLE_ADMIN, "default");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(1L), "auto");

        LlmUserContext.set(1L);
        assertEquals(PermissionMode.AUTO, config.permissionMode(),
            "管理员不受天花板约束");
    }

    @Test
    void globalModeIsCappedForUserWithoutOwnConfig() {
        user(7L, SysUser.ROLE_USER, "plan");
        rows.put(SystemConfigService.KEY_APPROVAL_MODE, row("auto"));

        LlmUserContext.set(7L);
        assertEquals(PermissionMode.PLAN, service().permissionMode());
    }

    @Test
    void missingOrInvalidUserCapFailsClosed() {
        rows.put(SystemConfigService.KEY_APPROVAL_MODE, row("auto"));
        LlmUserContext.set(7L);
        assertEquals(403, assertThrows(BizException.class, () -> service().permissionMode()).getCode());
        user(7L, SysUser.ROLE_USER, "invalid");
        assertEquals(503, assertThrows(BizException.class, () -> service().permissionMode()).getCode());
    }

    @Test
    void userRepositoryFailureDoesNotReleaseAutomaticMode() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenReturn(List.of(row("auto")));
        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        when(userRepo.findById(7L)).thenThrow(new IllegalStateException("database unavailable"));
        LlmUserContext.set(7L);
        assertEquals(503, assertThrows(BizException.class,
            () -> new SystemConfigService(repo, userRepo).permissionMode()).getCode());
    }

    @Test
    void personalModeAllowsFullAutoForDefaultAutoCap_butRespectsLowerCap() {
        rows.put(SystemConfigService.KEY_DEPLOYMENT_MODE, row(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal"));
        user(7L, SysUser.ROLE_USER, "auto");
        user(8L, SysUser.ROLE_USER, "default");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(7L), "fullAuto");
        config.set(SystemConfigService.userApprovalModeKey(8L), "fullAuto");

        LlmUserContext.set(7L);
        assertEquals(PermissionMode.FULL_AUTO, config.permissionMode());
        LlmUserContext.set(8L);
        assertEquals(PermissionMode.DEFAULT, config.permissionMode());
    }

    @Test
    void teamModeClampsFullAutoWhenDisabledOrUnapproved() {
        rows.put(SystemConfigService.KEY_DEPLOYMENT_MODE, row(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise"));
        user(1L, SysUser.ROLE_ADMIN, "auto");
        user(7L, SysUser.ROLE_USER, "fullAuto");
        var reqRepo = mock(com.aiops.repo.TaskRepositories.FullAutoAccessRequestRepo.class);
        when(reqRepo.findByUserIdAndStatus(7L, FullAutoAccessRequest.STATUS_APPROVED)).thenReturn(List.of());

        SystemConfigService config = service();
        config.setFullAutoAccessRepo(reqRepo);
        config.set(SystemConfigService.userApprovalModeKey(1L), "fullAuto");
        config.set(SystemConfigService.userApprovalModeKey(7L), "fullAuto");

        // 总开关默认关闭：管理员与普通成员均回落到 auto
        LlmUserContext.set(1L);
        assertEquals(PermissionMode.AUTO, config.permissionMode());
        LlmUserContext.set(7L);
        assertEquals(PermissionMode.AUTO, config.permissionMode());

        // 打开总开关：管理员放行，未持有效审批单的成员仍回落 auto
        config.set(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED, "true");
        LlmUserContext.set(1L);
        assertEquals(PermissionMode.FULL_AUTO, config.permissionMode());
        LlmUserContext.set(7L);
        assertEquals(PermissionMode.AUTO, config.permissionMode());

        // 持有效审批单后放行
        FullAutoAccessRequest grant = new FullAutoAccessRequest();
        grant.setUserId(7L);
        grant.setStatus(FullAutoAccessRequest.STATUS_APPROVED);
        grant.setExpiresAt(java.time.Instant.now().plusSeconds(3600));
        when(reqRepo.findByUserIdAndStatus(7L, FullAutoAccessRequest.STATUS_APPROVED)).thenReturn(List.of(grant));
        assertEquals(PermissionMode.FULL_AUTO, config.permissionMode());

        // 审批单过期后自动回落 auto
        grant.setExpiresAt(java.time.Instant.now().minusSeconds(10));
        assertEquals(PermissionMode.AUTO, config.permissionMode());

        // 管理员显式将全局默认设为 fullAuto 时，未收紧上限的成员遵循全局默认，但被限制到 default 的成员仍受封顶
        user(8L, SysUser.ROLE_USER, "default");
        config.set(SystemConfigService.KEY_APPROVAL_MODE, "fullAuto");
        LlmUserContext.set(7L);
        assertEquals(PermissionMode.FULL_AUTO, config.permissionMode());
        LlmUserContext.set(8L);
        assertEquals(PermissionMode.DEFAULT, config.permissionMode());
    }

    private SysConfig row(String key, String value) {
        SysConfig c = new SysConfig();
        c.setKey(key);
        c.setValue(value);
        return c;
    }

    private SysConfig row(String value) {
        return row(SystemConfigService.KEY_APPROVAL_MODE, value);
    }
}
