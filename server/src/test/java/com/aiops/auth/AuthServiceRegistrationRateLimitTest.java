package com.aiops.auth;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** 限流时间窗口行为：用可控时钟模拟一小时窗口的流逝。 */
@ExtendWith(MockitoExtension.class)
class AuthServiceRegistrationRateLimitTest {

    @Mock UserRepositories.UserRepo userRepo;
    @Mock SecurityService jwt;
    @Mock SystemConfigService config;
    @Mock AuditQueryService audit;

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private AuthService service;

    @BeforeEach
    void setUp() {
        lenient().when(config.registrationEnabled()).thenReturn(true);
        lenient().when(userRepo.findByUsername(anyString())).thenReturn(Optional.empty());
        lenient().when(userRepo.save(any(SysUser.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(jwt.issue(anyString(), anyInt())).thenReturn("token");
        service = new AuthService(userRepo, jwt, null, config, audit, now::get);
    }

    @Test
    void fifthSuccessAllowed_sixthWithinWindow_throws429() {
        for (int i = 0; i < 5; i++) {
            service.register(request("user" + i), "10.1.0.1");
        }

        BizException e = assertThrows(BizException.class,
            () -> service.register(request("user5"), "10.1.0.1"));

        assertEquals(429, e.getCode());
    }

    @Test
    void afterWindowElapses_quotaRestored() {
        for (int i = 0; i < 5; i++) {
            service.register(request("user" + i), "10.1.0.2");
        }

        now.addAndGet(AuthService.REG_WINDOW_MS);

        AuthService.RegisterResult r = service.register(request("again"), "10.1.0.2");

        assertEquals("again", r.getUsername());
    }

    @Test
    void justBeforeWindowElapses_sixthStillThrows429() {
        for (int i = 0; i < 5; i++) {
            service.register(request("user" + i), "10.1.0.4");
        }

        now.addAndGet(AuthService.REG_WINDOW_MS - 1);

        BizException e = assertThrows(BizException.class,
            () -> service.register(request("user5"), "10.1.0.4"));

        assertEquals(429, e.getCode());
    }

    @Test
    void failedAttemptsDoNotConsumeQuota() {
        SysUser existing = new SysUser();
        existing.setUsername("dup");
        when(userRepo.findByUsername("dup")).thenReturn(Optional.of(existing));

        for (int i = 0; i < 5; i++) {
            BizException e = assertThrows(BizException.class,
                () -> service.register(request("dup"), "10.1.0.3"));
            assertEquals(400, e.getCode());
        }

        AuthService.RegisterResult r = service.register(request("fresh"), "10.1.0.3");

        assertEquals("fresh", r.getUsername());
    }

    @Test
    void saveConflict_isReportedAsUsernameTaken_andDoesNotConsumeQuota() {
        when(userRepo.save(any(SysUser.class)))
            .thenThrow(new DataIntegrityViolationException("dup"))
            .thenAnswer(inv -> inv.getArgument(0));

        BizException e = assertThrows(BizException.class,
            () -> service.register(request("racer"), "10.2.0.4"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("账号名已被占用"));

        AuthService.RegisterResult r = service.register(request("racer2"), "10.2.0.4");

        assertTrue(r.getToken() != null && !r.getToken().isEmpty());
    }

    private static AuthService.RegisterRequest request(String username) {
        return new AuthService.RegisterRequest(username, "secret123", null);
    }
}
