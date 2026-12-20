package com.aiops.config;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.llm.LlmUserContext;
import com.aiops.mail.MailConfiguration;
import com.aiops.mail.MailController;
import com.aiops.mail.MailService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.GuardRuleAdvisor;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.LinkedHashMap;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 记录现有权限；个人多账号共享设置规则仍待产品决策。 */
class SharedSettingsPermissionMatrixTest {
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final MailService mail = mock(MailService.class);
    private final IdentityPolicy identity = new IdentityPolicy(config);
    private final com.aiops.repo.NoticeRepositories.SysConfigRepo configRepo = mock(com.aiops.repo.NoticeRepositories.SysConfigRepo.class);
    private final java.util.Map<Long, SysUser> accounts = new java.util.HashMap<>();
    private final GuardRuleAdvisor guardAdvisor = mock(GuardRuleAdvisor.class);
    private final SettingController settings = new SettingController(config, users, mock(FileStorageService.class),
        mock(AuditQueryService.class), guardAdvisor, identity);
    private final MailController mailController = new MailController(config, mail, mock(SecurityService.class), users);

    SharedSettingsPermissionMatrixTest() {
        when(configRepo.lockOwnerSlot()).thenReturn(java.util.Optional.of(new SysConfig()));
        when(configRepo.lockDeploymentMode()).thenAnswer(inv -> java.util.Optional.of(config.personalMode() ? "personal" : "enterprise"));
        when(configRepo.findById(SystemConfigService.KEY_DEPLOYMENT_MODE)).thenAnswer(inv -> {
            var mode = new SysConfig(); mode.setValue(config.personalMode() ? "personal" : "enterprise");
            return java.util.Optional.of(mode);
        });
        ReflectionTestUtils.setField(mailController, "identity", identity);
        configureManager("");
        when(users.findCurrentIdentity(anyLong())).thenAnswer(inv -> {
            SysUser user = accounts.get(inv.getArgument(0));
            if (user == null) return java.util.Optional.empty();
            var view = mock(UserRepositories.UserRepo.CurrentIdentity.class);
            when(view.getId()).thenReturn(user.getId()); when(view.getUsername()).thenReturn(user.getUsername());
            when(view.getStatus()).thenReturn(user.getStatus()); when(view.getRole()).thenReturn(user.getRole());
            return java.util.Optional.of(view);
        });
        when(users.lockCurrentIdentity(anyLong())).thenAnswer(inv -> users.findCurrentIdentity(inv.getArgument(0)));
        when(users.countByStatusNot(anyInt())).thenReturn(1L);
        when(users.lockNonRetiredIds(anyInt())).thenAnswer(inv -> java.util.stream.LongStream
            .range(0, Math.min(2, users.countByStatusNot(inv.getArgument(0))))
            .boxed().toList());
        when(config.all()).thenReturn(new LinkedHashMap<>());
        when(config.get(anyString())).thenReturn("");
        when(config.approvalModes()).thenReturn(List.of());
        when(config.permissionModeFor(anyLong())).thenReturn(PermissionMode.PLAN);
        when(mail.configuration()).thenReturn(new MailConfiguration("smtp.example.test", 465, "SSL", "a@example.test", "secret", ""));
        when(mail.enabledEvents(anyLong())).thenReturn(List.of());
    }

    private void configureManager(String name) {
        var policy = new com.aiops.user.SharedSettingsPolicy(identity, users, configRepo, name);
        ReflectionTestUtils.setField(identity, "shared", policy);
        ReflectionTestUtils.setField(settings, "sharedSettingsPolicy", policy);
        ReflectionTestUtils.setField(mailController, "sharedSettingsPolicy", policy);
    }

