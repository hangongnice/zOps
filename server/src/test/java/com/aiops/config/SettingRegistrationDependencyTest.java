package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.mail.MailConfiguration;
import com.aiops.mail.MailService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SettingRegistrationDependencyTest {
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final MailService mail = mock(MailService.class);
    private final SharedSettingsPolicy policy = mock(SharedSettingsPolicy.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final SysUser user = new SysUser();
    private final SettingController controller;

    SettingRegistrationDependencyTest() {
        var users = mock(UserRepositories.UserRepo.class);
        user.setId(7L); user.setUsername("root"); user.setStatus(1); user.setRole(SysUser.ROLE_ADMIN);
        when(users.findByUsername("root")).thenReturn(Optional.of(user));
        when(request.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn("root");
        when(config.lockedValue(anyString())).thenReturn("false");
        when(config.lockedValue(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY)).thenReturn("7");
        when(config.all()).thenReturn(Map.of());
        when(config.get(anyString())).thenReturn("");
        when(config.permissionModeFor(anyLong())).thenReturn(PermissionMode.AUTO);
        when(policy.canWrite(any())).thenReturn(true);
        var identity = new com.aiops.user.IdentityPolicy(config);
        ReflectionTestUtils.setField(identity, "shared", policy);
        controller = new SettingController(config, users, mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null, identity);
        ReflectionTestUtils.setField(controller, "sharedSettingsPolicy", policy);
        ReflectionTestUtils.setField(controller, "mail", mail);
        doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; })
            .when(policy).write(any(), any());
    }

    private void personal() {
        when(config.personalMode()).thenReturn(true);
        when(config.lockedValue(SystemConfigService.KEY_DEPLOYMENT_MODE)).thenReturn("personal");
    }

    private SettingController.UpdateRequest enable() {
        var req = new SettingController.UpdateRequest();
        req.setRegistrationEnabled(true);
        return req;
    }

    @Test void personalCannotBypassMandatoryVerificationWithExplicitFalse() {
        personal();
        var req = enable(); req.setRegistrationEmailVerify(false);
        BizException error = assertThrows(BizException.class, () -> controller.update(req, request));
        assertEquals(400, error.getCode()); assertTrue(error.getMessage().contains("SMTP"));
        verify(config, never()).setAll(anyMap());
    }

    @Test void personalRejectsIncompleteMailEvenIfEnabled() {
        personal();
        when(config.lockedValue(SystemConfigService.KEY_MAIL_ENABLED)).thenReturn("true");
        when(mail.completeForWrite(anyMap())).thenReturn(false);
        assertThrows(BizException.class, () -> controller.update(enable(), request));
        verify(config, never()).setAll(anyMap());
    }

    @Test void personalAllowsConfiguredMailAndUsesPersonalRegistrationKey() {
        personal();
        when(config.lockedValue(SystemConfigService.KEY_MAIL_ENABLED)).thenReturn("true");
        when(mail.completeForWrite(anyMap())).thenReturn(true);
        controller.update(enable(), request);
        verify(config).setAll(argThat(v -> "true".equals(v.get(SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED))));
    }

    @Test void enterpriseWithoutVerificationDoesNotRequireMail() {
        var req = enable(); req.setRegistrationEmailVerify(false);
        controller.update(req, request);
        verify(config).setAll(argThat(v -> "true".equals(v.get(SystemConfigService.KEY_REGISTRATION_ENABLED))));
        verify(mail, never()).completeForWrite(anyMap());
    }

    @Test void enterpriseEnablingVerificationForExistingRegistrationChecksDependenciesUnderLock() {
        when(config.lockedValue(SystemConfigService.KEY_REGISTRATION_ENABLED)).thenReturn("true");
        var req = new SettingController.UpdateRequest(); req.setRegistrationEmailVerify(true);
        assertThrows(BizException.class, () -> controller.update(req, request));
        verify(policy).write(any(), any()); verify(config, never()).setAll(anyMap());
    }

    @Test void enterpriseOpeningRegistrationUsesExistingVerificationFlag() {
        when(config.lockedValue(SystemConfigService.KEY_REGISTRATION_EMAIL_VERIFY)).thenReturn("true");
        assertThrows(BizException.class, () -> controller.update(enable(), request));
        verify(config, never()).setAll(anyMap());
    }

    @Test void closingRegistrationDoesNotRequireMail() {
        personal(); var req = new SettingController.UpdateRequest(); req.setRegistrationEnabled(false);
        controller.update(req, request);
        verify(config).setAll(argThat(v -> "false".equals(v.get(SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED))));
        verify(mail, never()).completeForWrite(anyMap());
    }

    @Test void unrelatedSettingsRemainSavableWhileMailIsUnavailable() {
        personal(); var req = new SettingController.UpdateRequest(); req.setSystemName("new name");
        controller.update(req, request);
        verify(config).setAll(argThat(v -> "new name".equals(v.get(SystemConfigService.KEY_SYSTEM_NAME))));
        verify(mail, never()).completeForWrite(anyMap());
    }

    @Test void capabilitiesAreOnlyBooleansForOrdinaryAuthenticatedUsers() {
        user.setRole(SysUser.ROLE_USER);
        when(mail.configuration()).thenReturn(new MailConfiguration("smtp.example", 465, "SSL", "from@example", "secret", ""));
        when(mail.globallyEnabled()).thenReturn(true);
        ReflectionTestUtils.setField(controller, "managedEnabled", true);
        Map<?, ?> state = (Map<?, ?>) controller.my(request).getData().get("platformCapabilities");
        assertEquals(Map.of("managedEnabled", true, "releaseEnabled", false, "mailEnabled", true, "mailConfigured", true), state);
        assertTrue(state.values().stream().allMatch(Boolean.class::isInstance));
    }

    @Test void capabilityEndpointStillRequiresAuthentication() {
        assertThrows(BizException.class, () -> controller.my(mock(HttpServletRequest.class)));
    }
}
