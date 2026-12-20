package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.audit.CommandAudit;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@SpringBootTest
@ActiveProfiles("test")
class AuthServiceRegistrationTest {

    @Autowired AuthService service;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired AuditRepositories.AuditRepo auditRepo;
    @Autowired SystemConfigService config;
    @Autowired RegistrationInvitationService invitations;
    @org.springframework.test.context.bean.override.mockito.MockitoBean EmailCodeService emailCodes;
    private static final java.util.concurrent.atomic.AtomicInteger EMAIL_SEQUENCE = new java.util.concurrent.atomic.AtomicInteger();

    private AuthService.RegisterResult register(AuthService.RegisterRequest request, String ip) {
        request.setEmail("registration" + EMAIL_SEQUENCE.incrementAndGet() + "@example.test");
        request.setCode("123456");
        request.setInviteCode(invitations.issue(repo.findByUsername("registration_owner").orElseThrow()).code());
        return service.register(request, ip);
    }


    @BeforeEach
    void clean() {
        repo.deleteAll();
        org.mockito.Mockito.when(emailCodes.verify(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        // 本类验证团队成员注册；首次所有者注册由 PlatformAccountServiceTest 单独覆盖。
        SysUser owner = new SysUser();
        owner.setUsername("registration_owner"); owner.setRole(SysUser.ROLE_ADMIN); owner.setStatus(1);
        owner.setPassword(new BCryptPasswordEncoder().encode("Owner-fixture-2026."));
        owner = repo.save(owner);
        config.set(com.aiops.config.PlatformAccountService.OWNER_KEY, owner.getId().toString());
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "true");
    }

    @AfterEach
    void restoreSwitch() {
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "true");
    }

    @Test
    void register_success_createsActiveUserAndReturnsToken() {
        AuthService.RegisterResult r = register(
            new AuthService.RegisterRequest("newbie", "secret123", "新来的"), "10.1.0.1");

        assertNotNull(r.getToken());
        assertEquals("newbie", r.getUsername());
        assertEquals("新来的", r.getNickname());

        SysUser u = repo.findByUsername("newbie").orElseThrow();
        assertEquals(SysUser.ROLE_USER, u.getRole());
        assertEquals(1, u.getStatus());
        assertEquals(0, u.getMustChangePassword());
        assertEquals(0, u.getPwdVersion());
        assertTrue(new BCryptPasswordEncoder().matches("secret123", u.getPassword()));
    }

    @Test
    void teamRegistrationRejectsMissingEmailEvenWhenLegacyVerificationFlagIsOff() {
        config.set(SystemConfigService.KEY_REGISTRATION_EMAIL_VERIFY, "false");
        var request = new AuthService.RegisterRequest("no_email", "secret123", null);
        request.setInviteCode(invitations.issue(repo.findByUsername("registration_owner").orElseThrow()).code());
        BizException error = assertThrows(BizException.class, () -> service.register(request, "missing-email"));
        assertEquals(400, error.getCode());
        assertTrue(repo.findByUsername("no_email").isEmpty());
    }