    private MockHttpServletRequest request(long id, String role, int status) {
        var user = new SysUser(); user.setId(id); user.setUsername("user-" + id); user.setRole(role); user.setStatus(status);
        accounts.put(id, user);
        var req = new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER, user); return req;
    }

    @Test void guardAdviceUsesTheAuthorizedCallersModelAndRestoresItsPreviousContext() {
        var admin = request(5, SysUser.ROLE_ADMIN, 1);
        var member = request(6, SysUser.ROLE_USER, 1);
        var input = java.util.Map.of("requirement", "验收");
        var suggestion = new GuardRuleAdvisor.Suggestion("验收", List.of(), List.of(), List.of());
        var previous = LlmUserContext.current();
        try {
            LlmUserContext.set(99L, false);
            assertEquals(403, assertThrows(BizException.class, () -> settings.adviseGuardRules(input, member)).getCode());
            verifyNoInteractions(guardAdvisor);
            when(guardAdvisor.advise("验收")).thenAnswer(call -> {
                assertEquals(new LlmUserContext.Identity(5L, true), LlmUserContext.current());
                return suggestion;
            }).thenThrow(new IllegalStateException("合成模型错误"));
            assertEquals(suggestion, settings.adviseGuardRules(input, admin).getData());
            assertEquals(new LlmUserContext.Identity(99L, false), LlmUserContext.current());
            assertThrows(BizException.class, () -> settings.adviseGuardRules(input, admin));
            assertEquals(new LlmUserContext.Identity(99L, false), LlmUserContext.current());
        } finally {
            LlmUserContext.restore(previous);
        }
    }

    private void sharedSettingsAllowed(MockHttpServletRequest req) {
        assertNotNull(settings.all(req));
        var body = new SettingController.UpdateRequest(); body.setApprovalMode("plan"); body.setGuardDeny("example-deny");
        body.setGuardAsk("example-ask"); body.setGuardAllow("example-allow");
        settings.update(body, req);
        verify(config, atLeastOnce()).setAll(argThat(values -> "plan".equals(values.get(SystemConfigService.KEY_APPROVAL_MODE))
            && "example-deny".equals(values.get(CommandGuard.KEY_DENY))
            && "example-ask".equals(values.get(CommandGuard.KEY_ASK))
            && "example-allow".equals(values.get(CommandGuard.KEY_ALLOW))));
        assertNotNull(mailController.adminConfig(req));
        var smtp = new MailController.AdminConfigRequest(); smtp.setSmtpHost("smtp.example.test");
        mailController.saveAdminConfig(smtp, req);
        verify(config, atLeastOnce()).setAll(argThat(values -> "smtp.example.test".equals(values.get(SystemConfigService.KEY_MAIL_SMTP_HOST))));
    }

    @Test void personalSingleAccountWorksButMultipleAccountsRequireExplicitManager() {
        when(config.personalMode()).thenReturn(true);
        sharedSettingsAllowed(request(1, SysUser.ROLE_USER, 1));
        when(users.countByStatusNot(anyInt())).thenReturn(2L);
        var first = request(1, SysUser.ROLE_USER, 1);
        var second = request(2, SysUser.ROLE_ADMIN, 1);
        var body = new SettingController.UpdateRequest(); body.setGuardDeny("example");
        assertEquals(403, assertThrows(BizException.class, () -> settings.update(body, first)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> settings.update(body, second)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> mailController.saveAdminConfig(new MailController.AdminConfigRequest(), second)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> settings.all(second)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> mailController.adminConfig(second)).getCode());
        configureManager("user-1");
        sharedSettingsAllowed(first);
        assertEquals(403, assertThrows(BizException.class, () -> settings.update(body, second)).getCode());
    }

    @Test void teamPortalUsesSeparateHttpsHostAndOnlyPersonalSettingsManagerCanEnableIt() {
        when(config.personalMode()).thenReturn(true);
        when(config.lockedValue(SystemConfigService.KEY_DEPLOYMENT_MODE)).thenReturn("personal");
        var saved = new LinkedHashMap<String, String>();
        when(config.get(anyString())).thenAnswer(inv -> saved.getOrDefault(inv.getArgument(0), ""));
        doAnswer(inv -> { saved.putAll(inv.getArgument(0)); return null; }).when(config).setAll(anyMap());
        configureManager("user-1");
        var manager = request(1, SysUser.ROLE_USER, 1);
        manager.setServerName("personal.example.test");
        var member = request(2, SysUser.ROLE_USER, 1);
        var portal = new SettingController.TeamPortalRequest(true, "");
        assertEquals(403, assertThrows(BizException.class, () -> settings.saveTeamPortal(portal, member)).getCode());
        assertEquals(new SettingController.TeamPortal(true, "", false), settings.saveTeamPortal(portal, manager).getData());
        assertFalse(settings.publicSettings(manager).getData().containsKey("teamLoginUrl"));
        ReflectionTestUtils.setField(settings, "localTeamAvailable", true);
        assertEquals(true, settings.publicSettings(manager).getData().get("localTeamAvailable"));
        assertTrue(settings.teamPortal(manager).getData().fallbackConfigured());
        ReflectionTestUtils.setField(settings, "localTeamAvailable", false);
        ReflectionTestUtils.setField(settings, "teamLoginUrl", "https://team.example.test");
        assertTrue(settings.teamPortal(manager).getData().fallbackConfigured());
        assertEquals("https://team.example.test/login", settings.publicSettings(manager).getData().get("teamLoginUrl"));
        var binding = new SettingController.TeamPortalRequest(true, "https://custom.example.test");
        assertEquals(new SettingController.TeamPortal(true, "https://custom.example.test/login", true),
            settings.saveTeamPortal(binding, manager).getData());
        for (String invalid : List.of("https://personal.example.test:8091", "javascript:alert(1)")) {
            assertEquals(400, assertThrows(BizException.class, () -> settings.saveTeamPortal(
                new SettingController.TeamPortalRequest(false, invalid), manager)).getCode());
        }
        assertEquals("https://custom.example.test/login", settings.publicSettings(manager).getData().get("teamLoginUrl"));
        assertEquals("https://custom.example.test/login", settings.saveTeamPortal(
            new SettingController.TeamPortalRequest(false, null), manager).getData().url());
        assertFalse(settings.publicSettings(manager).getData().containsKey("teamLoginUrl"));
        assertEquals(new SettingController.TeamPortal(true, "", true), settings.saveTeamPortal(portal, manager).getData());
        assertEquals("https://team.example.test/login", settings.publicSettings(manager).getData().get("teamLoginUrl"));
        when(config.personalMode()).thenReturn(false);
        assertFalse(settings.publicSettings(manager).getData().containsKey("teamLoginUrl"));
        assertEquals(403, assertThrows(BizException.class, () -> settings.saveTeamPortal(portal, manager)).getCode());
    }

    @Test void teamOnlyPlatformAdminCanChangeSharedSettings() {
        when(config.personalMode()).thenReturn(false);
        var member = request(4, SysUser.ROLE_USER, 1);
        assertEquals(403, assertThrows(BizException.class, () -> settings.all(member)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> settings.update(new SettingController.UpdateRequest(), member)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> mailController.adminConfig(member)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> mailController.saveAdminConfig(new MailController.AdminConfigRequest(), member)).getCode());
        verify(config, never()).setAll(any());
        sharedSettingsAllowed(request(5, SysUser.ROLE_ADMIN, 1));
        var disabled = request(6, SysUser.ROLE_ADMIN, 0);
        assertEquals(403, assertThrows(BizException.class, () -> settings.all(disabled)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> mailController.adminConfig(disabled)).getCode());
    }

    @Test void ownApprovalAndNotificationSettingsUseAccountKeysInBothModes() {
        for (boolean personal : new boolean[]{true, false}) {
            when(config.personalMode()).thenReturn(personal);
            for (long id : new long[]{11, 12}) {
                var req = request(id, SysUser.ROLE_USER, 1);
                var approval = new SettingController.MyApprovalModeRequest(); approval.setApprovalMode("plan");
                settings.updateMyApprovalMode(approval, req);
                verify(config).set(SystemConfigService.userApprovalModeKey(id), "plan");
                var ownMail = new MailController.MyConfigRequest(); ownMail.setAddress("user" + id + "@example.test");
                mailController.saveMy(ownMail, req);
                verify(config, atLeastOnce()).setAll(argThat(values -> ("user" + id + "@example.test").equals(values.get(SystemConfigService.userMailAddressKey(id)))));
            }
            clearInvocations(config);
        }
    }
}
