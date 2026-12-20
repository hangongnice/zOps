package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.mail.MailService;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EmailCodeServiceTest {

    @Test
    void teamVerificationMailUsesConfiguredTemplateAndPurpose() {
        var mail = org.mockito.Mockito.mock(MailService.class);
        var config = org.mockito.Mockito.mock(com.aiops.config.SystemConfigService.class);
        org.mockito.Mockito.when(config.get(com.aiops.config.SystemConfigService.KEY_MAIL_CODE_SUBJECT)).thenReturn("{systemName} {purpose}");
        org.mockito.Mockito.when(config.get(com.aiops.config.SystemConfigService.KEY_MAIL_CODE_BODY)).thenReturn("验证码 {code} / {minutes} 分钟 / {purpose}");
        org.mockito.Mockito.when(config.get(com.aiops.config.SystemConfigService.KEY_SYSTEM_NAME)).thenReturn("示例平台");
        var service = new EmailCodeService(mail);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "config", config);
        service.send("reset", "template@example.test");
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(mail).sendToAddress(org.mockito.ArgumentMatchers.eq("template@example.test"),
            org.mockito.ArgumentMatchers.eq("示例平台 密码重置"), body.capture());
        assertTrue(body.getValue().matches("验证码 [0-9]{6} / 5 分钟 / 密码重置"));
    }

    private static final String CODE_RE = "\\d{6}";

    /** 从邮件正文里取第一个 6 位数字（正文含换行，不用 replaceAll）。 */
    private static String firstCode(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d{6}").matcher(text);
        return m.find() ? m.group() : "";
    }

    private static MailService mailCapturing(AtomicReference<String> body) {
        MailService mail = mock(MailService.class);
        doAnswer(inv -> {
            body.set(inv.getArgument(2));
            return null;
        }).when(mail).sendToAddress(anyString(), anyString(), anyString());
        return mail;
    }

    @Test
    void sentCodeCanBeVerifiedOnce() {
        AtomicReference<String> body = new AtomicReference<>();
        EmailCodeService svc = new EmailCodeService(mailCapturing(body));

        svc.send("user@example.com");
        String code = firstCode(body.get());
        assertTrue(code.matches(CODE_RE));

        assertTrue(svc.verify("user@example.com", code));
        // 一次性：同一验证码不能复用
        assertFalse(svc.verify("user@example.com", code));
    }

    @Test
    void wrongCodeIsRejected() {
        EmailCodeService svc = new EmailCodeService(mailCapturing(new AtomicReference<>()));
        svc.send("user@example.com");
        assertFalse(svc.verify("user@example.com", "000000"));
    }

    @Test
    void resendWithin60sIsRejected() {
        EmailCodeService svc = new EmailCodeService(mailCapturing(new AtomicReference<>()));
        svc.send("user@example.com");
        BizException e = assertThrows(BizException.class, () -> svc.send("user@example.com"));
        assertEquals(429, e.getCode());
    }

    @Test
    void cooldownAndVerificationAttemptsAreSharedAcrossNodes() {
        var store = new AuthStateStore.Memory();
        checkSharedEmailCodes(store, store);
    }

    static void checkSharedEmailCodes(AuthStateStore a, AuthStateStore b) {
        var body = new AtomicReference<String>();
        var first = new EmailCodeService(mailCapturing(body));
        var second = new EmailCodeService(mailCapturing(body));
        first.setAuthStateStore(a);
        second.setAuthStateStore(b);
        first.send("cross-node@example.test");
        String sent = firstCode(body.get());
        assertEquals(429, assertThrows(BizException.class, () -> second.send("cross-node@example.test")).getCode());
        assertTrue(second.verify("cross-node@example.test", sent));
        assertFalse(first.verify("cross-node@example.test", sent));

        second.send("attempts@example.test");
        String attemptedCode = firstCode(body.get());
        for (int i = 0; i < EmailCodeService.MAX_VERIFY_FAILS; i++) {
            assertFalse((i % 2 == 0 ? first : second).verify("attempts@example.test", "invalid"));
        }
        assertFalse(first.verify("attempts@example.test", attemptedCode));
        assertFalse(second.verify("attempts@example.test", attemptedCode));
    }

    @Test
    void tooManyWrongCodesBurnsTheCode() {
        AtomicReference<String> body = new AtomicReference<>();
        EmailCodeService svc = new EmailCodeService(mailCapturing(body));
        svc.send("user@example.com");
        String code = firstCode(body.get());

        // 连续错 MAX_VERIFY_FAILS 次：验证码被销毁，之后拿正确验证码来也过不了。
        // 这是防暴力枚举的关键属性 —— 6 位码 5 分钟内不许无限次试
        for (int i = 0; i < EmailCodeService.MAX_VERIFY_FAILS; i++) {
            assertFalse(svc.verify("user@example.com", "000000"));
        }
        assertFalse(svc.verify("user@example.com", code),
            "失败次数达到上限后验证码必须已销毁");
    }

    @Test
    void wrongCodesBelowLimitDoNotBurnTheCode() {
        AtomicReference<String> body = new AtomicReference<>();
        EmailCodeService svc = new EmailCodeService(mailCapturing(body));
        svc.send("user@example.com");
        String code = firstCode(body.get());

        // 少于上限的失败不销毁：手滑输错几次不该逼用户重新发信
        assertFalse(svc.verify("user@example.com", "000000"));
        assertFalse(svc.verify("user@example.com", "000000"));
        assertTrue(svc.verify("user@example.com", code));
    }

    @Test
    void emailNormalization_isCaseInsensitive() {
        AtomicReference<String> body = new AtomicReference<>();
        EmailCodeService svc = new EmailCodeService(mailCapturing(body));
        svc.send("User@Example.com");
        String code = firstCode(body.get());
        assertTrue(svc.verify("user@example.com", code));
    }

    @Test
    void sendFailurePropagates() {
        MailService mail = mock(MailService.class);
        org.mockito.Mockito.doThrow(new BizException(400, "邮件服务尚未配置"))
            .when(mail).sendToAddress(anyString(), anyString(), anyString());
        EmailCodeService svc = new EmailCodeService(mail);

        BizException e = assertThrows(BizException.class, () -> svc.send("user@example.com"));
        assertEquals(400, e.getCode());
        // 发送失败时不应留下可用验证码
        assertFalse(svc.verify("user@example.com", "123456"));
    }
}
