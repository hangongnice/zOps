package com.aiops.admin;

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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminServiceModelsTest {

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

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("enabled", true);
        snapshot.put("configured", true);
        snapshot.put("provider", "deepseek");
        snapshot.put("model", "deepseek-chat");
        snapshot.put("maskedKey", "sk-****abcd");
        snapshot.put("dailyRequests", 500);
        snapshot.put("dailyTokens", 1000000L);
        snapshot.put("ratePerMinute", 20);

        lenient().when(freeConfig.snapshot()).thenReturn(snapshot);
        lenient().when(freeConfig.contextWindow()).thenReturn(64000);
        lenient().when(freeConfig.effort()).thenReturn("high");
        lenient().when(usageRepo.findByUsageDate(any())).thenReturn(List.of());
        lenient().when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of());
    }

    private static SysUser user(long id, String name) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setNickname(name + "-nick");
        return u;
    }

    @Test
    void overview_reportsUserKeyWithoutExposingIt() {
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(
            user(1L, "alice"), user(2L, "bob")));
        when(configService.get("llm.user.1.provider")).thenReturn("deepseek");
        when(configService.get("llm.user.1.model.deepseek")).thenReturn("deepseek-chat");
        when(configService.get("llm.user.1.key.deepseek")).thenReturn("encrypted-value");
        when(configService.get("llm.user.1.web_search")).thenReturn("true");

        Map<String, Object> r = service.models();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> users = (List<Map<String, Object>>) r.get("users");
        Map<String, Object> alice = users.get(0);
        assertEquals(Boolean.TRUE, alice.get("hasOwnKey"));
        assertEquals(Boolean.TRUE, alice.get("complete"));
        assertEquals(Boolean.TRUE, alice.get("webSearch"));
        assertEquals("deepseek", alice.get("provider"));
        assertEquals("deepseek-chat", alice.get("model"));
        assertEquals(false, alice.values().stream().anyMatch(
            v -> v instanceof String && ((String) v).contains("encrypted-value")),
            "不能把 Key 密文回传给前端");

        Map<String, Object> bob = users.get(1);
        assertEquals(Boolean.FALSE, bob.get("hasOwnKey"));
        assertEquals(Boolean.FALSE, bob.get("complete"));
        assertEquals("", bob.get("model"));
    }

    @Test
    void overview_includesFreeConfigAndTodayUsage() {
        UserLlmUsage usage = new UserLlmUsage();
        usage.setRequests(7);
        usage.setTokens(900L);
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(usage));

        Map<String, Object> r = service.models();

        @SuppressWarnings("unchecked")
        Map<String, Object> free = (Map<String, Object>) r.get("free");
        assertEquals("deepseek", free.get("provider"));
        assertEquals(64000, free.get("contextWindow"));
        assertEquals("high", free.get("effort"));

        @SuppressWarnings("unchecked")
        Map<String, Object> today = (Map<String, Object>) r.get("today");
        assertEquals(7L, today.get("requests"));
        assertEquals(900L, today.get("tokens"));
    }

    /** 两个用户各 60 次（个人上限 100）：今日用量单列合计，额度占比按单人最高。 */
    @Test
    void models_todayUsageKeepsTotalAndPerUserRatioSeparate() {
        UserLlmUsage a = new UserLlmUsage();
        a.setRequests(60);
        a.setTokens(600L);
        UserLlmUsage b = new UserLlmUsage();
        b.setRequests(60);
        b.setTokens(600L);
        when(usageRepo.findByUsageDate(any())).thenReturn(List.of(a, b));
        when(freeConfig.dailyRequests()).thenReturn(100);
        when(freeConfig.dailyTokens()).thenReturn(10_000L);

        Map<String, Object> r = service.models();

        @SuppressWarnings("unchecked")
        Map<String, Object> today = (Map<String, Object>) r.get("today");
        assertEquals(120L, today.get("requests"));
        assertEquals(1200L, today.get("tokens"));
        assertEquals(60L, today.get("maxUserRequests"));
        assertEquals(600L, today.get("maxUserTokens"));
        assertEquals(60.0, today.get("maxUserUsagePct"),
            "占比按最高个人 60/100，不是平台合计 120/100");
    }
}
