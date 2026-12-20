package com.aiops.auth;

import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailSender;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:setup_http;MODE=MySQL;DB_CLOSE_DELAY=-1", "AIOPS_INITIAL_SETUP_TOKEN=fixture-setup-token-0123456789abcdef"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SetupAndRegistrationHttpTest {
    @Autowired MockMvc mvc;
    @Autowired SystemConfigService config;
    @Autowired UserRepositories.UserRepo users;
    @Autowired com.aiops.repo.NoticeRepositories.SysConfigRepo settings;
    @Autowired CaptchaService captcha;
    @Autowired RegistrationInvitationService invitations;
    @Autowired com.aiops.attachment.AttachmentRepo attachments;
    @Autowired com.aiops.repo.HostRepositories.HostRepo hosts;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @MockitoBean MailSender sender;
    @MockitoBean com.aiops.ssh.SshExecutor ssh;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path files;

    @BeforeEach void resetPlatform() {
        users.deleteAll();
        config.set(PlatformAccountService.OWNER_KEY, "");
        config.set(PlatformAccountService.INITIAL_SETUP_COMPLETED, "false");
        settings.deleteById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY);
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "");
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");
        config.set("system.personal_registration_enabled", "false");
        config.set(SystemConfigService.KEY_FORTRESS_SFTP, "false");
        config.set(SystemConfigService.KEY_MAIL_ENABLED, "false");
    }

    private static final java.util.concurrent.atomic.AtomicInteger setupSource = new java.util.concurrent.atomic.AtomicInteger(20);

    private Cookie initialize(String mode) throws Exception {
        String address = "198.51.100." + setupSource.incrementAndGet();
        var response = mvc.perform(post("/api/auth/register").with(request -> { request.setRemoteAddr(address); return request; }).contentType("application/json")
            .content("{\"username\":\"first_account\",\"password\":\"Setup-password-2026.\",\"email\":\"first@example.test\",\"setupToken\":\"fixture-setup-token-0123456789abcdef\",\"deploymentMode\":\"" + mode + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value("enterprise".equals(mode)))
            .andReturn().getResponse();
        return sessionCookie(response);
    }

    private static Cookie sessionCookie(org.springframework.mock.web.MockHttpServletResponse response) {
        String cookie = response.getHeader("Set-Cookie");
        return new Cookie(AuthInterceptor.TOKEN_COOKIE, cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';')));
    }

    @Test void emptyDatabaseAcceptsFirstAccountFromLoopback() throws Exception {
        mvc.perform(post("/api/auth/register").with(request -> { request.setRemoteAddr("127.0.0.1"); return request; })
            .contentType("application/json").content("{\"username\":\"loopback_first\",\"password\":\"Setup-password-2026.\",\"email\":\"local@example.test\",\"setupToken\":\"fixture-setup-token-0123456789abcdef\",\"deploymentMode\":\"personal\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value(false));
    }

    @Test void proxyForwardedClientCannotInitializeEmptyDatabaseWithoutDeployerProof() throws Exception {
        mvc.perform(post("/api/auth/register").with(request -> { request.setRemoteAddr("127.0.0.1"); return request; })
            .header("X-Forwarded-For", "203.0.113.17").header("X-Forwarded-Proto", "https")
            .contentType("application/json").content("{\"username\":\"proxy_first\",\"password\":\"Setup-password-2026.\",\"email\":\"proxy@example.test\",\"deploymentMode\":\"enterprise\"}"))
            .andExpect(status().isForbidden());
        assertEquals(0, users.count());
    }

    @Test void wrongTokenCanBeRetriedViaProxyWithCorrectToken() throws Exception {
        String base = "{\"username\":\"proxy_first\",\"password\":\"Setup-password-2026.\",\"email\":\"proxy@example.test\",\"deploymentMode\":\"enterprise\",\"setupToken\":\"%s\"}";
        mvc.perform(post("/api/auth/register").with(request -> { request.setRemoteAddr("127.0.0.1"); return request; })
            .header("X-Forwarded-For", "203.0.113.17").contentType("application/json").content(base.formatted("wrong")))
            .andExpect(status().isForbidden());
        assertEquals(0, users.count());
        mvc.perform(post("/api/auth/register").with(request -> { request.setRemoteAddr("127.0.0.1"); return request; })
            .header("X-Forwarded-For", "203.0.113.17").contentType("application/json").content(base.formatted("fixture-setup-token-0123456789abcdef")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value(true));
        verifyNoInteractions(sender);
    }

    @Test void personalInitializationEnablesFilesAndLaterLoginNeedsOnlyCredentials() throws Exception {
        initialize("personal");
        mvc.perform(get("/api/settings/public")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.initialSetupRequired").value(false))
            .andExpect(jsonPath("$.data.registrationEnabled").value(false))
            .andExpect(jsonPath("$.data.fortressSftp").value(true));
        mvc.perform(post("/api/auth/login").contentType("application/json")
            .content("{\"username\":\"first_account\",\"password\":\"Setup-password-2026.\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value(false));
        verifyNoInteractions(sender);
    }

    @Test void initializedPersonalEditionCannotReuseItsDataAsTeamEdition() throws Exception {
        Cookie user = initialize("personal");
        mvc.perform(post("/api/system/mode").cookie(user).contentType("application/json")
            .content("{\"mode\":\"enterprise\"}"))
            .andExpect(status().isConflict());
        assertEquals("personal", config.deploymentMode());
    }

    @Test void personalRegistrationIsIndependentAndRequiresVerifiedEmailWithoutInvitation() throws Exception {
        Cookie manager = initialize("personal");
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "true");
        mvc.perform(get("/api/settings/public"))
            .andExpect(jsonPath("$.data.deploymentMode").value("personal"))
            .andExpect(jsonPath("$.data.registrationEnabled").value(false));
        mvc.perform(post("/api/settings").cookie(manager).contentType("application/json")
            .content("{\"registrationEnabled\":true}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/settings/public")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.registrationEnabled").value(false));
        mvc.perform(post("/api/mail/config").cookie(manager).contentType("application/json")
            .content("{\"enabled\":true,\"smtpHost\":\"smtp.example.test\",\"fromAddress\":\"ops@example.test\",\"secret\":\"test-authorization\"}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/settings").cookie(manager).contentType("application/json")
            .content("{\"registrationEnabled\":true}")).andExpect(status().isOk());
        mvc.perform(get("/api/settings/public"))
            .andExpect(jsonPath("$.data.registrationEnabled").value(true))
            .andExpect(jsonPath("$.data.registrationEmailVerify").value(true))
            .andExpect(jsonPath("$.data.registrationInvitationRequired").value(false));
        mvc.perform(post("/api/auth/register").contentType("application/json")
            .content("{\"username\":\"personal_member\",\"password\":\"Member-password-2026.\",\"email\":\"personal@example.test\",\"code\":\"invalid\"}"))
            .andExpect(status().isBadRequest());
        assertFalse(users.findByUsername("personal_member").isPresent());
    }

    private Cookie registerPersonal(String username, String clientIp) throws Exception {
        String email = username + "@example.test";
        var challenge = captcha.issue(clientIp);
        int answer = CaptchaServiceTest.answer(captcha, challenge.id());
        String proof = captcha.verify(challenge.id(), String.valueOf(answer)).token();
        mvc.perform(post("/api/auth/email-code").with(r -> { r.setRemoteAddr(clientIp); return r; })
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("email", email, "captchaToken", proof))))
            .andExpect(status().isOk());
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender).send(any(), eq(email), eq("智维 · 注册验证码"), body.capture());
        var code = java.util.regex.Pattern.compile("\\b[0-9]{6}\\b").matcher(body.getValue());
        assertTrue(code.find());
        return sessionCookie(mvc.perform(post("/api/auth/register").with(r -> { r.setRemoteAddr(clientIp); return r; })
                .contentType("application/json").content(json.writeValueAsBytes(Map.of("username", username,
                    "password", "Member-password-2026.", "email", email, "code", code.group()))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value(false)).andReturn().getResponse());
    }

    @Test void twoVerifiedPersonalAccountsKeepPrivateResourcesAndSettingsSeparate() throws Exception {
        Cookie manager = initialize("personal");
        mvc.perform(post("/api/mail/config").cookie(manager).contentType("application/json")
            .content("{\"enabled\":true,\"smtpHost\":\"smtp.example.test\",\"fromAddress\":\"ops@example.test\",\"secret\":\"test-authorization\"}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/settings").cookie(manager).contentType("application/json")
            .content("{\"registrationEnabled\":true}")).andExpect(status().isOk());
        String[] names = {"private_alice", "private_bob"};
        Cookie[] sessions = {registerPersonal(names[0], "198.51.100.171"), registerPersonal(names[1], "198.51.100.172")};
        long[] workspaces = new long[2], hostIds = new long[2], attachmentIds = new long[2];
        for (int i = 0; i < names.length; i++) {
            var user = users.findByUsername(names[i]).orElseThrow();
            assertEquals(com.aiops.user.SysUser.ROLE_USER, user.getRole());
            assertFalse(user.isTeamSelectionRequired());
            assertEquals(names[i] + "@example.test", user.getEmail());
            var workspace = mvc.perform(post("/api/workspaces").cookie(sessions[i]).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("name", names[i])))).andExpect(status().isOk()).andReturn();
            workspaces[i] = json.readTree(workspace.getResponse().getContentAsByteArray()).path("data").path("id").asLong();
            var host = new com.aiops.host.Host();
            host.setName(names[i]); host.setHost("192.0.2." + (21 + i)); host.setUsername("fixture");
            host.setCreatedBy(names[i]); host.setPasswordEnc("synthetic");
            hostIds[i] = hosts.saveAndFlush(host).getId();
            var attachment = new com.aiops.attachment.AgentAttachment();
            attachment.setOwnerId(user.getId()); attachment.setFileName(names[i] + ".txt");
            attachment.setContentType("text/plain"); attachment.setParseStatus("OK");
            attachment.setCreatedAt(java.time.Instant.now());
            attachment.setStoredPath(java.nio.file.Files.writeString(files.resolve(attachment.getFileName()), names[i]).toString());
            attachmentIds[i] = attachments.saveAndFlush(attachment).getId();
        }
        for (int i = 0; i < names.length; i++) {
            int other = 1 - i;
            Cookie mine = sessions[i];
            mvc.perform(get("/api/workspaces").cookie(mine)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].name").value(names[i]));
            mvc.perform(put("/api/workspaces/{id}", workspaces[other]).cookie(mine).contentType("application/json")
                .content("{\"name\":\"另一工作区\"}")).andExpect(status().isNotFound());
            mvc.perform(delete("/api/workspaces/{id}", workspaces[other]).cookie(mine)).andExpect(status().isNotFound());
            mvc.perform(get("/api/hosts").cookie(mine)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].name").value(names[i]));
            mvc.perform(get("/api/hosts/{id}", hostIds[i]).cookie(mine)).andExpect(status().isOk());
            mvc.perform(get("/api/hosts/{id}", hostIds[other]).cookie(mine)).andExpect(status().isForbidden());
            mvc.perform(delete("/api/hosts/{id}", hostIds[other]).cookie(mine)).andExpect(status().isForbidden());
            mvc.perform(post("/api/hosts/{id}/exec", hostIds[other]).cookie(mine).contentType("application/json")
                .content("{\"command\":\"uptime\"}")).andExpect(status().isForbidden());
            mvc.perform(get("/api/attachments").cookie(mine)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.items[0].fileName").value(names[i] + ".txt"));
            mvc.perform(get("/api/attachments/{id}/download", attachmentIds[i]).cookie(mine)).andExpect(status().isOk())
                .andExpect(content().string(names[i]));
            mvc.perform(get("/api/attachments/{id}/download", attachmentIds[other]).cookie(mine)).andExpect(status().isForbidden());
            mvc.perform(get("/api/attachments/{id}", attachmentIds[other]).cookie(mine)).andExpect(status().isForbidden());
            mvc.perform(delete("/api/attachments/{id}", attachmentIds[other]).cookie(mine)).andExpect(status().isForbidden());
            mvc.perform(get("/api/users").cookie(mine)).andExpect(status().isForbidden());
            long otherId = users.findByUsername(names[other]).orElseThrow().getId();
            mvc.perform(post("/api/users/{id}/password", otherId).cookie(mine).contentType("application/json")
                .content("{\"password\":\"Synthetic-other-password-2026.\"}")).andExpect(status().isForbidden());
            mvc.perform(post("/api/settings").cookie(mine).contentType("application/json")
                .content("{\"registrationEnabled\":false}")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(ssh);
        mvc.perform(post("/api/settings").cookie(manager).contentType("application/json")
            .content("{\"registrationEnabled\":false}")).andExpect(status().isOk());
        mvc.perform(post("/api/auth/register").contentType("application/json")
            .content("{\"username\":\"new_member\",\"password\":\"Member-password-2026.\",\"email\":\"new@example.test\"}"))
            .andExpect(status().isForbidden());
        for (String name : names) {
            mvc.perform(post("/api/auth/login").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("username", name, "password", "Member-password-2026."))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value(name));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"personal", "enterprise"})
    void verifiedEmailRecoveryStillWorksInBothEditions(String edition) throws Exception {
        Cookie prior = initialize(edition);
        mvc.perform(post("/api/mail/config").cookie(prior).contentType("application/json")
            .content("{\"enabled\":true,\"smtpHost\":\"smtp.example.test\",\"fromAddress\":\"ops@example.test\",\"secret\":\"test-authorization\"}"))
            .andExpect(status().isOk());
        config.set(SystemConfigService.KEY_MAIL_CODE_SUBJECT, "智维 · {purpose}验证码");
        config.set(SystemConfigService.KEY_MAIL_CODE_BODY, "验证码 {code}，{minutes} 分钟内有效");
        mvc.perform(post("/api/auth/reset-code").contentType("application/json").content("{\"account\":\"first_account\"}"))
            .andExpect(status().isOk());
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender).send(any(), eq("first@example.test"), anyString(), body.capture());
        var number = java.util.regex.Pattern.compile("\\b[0-9]{6}\\b").matcher(body.getValue());
        assertTrue(number.find());
        String password = "Recovered-local-password-2026.";
        mvc.perform(post("/api/auth/reset-password").contentType("application/json")
            .content(json.writeValueAsBytes(Map.of("account", "first_account", "code", number.group(), "newPassword", password))))
            .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(prior)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType("application/json")
            .content(json.writeValueAsBytes(Map.of("username", "first_account", "password", password))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value("enterprise".equals(edition)));
    }

    @Test void teamRegistrationStillRequiresInvitationAndCaptcha() throws Exception {
        initialize("enterprise");
        mvc.perform(get("/api/settings/public")).andExpect(jsonPath("$.data.registrationEnabled").value(true))
            .andExpect(jsonPath("$.data.registrationEmailVerify").value(true));
        mvc.perform(post("/api/auth/register").contentType("application/json")
            .content("{\"username\":\"member\",\"password\":\"Member-password-2026.\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/auth/captcha")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.image").value(org.hamcrest.Matchers.startsWith("data:image/png;base64,")))
            .andExpect(jsonPath("$.data.question").doesNotExist());
        mvc.perform(post("/api/auth/email-code").contentType("application/json")
            .content("{\"email\":\"member@example.test\"}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(sender);
    }

    @Test void teamEmailTemplateAndCaptchaProtectTheCompleteMemberRegistrationFlow() throws Exception {
        Cookie admin = initialize("enterprise");
        String invitationCode = invitations.issue(users.findByUsername("first_account").orElseThrow()).code();
        mvc.perform(post("/api/mail/config").cookie(admin).contentType("application/json")
            .content("{\"enabled\":true,\"smtpHost\":\"smtp.example.test\",\"smtpPort\":\"465\",\"smtpSsl\":\"SSL\",\"fromAddress\":\"ops@example.test\",\"secret\":\"test-authorization\",\"codeSubject\":\"Welcome {purpose}\",\"codeBody\":\"Code:{code} mins:{minutes}\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.codeBody").value("Code:{code} mins:{minutes}"));
        mvc.perform(post("/api/mail/config").cookie(admin).contentType("application/json")
            .content("{\"codeBody\":\"missing verification token\"}"))
            .andExpect(status().isBadRequest());
        var challenge = captcha.issue("http-test");
        int answer = CaptchaServiceTest.answer(captcha, challenge.id());
        String proof = captcha.verify(challenge.id(), String.valueOf(answer)).token();
        mvc.perform(post("/api/auth/email-code").contentType("application/json")
            .content("{\"email\":\"verified@example.test\",\"captchaToken\":\"" + proof + "\",\"inviteCode\":\"" + invitationCode + "\"}"))
            .andExpect(status().isOk());
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender).send(any(), eq("verified@example.test"), eq("Welcome 注册"), body.capture());
        String code = body.getValue().substring(5, 11);
        mvc.perform(post("/api/auth/email-code").contentType("application/json")
            .content("{\"email\":\"other@example.test\",\"captchaToken\":\"" + proof + "\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/register").contentType("application/json")
            .content("{\"username\":\"verified_member\",\"password\":\"Member-password-2026.\",\"email\":\"verified@example.test\",\"code\":\"" + code + "\",\"inviteCode\":\"" + invitationCode + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admin").value(false));
        assertEquals("verified@example.test", users.findByUsername("verified_member").orElseThrow().getEmail());
        mvc.perform(post("/api/mail/my").cookie(admin).contentType("application/json")
            .content("{\"events\":[\"inspection\"]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.events[0]").value("inspection"))
            .andExpect(jsonPath("$.data.events.length()").value(1));
        mvc.perform(post("/api/mail/my").cookie(admin).contentType("application/json")
            .content("{\"events\":[null]}"))
            .andExpect(status().isBadRequest());
    }
}
