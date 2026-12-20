package com.aiops.mail;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** SMTP 沿用面板设置权限，覆盖个人版与团队版的三条管理入口。 */
class MailControllerPermissionTest {
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final MailService mail = mock(MailService.class);
    private final SecurityService security = mock(SecurityService.class);
    private final MailController controller = new MailController(config, mail, security,
        mock(UserRepositories.UserRepo.class));

    private MockHttpServletRequest request(boolean personal, String role, int status) {
        when(config.personalMode()).thenReturn(personal);
        var identity = new IdentityPolicy(config);
        var policy = mock(com.aiops.user.SharedSettingsPolicy.class);
        when(policy.canWrite(any())).thenReturn(status == 1);
        ReflectionTestUtils.setField(identity, "shared", policy);
        ReflectionTestUtils.setField(controller, "identity", identity);
        doAnswer(inv -> { ((Runnable) inv.getArgument(1)).run(); return null; }).when(policy).write(any(), any());
        ReflectionTestUtils.setField(controller, "sharedSettingsPolicy", policy);
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("alice");
        user.setRole(role);
        user.setStatus(status);
        var req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USER, user);
        return req;
    }

    private void configured() {
        when(mail.configuration()).thenReturn(new MailConfiguration(
            "smtp.example.com", 465, "SSL", "ops@example.com", "private-secret", ""));
    }

    @Test
    void personalUserCanReadSaveAndTestWithoutLeakingSecret() {
        var req = request(true, SysUser.ROLE_USER, 1);
        configured();
        var result = controller.adminConfig(req).getData();
        assertEquals(true, result.get("secretSet"));
        assertFalse(result.containsValue("private-secret"));
        var body = new MailController.AdminConfigRequest();
        body.setSmtpHost("smtp.example.com");
        body.setSecret("new-secret");
        when(security.encrypt("new-secret")).thenReturn("encrypted-secret");
        controller.saveAdminConfig(body, req);
        verify(config).setAll(argThat(values -> "encrypted-secret".equals(
            values.get(SystemConfigService.KEY_MAIL_FROM_SECRET))));
        var test = new MailController.TestRequest();
        test.setTo("alice@example.com");
        controller.testAdmin(test, req);
        verify(mail).sendTest("alice@example.com");
    }

    @Test
    void teamMemberCannotUseAnySmtpManagementEndpoint() {
        var req = request(false, SysUser.ROLE_USER, 1);
        assertEquals(403, assertThrows(BizException.class,
            () -> controller.adminConfig(req)).getCode());
        assertThrows(BizException.class,
            () -> controller.saveAdminConfig(new MailController.AdminConfigRequest(), req));
        assertThrows(BizException.class,
            () -> controller.testAdmin(new MailController.TestRequest(), req));
        verify(config, never()).setAll(any());
        verifyNoInteractions(mail);
    }

    @Test
    void teamAdminCanManageButDisabledAccountCannot() {
        configured();
        assertNotNull(controller.adminConfig(request(false, SysUser.ROLE_ADMIN, 1)));
        assertThrows(BizException.class,
            () -> controller.adminConfig(request(true, SysUser.ROLE_USER, 0)));
    }
}
