package com.aiops.admin;

import com.aiops.config.SystemConfigService;
import com.aiops.llm.FreeModelConfigService;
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

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminServiceAnalyticsTest {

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
        lenient().when(hostRepo.distinctOwners()).thenReturn(List.of());
        lenient().when(sessionRepo.distinctOwners()).thenReturn(List.of());
        lenient().when(sessionRepo.countByModel()).thenReturn(List.of());
        lenient().when(sessionRepo.statsByOwner()).thenReturn(List.of());
        lenient().when(sessionRepo.findOwnerAndCreatedAtSince(any())).thenReturn(List.of());
        lenient().when(auditRepo.findOperatorAndCreatedAtSince(any())).thenReturn(List.of());
        lenient().when(usageRepo.sumByDay(any(), any())).thenReturn(List.of());
        lenient().when(usageRepo.sumByUserSince(any(), any())).thenReturn(List.of());
        lenient().when(usageRepo.findByUsageDate(any())).thenReturn(List.of());
        lenient().when(freeConfig.dailyRequests()).thenReturn(500);
        lenient().when(freeConfig.dailyTokens()).thenReturn(1000000L);
        lenient().when(freeConfig.ratePerMinute()).thenReturn(20);
    }

    private static SysUser user(long id, String name, Instant lastLoginAt) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setNickname(name + "-nick");
        u.setLastLoginAt(lastLoginAt);
        return u;
    }

    @Test
    void overview_fillsMissingDaysAndRanksUsersByTokens() {
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "a", Instant.now()),
            user(2L, "b", null),
            user(3L, "c", null)));
        when(usageRepo.sumByDay(any(), any())).thenReturn(List.<Object[]>of(
            new Object[]{LocalDate.now(), 5L, 1000L}));
        when(usageRepo.sumByUserSince(any(), any())).thenReturn(List.<Object[]>of(
            new Object[]{1L, 3L, 800L},
            new Object[]{2L, 2L, 1200L}));
        when(hostRepo.distinctOwners()).thenReturn(List.of("a", "b", "ghost"));
        when(sessionRepo.distinctOwners()).thenReturn(List.of("a"));
        when(sessionRepo.countByModel()).thenReturn(List.<Object[]>of(
            new Object[]{"deepseek-chat", 3L},
            new Object[]{null, 1L}));
        when(sessionRepo.statsByOwner()).thenReturn(List.<Object[]>of(
            new Object[]{"a", 3L, 9L}));

        Map<String, Object> r = service.analytics(7);

        assertEquals(7, r.get("days"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> trend = (List<Map<String, Object>>) r.get("usageTrend");
        assertEquals(7, trend.size(), "没有数据的天要补零");
        Map<String, Object> today = trend.get(6);
        assertEquals(5L, today.get("requests"));
        assertEquals(1000L, today.get("tokens"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> top = (List<Map<String, Object>>) r.get("userUsageTop");
        assertEquals(2, top.size());
        assertEquals("b", top.get(0).get("username"), "按 Token 降序");
        assertEquals(171L, top.get(0).get("avgDailyTokens"), "1200 / 7");

        @SuppressWarnings("unchecked")
        Map<String, Object> funnel = (Map<String, Object>) r.get("funnel");
        assertEquals(3L, funnel.get("registered"));
        assertEquals(2L, funnel.get("withHost"), "ghost 不属于现有用户，要排除");
        assertEquals(1L, funnel.get("withSession"));
        assertEquals(1L, funnel.get("active7d"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> models =
            (List<Map<String, Object>>) r.get("modelDistribution");
        assertEquals("deepseek-chat", models.get(0).get("model"));
        assertEquals(3L, models.get(0).get("sessions"));
        assertEquals("未记录", models.get(1).get("model"));

        @SuppressWarnings("unchecked")
        Map<String, Object> depth = (Map<String, Object>) r.get("sessionDepth");
        assertEquals(3L, depth.get("sessionCount"));
        assertEquals(3.0, depth.get("avgRounds"));
    }

    @Test
    void overview_degradesWhenUsageTableMissing() {
        when(usageRepo.sumByDay(any(), any()))
            .thenThrow(new RuntimeException("Table 'user_llm_usage' doesn't exist"));
        when(usageRepo.sumByUserSince(any(), any()))
            .thenThrow(new RuntimeException("Table 'user_llm_usage' doesn't exist"));
        when(usageRepo.findByUsageDate(any()))
            .thenThrow(new RuntimeException("Table 'user_llm_usage' doesn't exist"));
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(user(1L, "a", null)));

        Map<String, Object> r = service.analytics(30);

        assertEquals(30, r.get("days"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> trend = (List<Map<String, Object>>) r.get("usageTrend");
        assertEquals(30, trend.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> quota = (Map<String, Object>) r.get("quota");
        assertEquals(0L, quota.get("todayTokens"));
        assertEquals(500, quota.get("dailyRequests"));
    }

    @Test
    void overview_treatsUnknownRangeAsSevenDays() {
        Map<String, Object> r = service.analytics(99);
        assertEquals(7, r.get("days"));
    }
}
