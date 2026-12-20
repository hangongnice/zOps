package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.common.GlobalExceptionHandler;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class AuthServiceInitialRateLimitTest {
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final AuthService auth = new AuthService(null, null, new MockEnvironment(), null, null, now::get);
    private final PlatformAccountService accounts = mock(PlatformAccountService.class);
    AuthServiceInitialRateLimitTest() { auth.setPlatformAccounts(accounts); }

    @Test void badProofIsLimitedAndExpires() {
        doThrow(new BizException(403, "初始化凭据不正确")).when(accounts).verifyInitialToken("bad");
        for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++)
            assertEquals(403, assertThrows(BizException.class, () -> auth.verifyInitialProof("bad", "203.0.113.7")).getCode());
        assertEquals(429, assertThrows(BizException.class, () -> auth.verifyInitialProof("correct", "203.0.113.7")).getCode());
        assertEquals(429, assertThrows(BizException.class, () -> auth.verifyInitialProof("correct", "203.0.113.8")).getCode());
        now.addAndGet(AuthService.SETUP_WINDOW_MS - 1);
        assertEquals(429, assertThrows(BizException.class, () -> auth.verifyInitialProof("correct", "203.0.113.7")).getCode());
        now.incrementAndGet();
        assertDoesNotThrow(() -> auth.verifyInitialProof("correct", "203.0.113.7"));
    }

    @Test void serverMisconfigurationDoesNotChargeTheClient() {
        doThrow(new BizException(503, "服务未配置")).when(accounts).verifyInitialToken(any());
        for (int i = 0; i < 10; i++)
            assertEquals(503, assertThrows(BizException.class, () -> auth.verifyInitialProof("any", "127.0.0.1")).getCode());
    }

    @Test void concurrentChecksCannotBypassLimit() throws Exception {
        var entered = new CountDownLatch(AuthService.MAX_SETUP_FAILURES);
        var release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); throw new BizException(403, "bad"); })
            .when(accounts).verifyInitialToken(any());
        try (var pool = Executors.newFixedThreadPool(AuthService.MAX_SETUP_FAILURES)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) futures.add(pool.submit(() -> {
                try { auth.verifyInitialProof("bad", "203.0.113.9"); return 0; }
                catch (BizException e) { return e.getCode(); }
            }));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertEquals(429, assertThrows(BizException.class, () -> auth.verifyInitialProof("bad", "203.0.113.9")).getCode());
            release.countDown();
            for (var future : futures) assertEquals(403, future.get(10, TimeUnit.SECONDS));
        } finally { release.countDown(); }
    }

    @Test void forwardedHeadersFromSameConnectionCannotResetInitialFailureLimit() throws Exception {
        MockMvc mvc = initialRegistrationMvc();
        for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) {
            assertEquals(403, initialRegistration(mvc, "198.51.100." + (i + 1), true));
        }
        assertEquals(429, initialRegistration(mvc, "198.51.100.99", true));
        verify(accounts, times(AuthService.MAX_SETUP_FAILURES)).verifyInitialToken(any());
    }

    @Test void missingAndWrongProofsShareTheHttpFailureLimit() throws Exception {
        MockMvc mvc = initialRegistrationMvc();
        for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) {
            assertEquals(403, initialRegistration(mvc, null, i % 2 == 0));
        }
        assertEquals(429, initialRegistration(mvc, null, false));
        verify(accounts, times(AuthService.MAX_SETUP_FAILURES)).verifyInitialToken(any());
    }

    @Test void differentSourcesShareFailuresUntilWindowExpires() {
        String invalidProof = "x".repeat(32);
        String validProof = "y".repeat(32);
        doThrow(new BizException(403, "invalid proof")).when(accounts).verifyInitialToken(invalidProof);
        for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) {
            String source = i < 3 ? "192.0.2.1" : "192.0.2.2";
            assertEquals(403, assertThrows(BizException.class,
                () -> auth.verifyInitialProof(invalidProof, source)).getCode());
            if (i == 2) assertDoesNotThrow(() -> auth.verifyInitialProof(validProof, "192.0.2.3"));
        }
        assertEquals(429, assertThrows(BizException.class,
            () -> auth.verifyInitialProof(validProof, "192.0.2.3")).getCode());
        now.addAndGet(AuthService.SETUP_WINDOW_MS - 1);
        assertEquals(429, assertThrows(BizException.class,
            () -> auth.verifyInitialProof(validProof, "192.0.2.3")).getCode());
        now.incrementAndGet();
        assertDoesNotThrow(() -> auth.verifyInitialProof(validProof, "192.0.2.3"));
    }

    @Test void concurrentChecksAcrossSourcesCannotBypassGlobalLimit() throws Exception {
        var entered = new CountDownLatch(AuthService.MAX_SETUP_FAILURES);
        var release = new CountDownLatch(1);
        var verificationCount = new AtomicInteger();
        doAnswer(call -> {
            if (verificationCount.incrementAndGet() <= AuthService.MAX_SETUP_FAILURES) {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            throw new BizException(403, "invalid proof");
        }).when(accounts).verifyInitialToken(any());
        try (var pool = Executors.newFixedThreadPool(AuthService.MAX_SETUP_FAILURES)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) {
                String source = "192.0.2." + (i + 1);
                futures.add(pool.submit(() -> {
                    try { auth.verifyInitialProof("x".repeat(32), source); return 0; }
                    catch (BizException e) { return e.getCode(); }
                }));
            }
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertEquals(429, assertThrows(BizException.class,
                    () -> auth.verifyInitialProof("x".repeat(32), "192.0.2.99")).getCode());
            } finally {
                release.countDown();
            }
            for (var future : futures) assertEquals(403, future.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }

    @Test void personalInitializationPassesModeToInitialAccountAfterProofCheck() {
        assertInitialRegistrationUsesMode("personal");
    }

    @Test void enterpriseInitializationPassesModeToInitialAccountAfterProofCheck() {
        assertInitialRegistrationUsesMode("enterprise");
    }

    private void assertInitialRegistrationUsesMode(String mode) {
        var users = mock(UserRepositories.UserRepo.class);
        var settings = mock(SystemConfigService.class);
        var audit = mock(AuditQueryService.class);
        var jwt = mock(SecurityService.class);
        var localAccounts = mock(PlatformAccountService.class);
        var service = new AuthService(users, jwt, new MockEnvironment(), settings, audit, now::get);
        service.setPlatformAccounts(localAccounts);
        when(localAccounts.initialSetupRequired()).thenReturn(true);
        when(localAccounts.registrationAllowed()).thenReturn(true);
        when(localAccounts.createInitialAccount(any(), anyString(), anyString())).thenAnswer(call -> {
            SysUser user = call.getArgument(0);
            user.setId(1L);
            return user;
        });
        var req = new AuthService.RegisterRequest("sampleuser", "p".repeat(16), null);
        req.setEmail("sample@example.invalid");
        req.setDeploymentMode(mode);
        req.setSetupToken("x".repeat(32));

        assertEquals("sampleuser", service.register(req, "192.0.2.1").getUsername());
        var sequence = inOrder(localAccounts);
        sequence.verify(localAccounts).verifyInitialToken(anyString());
        sequence.verify(localAccounts).createInitialAccount(any(), eq(mode), anyString());
        verify(localAccounts, never()).createMember(any(), any());
    }

    @Test void initializedRegistrationAndLoginIgnoreExhaustedSetupBucket() {
        var users = mock(UserRepositories.UserRepo.class);
        var settings = mock(SystemConfigService.class);
        var audit = mock(AuditQueryService.class);
        var jwt = mock(SecurityService.class);
        var localAccounts = mock(PlatformAccountService.class);
        var service = new AuthService(users, jwt, new MockEnvironment(), settings, audit, now::get);
        service.setPlatformAccounts(localAccounts);
        doThrow(new BizException(403, "invalid proof")).when(localAccounts).verifyInitialToken(any());
        for (int i = 0; i < AuthService.MAX_SETUP_FAILURES; i++) {
            assertEquals(403, assertThrows(BizException.class,
                () -> service.verifyInitialProof("x".repeat(32), "192.0.2.1")).getCode());
        }
        assertEquals(429, assertThrows(BizException.class,
            () -> service.verifyInitialProof("x".repeat(32), "192.0.2.1")).getCode());

        when(localAccounts.initialSetupRequired()).thenReturn(false);
        when(localAccounts.registrationAllowed()).thenReturn(true);
        when(localAccounts.createMember(any(), any())).thenAnswer(call -> {
            SysUser user = call.getArgument(0);
            user.setId(2L);
            return user;
        });
        var existing = new SysUser();
        existing.setId(3L);
        existing.setUsername("existinguser");
        existing.setStatus(1);
        existing.setPassword(new BCryptPasswordEncoder().encode("p".repeat(16)));
        when(users.findByUsername("existinguser")).thenReturn(java.util.Optional.of(existing));
        clearInvocations(localAccounts);

        var req = new AuthService.RegisterRequest("newuser", "p".repeat(16), null);
        req.setEmail("sample@example.invalid");
        assertEquals("newuser", service.register(req, "192.0.2.1").getUsername());
        var login = new AuthService.LoginRequest("existinguser", "p".repeat(16));
        assertEquals("existinguser", service.login(login, "192.0.2.1").getUsername());
        verify(localAccounts, never()).verifyInitialToken(any());
        verify(localAccounts, never()).createInitialAccount(any(), any(), any());
        verify(localAccounts).createMember(any(), any());
    }

    private MockMvc initialRegistrationMvc() {
        var users = mock(UserRepositories.UserRepo.class);
        var service = new AuthService(users, null, new MockEnvironment(), null, null, now::get);
        service.setPlatformAccounts(accounts);
        when(accounts.initialSetupRequired()).thenReturn(true);
        when(accounts.registrationAllowed()).thenReturn(true);
        doThrow(new BizException(403, "invalid proof")).when(accounts).verifyInitialToken(any());
        return MockMvcBuilders.standaloneSetup(new AuthController(service, null, null))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private int initialRegistration(MockMvc mvc, String forwardedFor, boolean includeProof) throws Exception {
        String body = "{\"username\":\"sampleuser\",\"password\":\"" + "p".repeat(16)
            + "\",\"email\":\"sample@example.invalid\",\"deploymentMode\":\"personal\""
            + (includeProof ? ",\"setupToken\":\"" + "x".repeat(32) + "\"" : "") + "}";
        var request = post("/api/auth/register").contentType("application/json").content(body)
            .with(http -> { http.setRemoteAddr("127.0.0.1"); return http; });
        if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor);
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }
}
