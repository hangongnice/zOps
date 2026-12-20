package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AuthServiceCaseLockoutTest {
    @Test
    void failedLoginsWithDifferentCaseLockTheSameDatabaseAccount() {
        UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        SysUser user = new SysUser();
        user.setUsername("caseprobe");
        user.setPassword(new BCryptPasswordEncoder().encode("Valid-Password-2026"));
        // 与正式 MySQL utf8mb4_general_ci 的账号查询保持同一语义。
        when(users.findByUsername(anyString())).thenAnswer(inv ->
            "caseprobe".equalsIgnoreCase(inv.getArgument(0)) ? Optional.of(user) : Optional.empty());
        AuthService service = new AuthService(users, null, new MockEnvironment(), null, null);
        for (String spelling : List.of("caseprobe", "Caseprobe", "cAseprobe", "caSeprobe", "casEprobe")) {
            BizException failure = assertThrows(BizException.class,
                () -> service.login(new AuthService.LoginRequest(spelling, "wrong-password"), "192.0.2.1"));
            assertEquals(401, failure.getCode());
        }
        BizException locked = assertThrows(BizException.class,
            () -> service.login(new AuthService.LoginRequest("CASEPROBE", "Valid-Password-2026"), "192.0.2.2"));
        assertEquals(429, locked.getCode(), "换大小写和来源地址也不能绕过账号锁");
    }

    @Test
    void successfulLoginResetUsesTheSameCaseInsensitiveCounter() {
        AuthService service = new AuthService(null, null, new MockEnvironment(), null, null);
        for (int i = 0; i < AuthService.MAX_FAILS; i++) {
            service.recordFailure("Alice");
        }
        assertTrue(service.isLocked("ALICE"));
        service.recordSuccess("alice");
        assertFalse(service.isLocked("Alice"));
    }
}
