package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * /api/settings 的敏感字段过滤。
 *
 * <p>普通登录用户不应拿到 {@code llm.key.*} / {@code llm.api_key_enc}
 * 这些加密后的密钥串，即使其内容无法解密。
 */
class SettingControllerTest {

    private static SysUser user(String name, boolean admin) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setRole(admin ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER);
        u.setStatus(1);
        return u;
    }

    private SettingController controller(String username, boolean admin) {
        SystemConfigService config = mock(SystemConfigService.class);
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        FileStorageService storage = mock(FileStorageService.class);

        Map<String, String> all = new LinkedHashMap<>();
        all.put("system.name", "测试平台");
        all.put("llm.provider", "deepseek");
        all.put("llm.key.deepseek", "ENCRYPTED-KEY");
        all.put("llm.api_key_enc", "ENCRYPTED-LEGACY-KEY");
        all.put("llm.user.1001.key.deepseek", "ENCRYPTED-USER-KEY");
        all.put("llm.user.1001.provider", "deepseek");
        all.put("llm.user.1001.model.deepseek", "user-model");
        all.put("llm.user.1001.base.custom", "https://user.example/v1");
        all.put("llm.user.1001.ctx.deepseek", "65536");
        all.put("llm.user.1001.effort.deepseek", "high");
        all.put("mail.from_secret", "ENCRYPTED-SMTP-SECRET");
        all.put("mail.user_1001_address", "alice@example.com");

        when(config.all()).thenReturn(all);
        when(config.approvalModes()).thenReturn(java.util.List.of());
        when(config.get("system.name")).thenReturn("测试平台");
        when(repo.findByUsername(username)).thenReturn(Optional.of(user(username, admin)));

        return new SettingController(config, repo, storage,
            mock(com.aiops.audit.AuditQueryService.class), null);
    }

    private static HttpServletRequest request(String username) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn(username);
        return req;
    }

    @Test
    void nonAdmin_cannotReadFullSettings() {
        BizException e = assertThrows(BizException.class,
            () -> controller("alice", false).all(request("alice")));

        assertEquals(403, e.getCode(), "普通用户不应读到全量系统设置");
    }

    @Test
    void admin_doesNotSeeLlmSecretsEither() {
        Map<String, Object> data = controller("root", true).all(request("root")).getData();

        assertFalse(data.containsKey("llm.key.deepseek"),
            "管理员也不应通过系统设置看到加密的厂商密钥");
        assertFalse(data.containsKey("llm.api_key_enc"),
            "管理员也不应通过系统设置看到加密的旧版密钥");
        assertTrue(data.keySet().stream().noneMatch(k -> k.startsWith("llm.user.")),
            "管理员也不应看到任何用户的 llm.user.* 配置");
        assertFalse(data.containsKey("mail.from_secret"),
            "SMTP 授权码密文不应通过通用设置接口回显");
        assertTrue(data.keySet().stream().noneMatch(k -> k.startsWith("mail.user_")),
            "用户级通知邮箱不应混进系统设置响应");
        assertTrue(data.containsKey("system.name"), "普通系统设置仍应返回");
    }

    @Test
    void admin_keepsOtherSystemSettingsVisible() {
        Map<String, Object> data = controller("root", true).all(request("root")).getData();

        assertEquals("测试平台", data.get("system.name"));
        assertEquals("deepseek", data.get("llm.provider"), "非敏感模型观测项仍可见");
    }

    @Test
    void publicSettings_exposesRegistrationEnabled() {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.get("system.name")).thenReturn("测试平台");
        when(config.get("system.short_name")).thenReturn("测试");
        when(config.get("system.logo_emoji")).thenReturn("");
        when(config.get("system.logo_type")).thenReturn("emoji");
        when(config.registrationEnabled()).thenReturn(true);

        SettingController c = new SettingController(config,
            mock(UserRepositories.UserRepo.class), mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null);

        Map<String, Object> data = c.publicSettings(request("anonymous")).getData();
        assertEquals(Boolean.TRUE, data.get("registrationEnabled"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void update_registrationToggle_persistsConfig() {
        SystemConfigService config = mock(SystemConfigService.class);
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        when(repo.findByUsername("root")).thenReturn(Optional.of(user("root", true)));
        when(config.all()).thenReturn(new LinkedHashMap<>());
        when(config.approvalModes()).thenReturn(java.util.List.of());

        SettingController c = new SettingController(config, repo, mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null);
        var policy = mock(com.aiops.user.SharedSettingsPolicy.class);
        org.mockito.Mockito.doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; }).when(policy).write(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(c, "sharedSettingsPolicy", policy);
        SettingController.UpdateRequest req = new SettingController.UpdateRequest();
        req.setRegistrationEnabled(false);

        c.update(req, request("root"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(config).setAll(captor.capture());
        assertEquals("false",
            captor.getValue().get(SystemConfigService.KEY_REGISTRATION_ENABLED));
    }

    /**
     * 19 个可配置字段全部写进去，逐个回读。
     *
     * <p>update 按品牌 / 护栏 / 注册 / 堡垒机分组后，这组断言保证拆分没有漏掉字段
     * 或写错键名。
     */
    @Test
    @SuppressWarnings("unchecked")
    void update_writesEveryConfigurableField() {
        SystemConfigService config = mock(SystemConfigService.class);
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        when(repo.findByUsername("root")).thenReturn(Optional.of(user("root", true)));
        when(config.all()).thenReturn(new LinkedHashMap<>());
        when(config.approvalModes()).thenReturn(java.util.List.of());

        SettingController c = new SettingController(config, repo, mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null);
        var policy = mock(com.aiops.user.SharedSettingsPolicy.class);
        org.mockito.Mockito.doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; }).when(policy).write(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(c, "sharedSettingsPolicy", policy);
        SettingController.UpdateRequest req = new SettingController.UpdateRequest();
        req.setSystemName("平台A");
        req.setShortName("甲");
        req.setLogoEmoji("🚀");
        req.setLogoType("emoji");
        req.setApprovalMode("auto");
        req.setGuardDeny("rm -rf /");
        req.setGuardAsk("systemctl restart sshd");
        req.setGuardAllow("df -h");
        req.setAutoChooseEnabled(true);
        req.setAutoChooseSeconds(120);
        req.setRegistrationEnabled(false);
        req.setRegistrationEmailVerify(true);
        req.setFortressRecording(true);
        req.setFortressLiveSessions(true);
        req.setFortressSessionLimits(true);
        req.setFortressSessionMaxMinutes(60);
        req.setFortressAllowedHours("8-20");
        req.setFortressAssetScope(true);
        req.setFortressSftp(true);

        c.update(req, request("root"));

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(config).setAll(captor.capture());
        Map<String, String> v = captor.getValue();
        assertEquals("平台A", v.get(SystemConfigService.KEY_SYSTEM_NAME));
        assertEquals("甲", v.get(SystemConfigService.KEY_SHORT_NAME));
        assertEquals("🚀", v.get(SystemConfigService.KEY_LOGO_EMOJI));
        assertEquals("emoji", v.get(SystemConfigService.KEY_LOGO_TYPE));
        assertEquals("auto", v.get(SystemConfigService.KEY_APPROVAL_MODE));
        assertEquals("rm -rf /", v.get(com.aiops.ssh.CommandGuard.KEY_DENY));
        assertEquals("systemctl restart sshd", v.get(com.aiops.ssh.CommandGuard.KEY_ASK));
        assertEquals("df -h", v.get(com.aiops.ssh.CommandGuard.KEY_ALLOW));
        assertEquals("true", v.get(SystemConfigService.KEY_AUTO_CHOOSE_ENABLED));
        assertEquals("120", v.get(SystemConfigService.KEY_AUTO_CHOOSE_SECONDS));
        assertEquals("false", v.get(SystemConfigService.KEY_REGISTRATION_ENABLED));
        assertEquals("true", v.get(SystemConfigService.KEY_REGISTRATION_EMAIL_VERIFY));
        assertEquals("true", v.get(SystemConfigService.KEY_FORTRESS_RECORDING));
        assertEquals("true", v.get(SystemConfigService.KEY_FORTRESS_LIVE_SESSIONS));
        assertEquals("true", v.get(SystemConfigService.KEY_FORTRESS_SESSION_LIMITS));
        assertEquals("60", v.get(SystemConfigService.KEY_FORTRESS_SESSION_MAX_MINUTES));
        assertEquals("8-20", v.get(SystemConfigService.KEY_FORTRESS_ALLOWED_HOURS));
        assertEquals("true", v.get(SystemConfigService.KEY_FORTRESS_ASSET_SCOPE));
        assertEquals("true", v.get(SystemConfigService.KEY_FORTRESS_SFTP));
        assertEquals(19, v.size(), "19 个字段应全部写入，不能漏项");
    }

    @Test
    @SuppressWarnings("unchecked")
    void update_teamFullAutoGlobalDefault_enablesTeamSwitchAutomatically() {
        SystemConfigService config = mock(SystemConfigService.class);
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        when(repo.findByUsername("root")).thenReturn(Optional.of(user("root", true)));
        when(config.all()).thenReturn(new LinkedHashMap<>());
        when(config.approvalModesForAdmin()).thenReturn(java.util.List.of());
        when(config.personalMode()).thenReturn(false);

        SettingController c = new SettingController(config, repo, mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null);
        var policy = mock(com.aiops.user.SharedSettingsPolicy.class);
        org.mockito.Mockito.doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; })
            .when(policy).write(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.springframework.test.util.ReflectionTestUtils.setField(c, "sharedSettingsPolicy", policy);

        SettingController.UpdateRequest req = new SettingController.UpdateRequest();
        var versions = mock(com.aiops.version.FileVersionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(c, "fileVersions", versions);
        req.setApprovalMode("fullAuto");
        c.update(req, request("root"));
        verify(versions).requireGlobalProtection();

        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(config).setAll(captor.capture());
        assertEquals("fullAuto", captor.getValue().get(SystemConfigService.KEY_APPROVAL_MODE));
        assertEquals("true", captor.getValue().get(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED),
            "团队版将全自动设为全局默认时应同步开启团队版全自动放行总开关");
    }

    @Test void refusesUnprotectedPersonalDefaultBeforeSaving() {
        var c = controller("tester", false);
        var config = (SystemConfigService) org.springframework.test.util.ReflectionTestUtils.getField(c, "config");
        when(config.personalMode()).thenReturn(true);
        var versions = mock(com.aiops.version.FileVersionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(c, "fileVersions", versions);
        when(versions.checkProtection(org.mockito.ArgumentMatchers.any())).thenReturn(
            new com.aiops.version.FileVersionService.ProtectionCheck(false, 1L, "请开启自动备份"));
        var req = new SettingController.MyApprovalModeRequest();
        req.setApprovalMode("fullAuto");
        assertEquals("请开启自动备份", assertThrows(BizException.class,
            () -> c.updateMyApprovalMode(req, request("tester"))).getMessage());
        verify(config, org.mockito.Mockito.never()).set(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }
}
