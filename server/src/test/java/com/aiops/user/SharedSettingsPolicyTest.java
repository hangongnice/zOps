package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedSettingsPolicyTest {
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final IdentityPolicy identity = new IdentityPolicy(config);
    private final com.aiops.repo.NoticeRepositories.SysConfigRepo settings = mock(com.aiops.repo.NoticeRepositories.SysConfigRepo.class);
    SharedSettingsPolicyTest() {
        when(settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE)).thenAnswer(inv -> {
            var mode = new com.aiops.config.SysConfig();
            mode.setValue(config.personalMode() ? "personal" : "enterprise");
            return Optional.of(mode);
        });
    }
    private SysUser account(long id, String name, String role, int status) {
        var u = new SysUser(); u.setId(id); u.setUsername(name); u.setRole(role); u.setStatus(status); return u;
    }
    private UserRepositories.UserRepo.CurrentIdentity projection(SysUser user) {
        return mock(UserRepositories.UserRepo.CurrentIdentity.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getId" -> user.getId();
            case "getUsername" -> user.getUsername();
            case "getStatus" -> user.getStatus();
            case "getRole" -> user.getRole();
            default -> org.mockito.Mockito.RETURNS_DEFAULTS.answer(invocation);
        });
    }
    private SharedSettingsPolicy policy(String name) { return new SharedSettingsPolicy(identity, users, settings, name); }

    @Test void personalSingleAccountRemainsManageableWhenNothingIsConfigured() {
        when(config.personalMode()).thenReturn(true);
        var u = account(1, "alice", SysUser.ROLE_USER, 1);
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.of(projection(u)));
        when(users.countByStatusNot(SysUser.STATUS_RETIRED)).thenReturn(1L);
        assertDoesNotThrow(() -> policy("").requireWrite(u));
    }

    @Test void noConfiguredManagerNeverPromotesAnyPersonalMultiAccountRole() {
        when(config.personalMode()).thenReturn(true);
        when(users.countByStatusNot(SysUser.STATUS_RETIRED)).thenReturn(2L);
        var a = account(1, "alice", SysUser.ROLE_USER, 1);
        var b = account(2, "legacy-admin", SysUser.ROLE_ADMIN, 1);
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.of(projection(a)));
        when(users.findCurrentIdentity(2L)).thenReturn(Optional.of(projection(b)));
        assertEquals(403, assertThrows(BizException.class, () -> policy("").requireWrite(a)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> policy("").requireWrite(b)).getCode());
    }

    @Test void onlyExplicitEnabledIdentityCanWriteAndStaleConfigurationDoesNotReassign() {
        when(config.personalMode()).thenReturn(true);
        var manager = account(1, "alice", SysUser.ROLE_USER, 1);
        var other = account(2, "bob", SysUser.ROLE_ADMIN, 1);
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.of(projection(manager)));
        when(users.findCurrentIdentity(2L)).thenReturn(Optional.of(projection(other)));
        var policy = policy("alice");
        assertDoesNotThrow(() -> policy.requireWrite(manager));
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(other)).getCode());
        manager.setStatus(0);
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(manager)).getCode());
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.empty());
        when(users.countByStatusNot(SysUser.STATUS_RETIRED)).thenReturn(1L);
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(other)).getCode(), "配置账号删除后即使只剩一个账号也不能自动接管");
        var renamed = account(1, "alice-new", SysUser.ROLE_USER, 1);
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.of(projection(renamed)));
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(manager)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(renamed)).getCode());
    }

    @Test void firstInstallIdIsAuthoritativeAndCannotBeOverriddenOrReassigned() {
        when(config.personalMode()).thenReturn(true);
        var manager = account(1, "alice", SysUser.ROLE_USER, 1);
        var other = account(2, "bob", SysUser.ROLE_ADMIN, 1);
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.of(projection(manager)));
        when(users.findCurrentIdentity(2L)).thenReturn(Optional.of(projection(other)));
        var record = new com.aiops.config.SysConfig(); record.setKey(SharedSettingsPolicy.PERSONAL_MANAGER_ID_KEY); record.setValue("1");
        when(settings.findById(SharedSettingsPolicy.PERSONAL_MANAGER_ID_KEY)).thenReturn(Optional.of(record));
        var policy = policy("bob");
        assertDoesNotThrow(() -> policy.requireWrite(manager));
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(other)).getCode(), "环境变量不能覆盖首装身份");
        manager.setUsername("alice-renamed");
        assertDoesNotThrow(() -> policy.requireWrite(manager), "首装身份由账号 ID 绑定，合法改名不改变身份");
        manager.setStatus(0);
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(manager)).getCode());
        when(users.findCurrentIdentity(1L)).thenReturn(Optional.empty());
        when(users.countByStatusNot(SysUser.STATUS_RETIRED)).thenReturn(1L);
        assertEquals(403, assertThrows(BizException.class, () -> policy.requireWrite(other)).getCode(), "删除后不自动转交");
        record.setValue("broken");
        assertEquals(503, assertThrows(BizException.class, () -> policy.requireWrite(other)).getCode(), "损坏记录不应回退");
    }

    @Test void failedAccountLookupFailsClosedAndTeamRulesAreUnchanged() {
        var u = account(1, "alice", SysUser.ROLE_USER, 1);
        when(config.personalMode()).thenReturn(true);
        when(users.findCurrentIdentity(1L)).thenThrow(new IllegalStateException("db unavailable"));
        assertEquals(503, assertThrows(BizException.class, () -> policy("").requireWrite(u)).getCode());
        assertEquals(503, assertThrows(BizException.class, () -> policy("").canWrite(u)).getCode());
        when(config.personalMode()).thenReturn(false);
        var admin = account(2, "team-admin", SysUser.ROLE_ADMIN, 1);
        when(users.findCurrentIdentity(2L)).thenReturn(Optional.of(projection(admin)));
        assertDoesNotThrow(() -> policy("somebody-else").requireWrite(admin));
        doReturn(Optional.of(projection(u))).when(users).findCurrentIdentity(1L);
        assertEquals(403, assertThrows(BizException.class, () -> policy("").requireWrite(u)).getCode());
    }
}
