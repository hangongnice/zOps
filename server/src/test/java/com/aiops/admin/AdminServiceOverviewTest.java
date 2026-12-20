package com.aiops.admin;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.CommandAudit;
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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminServiceOverviewTest {

    @Mock UserRepositories.UserRepo userRepo;
    @Mock HostRepositories.HostRepo hostRepo;
    @Mock SessionRepositories.SessionRepo sessionRepo;
    @Mock AuditRepositories.AuditRepo auditRepo;
    @Mock UserRepositories.UsageRepo usageRepo;
    @Mock com.aiops.llm.FreeModelConfigService freeConfig;
    @Mock com.aiops.config.SystemConfigService configService;

    private AdminService service;

    @BeforeEach
    void setUp() {
        service = new AdminService(
            userRepo, hostRepo, sessionRepo, auditRepo, usageRepo, freeConfig, configService);

        org.mockito.Mockito.lenient().when(freeConfig.dailyRequests()).thenReturn(0);
        org.mockito.Mockito.lenient().when(freeConfig.dailyTokens()).thenReturn(0L);
        org.mockito.Mockito.lenient().when(freeConfig.ratePerMinute()).thenReturn(0);
        org.mockito.Mockito.lenient().when(configService.globalPermissionMode())
            .thenReturn(com.aiops.config.PermissionMode.DEFAULT);
        org.mockito.Mockito.lenient().when(auditRepo.qualitySince(any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(auditRepo.failedCommandsSince(any(), any()))
            .thenReturn(List.of());
        org.mockito.Mockito.lenient().when(auditRepo.blockedCommandsSince(any(), any()))
            .thenReturn(List.of());
        org.mockito.Mockito.lenient().when(auditRepo.recentActivity(any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(auditRepo.commandCountsSince(any())).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(hostRepo.idAndName()).thenReturn(List.of());
        org.mockito.Mockito.lenient().when(usageRepo.sumTokensByDay(any(), any()))
            .thenReturn(List.of());
    }

    private static SysUser user(long id, String name, String role, int status,
                                Instant lastLoginAt, Instant createdAt) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setNickname(name + "-nick");
        u.setRole(role);
        u.setStatus(status);
        u.setLastLoginAt(lastLoginAt);
        ReflectionTestUtils.setField(u, "createdAt", createdAt);
        return u;
    }

    @Test
    void overview_aggregatesTotalsAndSortsByLastActivity() {
        Instant created = Instant.parse("2026-10-01T00:00:00Z");
        Instant now = Instant.now();
        Instant sessionAt = now.minusSeconds(150);
        Instant auditAt = now.minusSeconds(120);
        Instant bobSessionAt = now.minusSeconds(60);
        Instant bobAuditAt = now.minusSeconds(30);

        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            // 管理员没有登录时间，但今天执行过命令 → 仍算今日活跃
            user(1L, "admin", SysUser.ROLE_ADMIN, 1, null, created),
            user(2L, "bob", SysUser.ROLE_USER, 1, now, created),
            // 停用账号的登录/活动痕迹不应被抹掉
            user(3L, "carol", SysUser.ROLE_USER, 0, now, created)));

        when(hostRepo.countByOwner()).thenReturn(List.of(
            new Object[]{"admin", 3L},
            new Object[]{"bob", 2L},
            // 已删除用户的残留主机：不能计入总览总数
            new Object[]{"ghost", 7L}));

        when(sessionRepo.statsByOwner()).thenReturn(List.of(
            new Object[]{"admin", 2L, 5L, sessionAt},
            // coalesce 在真实 SQL 里兜住 null；这里仍返回 null，验证服务层不会 NPE
            new Object[]{"bob", 1L, null, bobSessionAt}));

        when(auditRepo.statsByOperator()).thenReturn(List.of(
            new Object[]{"admin", 4L, 1L, 2L, auditAt},
            new Object[]{"bob", 3L, null, null, bobAuditAt}));

        // 近 30 天：admin 今天一条会话 + 两条命令，bob 今天一条会话
        Instant todayNoon = LocalDate.now()
            .atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant();
        when(sessionRepo.findOwnerAndCreatedAtSince(any())).thenReturn(List.of(
            new Object[]{"admin", todayNoon},
            new Object[]{"bob", todayNoon}));
        when(auditRepo.findOperatorAndCreatedAtSince(any())).thenReturn(List.of(
            new Object[]{"admin", todayNoon},
            new Object[]{"admin", todayNoon}));

        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(
            usage(5, 1000L),
            usage(2, 500L)));
        List<Object[]> allTime = List.<Object[]>of(new Object[]{7L, 1500L});
        when(usageRepo.sumAllTime()).thenReturn(allTime);

        Map<String, Object> result = service.overview();

        assertEquals(
            List.of("totals", "users", "daily", "freeUsage",
                "riskAlerts", "commandQuality", "blockedTop", "recentActivity"),
            new ArrayList<>(result.keySet()));

        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) result.get("totals");
        assertEquals(3L, totals.get("userCount"));
        assertEquals(2L, totals.get("enabledUserCount"));
        assertEquals(5L, totals.get("hostCount"), "只统计现有用户的主机，排除孤儿主机");
        assertEquals(3L, totals.get("sessionCount"));
        assertEquals(5L, totals.get("roundCount"));
        assertEquals(7L, totals.get("commandCount"));
        assertEquals(1L, totals.get("deniedCommandCount"));
        assertEquals(2L, totals.get("operatorRejectedCommandCount"));
        assertEquals(3L, totals.get("activeToday"),
            "今日活跃看登录+会话+命令，且不要求账号启用");
        assertEquals(0L, totals.get("pendingPasswordChangeCount"));
        assertEquals(1L, totals.get("disabledUserCount"), "carol 是停用账号");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("users");
        assertEquals(3, rows.size());
        assertEquals(List.of("bob", "admin", "carol"),
            rows.stream().map(r -> r.get("username")).toList(),
            "按最后活动倒序，从未活动过的排在最后");

        Map<String, Object> bob = rows.get(0);
        assertEquals(2L, bob.get("hostCount"));
        assertEquals(1L, bob.get("sessionCount"));
        assertEquals(0L, bob.get("roundCount"), "轮次聚合为 null 时按 0 处理");
        assertEquals(3L, bob.get("commandCount"));
        assertEquals(0L, bob.get("deniedCount"), "拒绝数聚合为 null 时按 0 处理");
        assertEquals(0L, bob.get("operatorRejectedCount"));
        assertEquals(bobAuditAt, bob.get("lastActivityAt"), "会话与命令取较晚的一个");
        assertEquals(created, bob.get("createdAt"));

        Map<String, Object> admin = rows.get(1);
        assertEquals(3L, admin.get("hostCount"));
        assertEquals(2L, admin.get("sessionCount"));
        assertEquals(5L, admin.get("roundCount"));
        assertEquals(4L, admin.get("commandCount"));
        assertEquals(1L, admin.get("deniedCount"));
        assertEquals(2L, admin.get("operatorRejectedCount"));
        assertEquals(auditAt, admin.get("lastActivityAt"));

        Map<String, Object> carol = rows.get(2);
        assertEquals(0L, carol.get("hostCount"));
        assertEquals(0L, carol.get("sessionCount"));
        assertEquals(0L, carol.get("commandCount"));
        assertNull(carol.get("lastActivityAt"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> daily = (List<Map<String, Object>>) result.get("daily");
        assertEquals(30, daily.size(), "固定输出 30 天，没有数据的天补零");
        Map<String, Object> first = daily.get(0);
        assertEquals(LocalDate.now().minusDays(29).toString(), first.get("date"));
        assertEquals(0L, first.get("sessions"));
        assertEquals(0L, first.get("commands"));
        assertEquals(0, first.get("activeUsers"));

        Map<String, Object> today = daily.get(29);
        assertEquals(LocalDate.now().toString(), today.get("date"));
        assertEquals(2L, today.get("sessions"));
        assertEquals(2L, today.get("commands"));
        assertEquals(2, today.get("activeUsers"), "同一天 admin 两条命令只算一个活跃用户");

        @SuppressWarnings("unchecked")
        Map<String, Object> freeUsage = (Map<String, Object>) result.get("freeUsage");
        assertEquals(7L, freeUsage.get("todayRequests"));
        assertEquals(1500L, freeUsage.get("todayTokens"));
        assertEquals(2L, freeUsage.get("todayUsers"));
        assertEquals(7L, freeUsage.get("totalRequests"));
        assertEquals(1500L, freeUsage.get("totalTokens"));
        assertEquals(0, freeUsage.get("dailyRequestLimit"));
        assertEquals(0L, freeUsage.get("dailyTokenLimit"));
        assertEquals(0, freeUsage.get("ratePerMinute"));
    }

    @Test
    void overview_degradesFreeUsageWhenUsageTableMissing() {
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", SysUser.ROLE_ADMIN, 1, Instant.now(), Instant.now())));
        when(usageRepo.findByUsageDate(any()))
            .thenThrow(new RuntimeException("Table 'user_llm_usage' doesn't exist"));

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> freeUsage = (Map<String, Object>) result.get("freeUsage");
        assertNull(freeUsage.get("todayRequests"));
        assertNull(freeUsage.get("todayTokens"));
        assertNull(freeUsage.get("todayUsers"));
        assertEquals(0L, freeUsage.get("totalRequests"));
        assertEquals(0L, freeUsage.get("totalTokens"));

        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) result.get("totals");
        assertEquals(1L, totals.get("userCount"), "用量读取失败不能影响看板其他数据");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> daily = (List<Map<String, Object>>) result.get("daily");
        assertEquals(30, daily.size());
    }

    @Test void historyFailurePreservesSuccessfulTodayUsage() {
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(usage(15, 50)));
        when(usageRepo.sumAllTime()).thenThrow(new RuntimeException("history unavailable"));
        var usage = (Map<?, ?>) service.overview().get("freeUsage");
        assertEquals(15L, usage.get("todayRequests"));
        assertNull(usage.get("totalRequests"));
    }

    @Test
    void overview_buildsRiskAlertsAndQualityMetrics() {
        SysUser pending = user(2L, "pending", SysUser.ROLE_USER, 1, null, Instant.now());
        pending.setMustChangePassword(1);
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", SysUser.ROLE_ADMIN, 1, Instant.now(), Instant.now()), pending));
        when(hostRepo.countByOwner()).thenReturn(List.of());
        when(sessionRepo.statsByOwner()).thenReturn(List.of());
        when(auditRepo.statsByOperator()).thenReturn(List.of());
        when(sessionRepo.findOwnerAndCreatedAtSince(any())).thenReturn(List.of());
        when(auditRepo.findOperatorAndCreatedAtSince(any())).thenReturn(List.of());
        when(usageRepo.sumAllTime()).thenReturn(List.<Object[]>of(new Object[]{0L, 0L}));

        when(configService.globalPermissionMode())
            .thenReturn(com.aiops.config.PermissionMode.AUTO);
        when(freeConfig.dailyRequests()).thenReturn(100);
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(usage(90, 900L)));
        when(auditRepo.commandCountsSince(any()))
            .thenReturn(List.<Object[]>of(new Object[]{6L, 4L}));

        when(auditRepo.qualitySince(any())).thenReturn(List.<Object[]>of(
            new Object[]{10L, 9L, 120.4}));
        when(auditRepo.failedCommandsSince(any(), any())).thenReturn(List.<Object[]>of(
            new Object[]{"systemctl restart nginx", 2L}));
        when(auditRepo.blockedCommandsSince(any(), any())).thenReturn(List.<Object[]>of(
            new Object[]{"rm -rf /tmp/x", 3L, Instant.now()}));

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> alerts = (List<Map<String, Object>>) result.get("riskAlerts");
        assertEquals(4, alerts.size(), "自动执行（AUTO） + 额度 90% + 今日拦截率 40% 共 3 条，"
            + "再加一条待改密提示");
        assertEquals("warning", alerts.get(0).get("level"));
        assertEquals("settings", alerts.get(0).get("route"));

        @SuppressWarnings("unchecked")
        Map<String, Object> quality = (Map<String, Object>) result.get("commandQuality");
        @SuppressWarnings("unchecked")
        Map<String, Object> today = (Map<String, Object>) quality.get("today");
        assertEquals(10L, today.get("executed"));
        assertEquals(9L, today.get("succeeded"));
        assertEquals(90.0, today.get("successRate"));
        assertEquals(120L, today.get("avgDurationMs"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocked = (List<Map<String, Object>>) result.get("blockedTop");
        assertEquals(1, blocked.size());
        assertEquals("rm -rf /tmp/x", blocked.get(0).get("command"));
        assertEquals(3L, blocked.get(0).get("count"));
    }

    @Test
    void overview_rendersRecentActivityWithoutLoadingLargeFields() {
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "admin", SysUser.ROLE_ADMIN, 1, null, Instant.now())));
        when(hostRepo.countByOwner()).thenReturn(List.of());
        when(sessionRepo.statsByOwner()).thenReturn(List.of());
        when(auditRepo.statsByOperator()).thenReturn(List.of());
        when(sessionRepo.findOwnerAndCreatedAtSince(any())).thenReturn(List.of());
        when(auditRepo.findOperatorAndCreatedAtSince(any())).thenReturn(List.of());
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of());
        when(usageRepo.sumAllTime()).thenReturn(List.<Object[]>of(new Object[]{0L, 0L}));

        when(hostRepo.idAndName()).thenReturn(List.<Object[]>of(new Object[]{7L, "web-01"}));
        Instant now = Instant.now();
        when(auditRepo.recentActivity(any())).thenReturn(List.<Object[]>of(
            new Object[]{11L, "alice", 7L, "df -h", "AGENT", 1, null, 0, now},
            new Object[]{10L, "bob", 7L, "rm -rf /tmp", "AGENT", 0,
                CommandAudit.REASON_OPERATOR_REJECTED_PREFIX + "用户取消", null, now},
            new Object[]{9L, "carol", null, "[账号操作] 新建账号 tom", "SYSTEM", 1,
                null, null, now}));

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> activity =
            (List<Map<String, Object>>) result.get("recentActivity");
        assertEquals(3, activity.size());
        assertEquals("SUCCESS", activity.get(0).get("result"));
        assertEquals("web-01", activity.get(0).get("hostName"));
        assertEquals("OPERATOR_REJECTED", activity.get(1).get("result"));
        assertEquals("", activity.get(2).get("hostName"), "无主机的账号操作不显示主机名");
        assertEquals("RECORDED", activity.get(2).get("result"));
    }

    /**
     * 两个人的用量合计会超过单人限额，但没有任何一个人到达上限。
     *
     * <p>回归用例：以前用「平台合计 ÷ 单人限额」，两人各 60 次、个人上限 100 时
     * 显示 120%「额度已满」，实际两人都还有 40 次可用。
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 40, 50, 60, 79})
    void overview_freeUsageRatioUsesHighestPerUserNotPlatformTotal(int each) {
        when(configService.globalPermissionMode())
            .thenReturn(com.aiops.config.PermissionMode.DEFAULT);
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of());
        when(hostRepo.countByOwner()).thenReturn(List.of());
        when(sessionRepo.statsByOwner()).thenReturn(List.of());
        when(auditRepo.statsByOperator()).thenReturn(List.of());
        when(sessionRepo.findOwnerAndCreatedAtSince(any())).thenReturn(List.of());
        when(auditRepo.findOperatorAndCreatedAtSince(any())).thenReturn(List.of());
        when(usageRepo.sumAllTime()).thenReturn(List.<Object[]>of(new Object[]{each * 2L, each * 20L}));

        when(freeConfig.dailyRequests()).thenReturn(100);
        when(freeConfig.dailyTokens()).thenReturn(10_000L);
        // alice 60 次 / 600 token，bob 60 次 / 600 token
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(
            usage(each, each * 10L), usage(each, each * 10L)));
        when(auditRepo.commandCountsSince(any())).thenReturn(List.of());

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> freeUsage = (Map<String, Object>) result.get("freeUsage");
        // 平台合计照常给出，便于看总量
        assertEquals(2L * each, freeUsage.get("todayRequests"));
        assertEquals(20L * each, freeUsage.get("todayTokens"));
        // 额度占比按单人最高用量：60 / 100 = 60%，不能是 120 / 100 = 120%
        assertEquals((long) each, freeUsage.get("maxUserRequests"));
        assertEquals(10L * each, freeUsage.get("maxUserTokens"));
        assertEquals((double) each, freeUsage.get("maxUserUsagePct"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> alerts = (List<Map<String, Object>>) result.get("riskAlerts");
        assertEquals(false, alerts.stream().anyMatch(a -> String.valueOf(a.get("title")).contains("额度")),
            "两人的使用量均未达到 80%，不应报额度告警：" + alerts);
    }

    private static UserLlmUsage usage(int requests, long tokens) {
        UserLlmUsage usage = new UserLlmUsage();
        usage.setRequests(requests);
        usage.setTokens(tokens);
        return usage;
    }
}
