package com.aiops.config;

import com.aiops.llm.LlmUserContext;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 审核模式的取值优先级：用户个人配置 > 全局配置。
 *
 * <p>个人模式的键为 {@code agent.user.<id>.approval_mode}，只在
 * {@link LlmUserContext} 有当前用户时生效；没有上下文（后台线程、定时任务）
 * 仍走全局配置，行为不能改变。
 */
class SystemConfigServiceApprovalTest {

    /**
     * 对外只暴露四档：默认 / 只读规划 / 不打扰 / AI 自审。
     *
     * <p>acceptEdits 与 bypassPermissions 在所有场景下的实际行为与 default 完全相同，
     * 继续展示只会让用户以为选了有区别。
     */
    @Test
    void approvalModesExposeOnlyFour() {
        List<Map<String, String>> modes = service().approvalModes();

        assertEquals(4, modes.size(), "审批档位应只剩四档");
        assertEquals(List.of("default", "plan", "dontAsk", "auto"),
            modes.stream().map(m -> m.get("value")).toList());
    }

    @Test
    void personalModeExposesFullAutoMode() {
        put(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        List<Map<String, String>> modes = service().approvalModes();
        assertEquals(List.of("default", "plan", "dontAsk", "auto", "fullAuto"),
            modes.stream().map(m -> m.get("value")).toList());
    }

    @Test
    void teamModeExposesFullAutoOnlyWhenEnabled() {
        put(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        assertEquals(4, service().approvalModes().size());
        assertEquals(List.of("default", "plan", "dontAsk", "auto", "fullAuto"),
            service().approvalModesForAdmin().stream().map(m -> m.get("value")).toList(),
            "团队版面板设置对平台管理员应始终展示全自动完全放行模式");

        put(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED, "true");
        assertEquals(List.of("default", "plan", "dontAsk", "auto", "fullAuto"),
            service().approvalModes().stream().map(m -> m.get("value")).toList());
    }

    private final Map<String, SysConfig> rows = new LinkedHashMap<>();

    private SystemConfigService service() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenAnswer(inv -> List.copyOf(rows.values()));
        when(repo.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get(inv.getArgument(0))));
        when(repo.save(any(SysConfig.class))).thenAnswer(inv -> {
            SysConfig c = inv.getArgument(0);
            rows.put(c.getKey(), c);
            return c;
        });
        UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        com.aiops.user.SysUser user = new com.aiops.user.SysUser();
        user.setId(7L);
        user.setUsername("test-user");
        user.setRole(com.aiops.user.SysUser.ROLE_USER);
        user.setMaxPermissionMode("auto");
        when(users.findById(7L)).thenReturn(Optional.of(user));
        return new SystemConfigService(repo, users);
    }

    private void put(String key, String value) {
        SysConfig c = new SysConfig();
        c.setKey(key);
        c.setValue(value);
        rows.put(key, c);
    }

    @AfterEach
    void tearDown() {
        rows.remove(SystemConfigService.userApprovalModeKey(7L));
        LlmUserContext.clear();
    }

    @Test
    void noUserContext_usesGlobalMode() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "auto");
        SystemConfigService config = service();

        assertEquals(PermissionMode.AUTO, config.permissionMode(),
            "没有用户上下文时应使用全局模式");
    }

    @Test
    void userWithOwnMode_overridesGlobal() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "auto");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(7L), "plan");

        LlmUserContext.set(7L);
        try {
            assertEquals(PermissionMode.PLAN, config.permissionMode(),
                "用户 7 配了 plan，应优先于全局 auto");
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void userWithoutOwnMode_fallsBackToGlobal() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "dontAsk");
        SystemConfigService config = service();

        LlmUserContext.set(7L);
        try {
            assertEquals(PermissionMode.DONT_ASK, config.permissionMode(),
                "用户没配个人模式时应回退到全局模式");
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void userWithIllegalOwnMode_fallsBackToGlobal() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "auto");
        SystemConfigService config = service();
        config.set(SystemConfigService.userApprovalModeKey(7L), "not-a-mode");

        LlmUserContext.set(7L);
        try {
            assertEquals(PermissionMode.AUTO, config.permissionMode(),
                "个人模式值非法时应忽略并回退到全局模式");
        } finally {
            LlmUserContext.clear();
        }
    }
}
