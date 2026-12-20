package com.aiops.admin;

import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.llm.FreeModelConfigService;
import com.aiops.llm.UserLlmUsage;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminServiceSecurityTest {

    @Mock UserRepositories.UserRepo userRepo;
    @Mock HostRepositories.HostRepo hostRepo;
    @Mock SessionRepositories.SessionRepo sessionRepo;
    @Mock AuditRepositories.AuditRepo auditRepo;
    @Mock UserRepositories.UsageRepo usageRepo;
    @Mock FreeModelConfigService freeConfig;
    @Mock SystemConfigService configService;

    private AdminService service;

    @BeforeEach
    void setUp() {
        service = new AdminService(
            userRepo, hostRepo, sessionRepo, auditRepo, usageRepo, freeConfig, configService);

        lenient().when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of());
        lenient().when(auditRepo.blockedCommandsSince(any(), any())).thenReturn(List.of());
        lenient().when(auditRepo.rejectReasonsSince(any(), any())).thenReturn(List.of());
        lenient().when(auditRepo.sensitiveActions(any())).thenReturn(List.of());
        lenient().when(auditRepo.commandCountsSince(any())).thenReturn(List.of());
        lenient().when(usageRepo.findByUsageDate(any())).thenReturn(List.of());
        lenient().when(freeConfig.dailyRequests()).thenReturn(0);
        lenient().when(freeConfig.dailyTokens()).thenReturn(0L);
        lenient().when(freeConfig.ratePerMinute()).thenReturn(0);
        lenient().when(configService.globalPermissionMode()).thenReturn(PermissionMode.DEFAULT);
    }

    private static SysUser user(long id, String name, boolean admin, int status,
                                Instant lastLoginAt, Instant createdAt) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setNickname(name);
        u.setRole(admin ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER);
        u.setStatus(status);
        u.setLastLoginAt(lastLoginAt);
        ReflectionTestUtils.setField(u, "createdAt", createdAt);
        return u;
    }

    @Test
    void healthyPlatform_scoresFullMarks() {
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, Instant.now(), Instant.now()),
            user(2L, "ops", true, 1, Instant.now(), Instant.now())));

        Map<String, Object> r = service.security();

        assertEquals(100, r.get("score"));
        assertEquals("优秀", r.get("grade"));
        assertEquals(0, ((List<?>) r.get("issues")).size());
    }

    @Test
    void autoMode_losesPoints() {
        when(configService.globalPermissionMode()).thenReturn(PermissionMode.AUTO);
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, Instant.now(), Instant.now())));

        Map<String, Object> r = service.security();

        assertEquals(75, r.get("score"), "自动执行（AUTO）-25");
        assertEquals("良好", r.get("grade"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> issues = (List<Map<String, Object>>) r.get("issues");
        assertEquals(1, issues.size());
    }

    @Test
    void pendingPasswordAccounts_deductAtMostFifteen() {
        Instant now = Instant.now();
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, now, now),
            user(2L, "admin2", true, 1, now, now),
            user(3L, "a", false, 1, now, now),
            user(4L, "b", false, 1, now, now),
            user(5L, "c", false, 1, now, now),
            user(6L, "d", false, 1, now, now)));

        @SuppressWarnings("unchecked")
        List<SysUser> users = (List<SysUser>) userRepo.findAllByOrderByIdAsc();
        for (int i = 2; i < users.size(); i++) {
            users.get(i).setMustChangePassword(1);
        }

        Map<String, Object> r = service.security();

        assertEquals(85, r.get("score"), "4 个待改密按上限只扣 15");
        @SuppressWarnings("unchecked")
        Map<String, Object> accounts = (Map<String, Object>) r.get("accounts");
        assertEquals(4, ((List<?>) accounts.get("pendingPasswordChange")).size());
    }

    @Test
    void quotaAndBlockRate_losePoints() {
        when(freeConfig.dailyRequests()).thenReturn(100);
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(usage(95)));
        when(auditRepo.commandCountsSince(any()))
            .thenReturn(List.<Object[]>of(new Object[]{7L, 3L}));
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, Instant.now(), Instant.now()),
            user(2L, "ops", true, 1, Instant.now(), Instant.now())));

        Map<String, Object> r = service.security();

        assertEquals(80, r.get("score"), "额度 95% -10、拦截率 30% -10");
    }

    @Test
    void longInactive_excludesRecentlyCreatedAccounts() {
        Instant now = Instant.now();
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, now, now),
            user(2L, "newbie", false, 1, null, now.minusSeconds(3600)),
            user(3L, "old", false, 1, null, now.minusSeconds(86400 * 10))));

        Map<String, Object> r = service.security();

        @SuppressWarnings("unchecked")
        Map<String, Object> accounts = (Map<String, Object>) r.get("accounts");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> inactive =
            (List<Map<String, Object>>) accounts.get("longInactive");
        assertEquals(1, inactive.size(), "刚注册还没登录的不算长期未登录");
        assertEquals("old", inactive.get(0).get("username"));
    }

    /**
     * 两个用户各用 60 次（个人上限 100）：平台合计 120 次看起来「超额」，
     * 但没有一个人到 80%，既不该扣分也不该报额度问题。
     */
    @Test
    void quotaUsesHighestPerUserNotPlatformTotal() {
        when(freeConfig.dailyRequests()).thenReturn(100);
        when(freeConfig.dailyTokens()).thenReturn(10_000L);
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(usage(60), usage(60)));
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", true, 1, Instant.now(), Instant.now())));

        Map<String, Object> r = service.security();

        assertEquals(100, r.get("score"), "没人接近个人上限，不应因额度扣分");
        @SuppressWarnings("unchecked")
        Map<String, Object> quota = (Map<String, Object>) r.get("quota");
        assertEquals(120L, quota.get("todayRequests"), "平台合计仍然单列");
        assertEquals(60L, quota.get("maxUserRequests"));
        assertEquals(60.0, quota.get("maxUsagePct"), "占比按最高个人：60/100 = 60%");
    }

    private static UserLlmUsage usage(int requests) {
        UserLlmUsage u = new UserLlmUsage();
        u.setRequests(requests);
        u.setTokens(0L);
        return u;
    }
}
