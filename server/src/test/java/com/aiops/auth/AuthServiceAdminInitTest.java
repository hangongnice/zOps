package com.aiops.auth;

import com.aiops.config.PlatformAccountService;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

/** 初始化不再创建公开默认 admin；真实事务由 PlatformAccountServiceTest 覆盖。 */
class AuthServiceAdminInitTest {
    @Test void startupResetUsesExplicitLocalProperty() {
        var users = mock(UserRepositories.UserRepo.class);
        var entrance = mock(com.aiops.security.SecurityEntranceService.class);
        var env = new MockEnvironment().withProperty(
            com.aiops.security.SecurityEntranceService.RESTORE_PROPERTY, "off");
        var auth = new AuthService(users, null, env, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(auth, "securityEntrances", entrance);
        auth.run();
        verify(entrance).restoreAtStartup("off");
        verifyNoInteractions(users);
    }

    @Test void normalStartupDoesNotResetEntrance() {
        var entrance = mock(com.aiops.security.SecurityEntranceService.class);
        var auth = new AuthService(mock(UserRepositories.UserRepo.class), null, new MockEnvironment(), null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(auth, "securityEntrances", entrance);
        auth.run();
        verifyNoInteractions(entrance);
    }

    @Test void 首次启动仅迁移历史角色且不创建默认账号() {
        var users = mock(UserRepositories.UserRepo.class);
        var accounts = mock(PlatformAccountService.class);
        var auth = new AuthService(users, null, new MockEnvironment(), null, null);
        auth.setPlatformAccounts(accounts);
        auth.run();
        verify(accounts).migrateLegacyOwner();
        verifyNoInteractions(users);
    }

    @Test void 旧的所有者配置不再绑定特权账号() {
        var accounts = mock(PlatformAccountService.class);
        var env = new MockEnvironment().withProperty("aiops.owner.migrate-username", "selected_user");
        var auth = new AuthService(mock(UserRepositories.UserRepo.class), null, env, null, null);
        auth.setPlatformAccounts(accounts);
        auth.run();
        verify(accounts).migrateLegacyOwner();
        verifyNoMoreInteractions(accounts);
    }

    @Test void 角色迁移失败不能假装启动成功() {
        var accounts = mock(PlatformAccountService.class);
        doThrow(new IllegalStateException("数据库迁移失败")).when(accounts).migrateLegacyOwner();
        var auth = new AuthService(mock(UserRepositories.UserRepo.class), null, new MockEnvironment(), null, null);
        auth.setPlatformAccounts(accounts);
        assertThrows(IllegalStateException.class, auth::run);
    }
}