    @Test
    void teamRegistrationRejectsInvalidEmailCode() {
        org.mockito.Mockito.when(emailCodes.verify(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(false);
        var request = new AuthService.RegisterRequest("bad_code", "secret123", null);
        request.setInviteCode(invitations.issue(repo.findByUsername("registration_owner").orElseThrow()).code());
        request.setEmail("code@example.test"); request.setCode("000000");
        assertThrows(BizException.class, () -> service.register(request, "bad-code"));
        assertTrue(repo.findByUsername("bad_code").isEmpty());
    }

    @Test
    void register_success_writesAuditRecord() {
        register(new AuthService.RegisterRequest("audited", "secret123", null), "10.1.1.2");

        assertTrue(auditRepo.findAll().stream().anyMatch(a ->
            "audited".equals(a.getOperator())
                && "SYSTEM".equals(a.getSource())
                && a.getCommand() != null && a.getCommand().contains("自助注册")));
    }

    @Test
    void register_blankNickname_fallsBackToUsername() {
        AuthService.RegisterResult r = register(
            new AuthService.RegisterRequest("plain", "secret123", "   "), "10.1.0.2");

        assertEquals("plain", r.getNickname());
        assertEquals("plain", repo.findByUsername("plain").orElseThrow().getNickname());
    }

    @Test
    void register_duplicateUsername_throws400() {
        register(new AuthService.RegisterRequest("dup", "secret123", null), "10.1.0.3");

        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("dup", "secret123", null), "10.1.0.4"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("账号名已被占用"));
    }

    @Test
    void register_rejectsUsernameDeletedBeforeTombstonesExisted() {
        CommandAudit a = new CommandAudit();
        a.setOperator("admin");
        a.setCommand("[账号操作] 删除账号 legacy_register_probe");
        a.setSource(CommandAudit.SOURCE_SYSTEM);
        a.setAllowed(1);
        auditRepo.saveAndFlush(a);

        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("legacy_register_probe", "secret123", null), "10.1.0.15"));
        assertEquals(400, e.getCode());
    }

    @Test
    void register_shortPassword_throws400() {
        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("shortpw", "abc", null), "10.1.0.5"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("至少 8 位"));
    }

    @Test
    void register_allDigitPassword_throws400() {
        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("digitpw", "12345678", null), "10.1.0.6"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("纯数字"));
    }

    @Test
    void register_illegalUsername_throws400() {
        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("bad name", "secret123", null), "10.1.0.7"));

        assertEquals(400, e.getCode());
    }

    @Test
    void register_switchOff_throws403() {
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");

        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("closed", "secret123", null), "10.1.0.8"));

        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("关闭"));
    }

    @Test
    void register_sixthFromSameIp_throws429() {
        for (int i = 0; i < 5; i++) {
            register(new AuthService.RegisterRequest(
                "bulk" + i, "secret123", null), "10.1.0.9");
        }

        BizException e = assertThrows(BizException.class, () -> register(
            new AuthService.RegisterRequest("bulk5", "secret123", null), "10.1.0.9"));

        assertEquals(429, e.getCode());
    }

    @Test
    void register_concurrentSameIp_allowsAtMostFive() throws Exception {
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        register(new AuthService.RegisterRequest(
                            "race" + idx, "secret123", null), "10.1.1.1");
                        return 0;
                    } catch (BizException e) {
                        return e.getCode();
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "线程未能全部就绪");
            start.countDown();

            int successes = 0;
            int rateLimited = 0;
            for (Future<Integer> f : futures) {
                int code = f.get(30, TimeUnit.SECONDS);
                if (code == 0) {
                    successes++;
                } else {
                    assertEquals(429, code);
                    rateLimited++;
                }
            }
            assertEquals(5, successes, "限流上限为 5，恰好应成功 5 个，实际 " + successes);
            assertEquals(threads - successes, rateLimited);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void login_fromPrivateNetworkPeerCannotSpoofForwardedFor() {
        // 内网对端默认**不是**可信代理。以前把整个 10/8、192.168/16、172.16-31
        // 都当自家代理，于是任何能连到后端的内网机器换着 X-Forwarded-For 值
        // 就能把限流计数键刷掉 ——「每小时 5 个」形同虚设。
        assertEquals("10.1.0.9", service.clientIp("10.1.0.9", "1.2.3.4"));
        assertEquals("192.168.1.5", service.clientIp("192.168.1.5", "1.2.3.4"));
        assertEquals("172.20.3.4", service.clientIp("172.20.3.4", "1.2.3.4"));
        // 回环仍然是可信代理（反代与后端同机部署，见 README）
        assertEquals("1.2.3.4", service.clientIp("127.0.0.1", "1.2.3.4"));
    }

    @Test
    void login_sprayingFromOneIp_isLockedByIpDimension() {
        // 口令喷洒：同一个 IP 拿一个弱口令轮流试很多账号。
        // 每个账号的失败次数都到不了 5，账号维度永远不触发 —— 必须靠 IP 维度拦。
        for (int i = 0; i < AuthService.MAX_IP_FAILS; i++) {
            final String name = "spray" + i;
            assertThrows(BizException.class, () -> service.login(
                new AuthService.LoginRequest(name, "wrong-pass"), "203.0.113.9"));
        }

        BizException e = assertThrows(BizException.class, () -> service.login(
            new AuthService.LoginRequest("spray0", "wrong-pass"), "203.0.113.9"));
        assertEquals(429, e.getCode());
        assertTrue(e.getMessage().contains("来源地址"), e.getMessage());

        // 别的来源地址不受影响（不能因为一个人扫就把所有人都锁死）
        assertThrows(BizException.class, () -> service.login(
            new AuthService.LoginRequest("spray0", "wrong-pass"), "203.0.113.10"));
    }

    @Test
    void clientIp_mappedIpv4TrustedProxy_usesLastForwardedHop() {
        assertEquals("198.51.100.7",
            service.clientIp("::ffff:127.0.0.1", "1.2.3.4, 198.51.100.7"));
    }

    @Test
    void clientIp_untrustedPeer_ignoresForwardedFor() {
        assertEquals("203.0.113.5",
            service.clientIp("203.0.113.5", "1.2.3.4"));
    }

    @Test
    void clientIp_trustedProxy_usesLastForwardedHop() {
        assertEquals("198.51.100.7",
            service.clientIp("127.0.0.1", "1.2.3.4, 198.51.100.7"));
    }
}
