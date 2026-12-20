package com.aiops.mail;

import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:mail_save_race_20261118;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "AIOPS_PERSONAL_SETTINGS_MANAGER="
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MailControllerRaceTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.SysConfigRepo settings;
    @Autowired SystemConfigService config;
    @Autowired SecurityService security;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    @MockitoSpyBean MailService mail;
    @MockitoSpyBean SharedSettingsPolicy policy;
    @MockitoBean MailSender sender;
    private String authorization;

    @BeforeEach void prepare() {
        users.deleteAll();
        config.set(PlatformAccountService.OWNER_KEY, "");
        SysUser manager = new SysUser();
        manager.setUsername("mail_manager");
        manager.setPassword("synthetic");
        manager = users.saveAndFlush(manager);
        config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, manager.getId().toString());
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        config.set(SystemConfigService.KEY_MAIL_ENABLED, "false");
        config.set(SystemConfigService.KEY_MAIL_SMTP_HOST, "");
        config.set(SystemConfigService.KEY_MAIL_FROM_ADDRESS, "");
        config.set(SystemConfigService.KEY_MAIL_FROM_SECRET, "");
        authorization = "Bearer " + security.issue(manager.getUsername());
    }

    private MvcResult save(String body) throws Exception {
        return mvc.perform(post("/api/mail/config").header("Authorization", authorization)
            .contentType("application/json").content(body)).andReturn();
    }

    @Test void staleIncompleteRequestCannotDisableNewerCompleteSettings() throws Exception {
        CountDownLatch incompleteRead = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        doAnswer(call -> {
            MailConfiguration snapshot = (MailConfiguration) call.callRealMethod();
            if (Thread.currentThread().getName().equals("first-mail-save") && !snapshot.complete()) {
                incompleteRead.countDown();
                assertTrue(releaseFirst.await(15, TimeUnit.SECONDS));
            }
            return snapshot;
        }).when(mail).configuration();
        try (var firstPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "first-mail-save"));
             var secondPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "second-mail-save"))) {
            Future<MvcResult> first = firstPool.submit(() -> save("{\"enabled\":true}"));
            boolean paused = incompleteRead.await(3, TimeUnit.SECONDS);
            if (!paused) assertEquals(400, first.get(10, TimeUnit.SECONDS).getResponse().getStatus());
            Future<MvcResult> second = secondPool.submit(() -> save(
                "{\"enabled\":true,\"smtpHost\":\"smtp.example.test\","
                    + "\"fromAddress\":\"ops@example.test\",\"secret\":\"synthetic-secret\"}"));
            MvcResult secondResult;
            try {
                secondResult = second.get(4, TimeUnit.SECONDS);
            } catch (TimeoutException lockedUntilFirstCompletes) {
                releaseFirst.countDown();
                secondResult = second.get(10, TimeUnit.SECONDS);
            } finally {
                releaseFirst.countDown();
            }
            assertEquals(400, first.get(10, TimeUnit.SECONDS).getResponse().getStatus());
            assertEquals(200, secondResult.getResponse().getStatus());
            assertEquals("true", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
            assertEquals("smtp.example.test", settings.findById(SystemConfigService.KEY_MAIL_SMTP_HOST).orElseThrow().getValue());
            assertTrue(mail.configuration().complete());
        } finally {
            releaseFirst.countDown();
        }
    }

    @Test void teamOnlyTemplateIsRejectedIfModeChangesBeforeWrite() throws Exception {
        SysUser manager = users.findByUsername("mail_manager").orElseThrow();
        manager.setRole(SysUser.ROLE_ADMIN);
        users.saveAndFlush(manager);
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        config.set(SystemConfigService.KEY_MAIL_CODE_SUBJECT, "baseline");
        CountDownLatch beforeWrite = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(call -> {
            if (Thread.currentThread().getName().equals("team-template-save")) {
                beforeWrite.countDown();
                assertTrue(resume.await(10, TimeUnit.SECONDS));
            }
            return call.callRealMethod();
        }).when(policy).write(any(), any());
        try (var executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "team-template-save"))) {
            Future<MvcResult> writing = executor.submit(() -> save("{\"codeSubject\":\"new subject\"}"));
            try {
                assertTrue(beforeWrite.await(8, TimeUnit.SECONDS));
                new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    settings.lockOwnerSlot().orElseThrow();
                    config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
                });
            } finally {
                resume.countDown();
            }
            assertEquals(403, writing.get(10, TimeUnit.SECONDS).getResponse().getStatus());
            assertEquals("baseline", settings.findById(SystemConfigService.KEY_MAIL_CODE_SUBJECT).orElseThrow().getValue());
        } finally {
            resume.countDown();
        }
    }

    @Test void enableUsesCommittedValuesEvenWhenProcessCacheIsStale() throws Exception {
        assertEquals("", config.get(SystemConfigService.KEY_MAIL_SMTP_HOST));
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var host = settings.findById(SystemConfigService.KEY_MAIL_SMTP_HOST).orElseThrow();
            host.setValue("smtp.example.test");
            settings.save(host);
            var from = settings.findById(SystemConfigService.KEY_MAIL_FROM_ADDRESS).orElseThrow();
            from.setValue("ops@example.test");
            settings.save(from);
            var secret = settings.findById(SystemConfigService.KEY_MAIL_FROM_SECRET).orElseThrow();
            secret.setValue(security.encrypt("synthetic-secret"));
            settings.save(secret);
        });
        assertEquals("", config.get(SystemConfigService.KEY_MAIL_SMTP_HOST));
        assertEquals(200, save("{\"enabled\":true}").getResponse().getStatus());
        assertEquals("true", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
    }

    @Test void corruptStoredSecretCannotEnableMail() throws Exception {
        config.set(SystemConfigService.KEY_MAIL_SMTP_HOST, "smtp.example.test");
        config.set(SystemConfigService.KEY_MAIL_FROM_ADDRESS, "ops@example.test");
        config.set(SystemConfigService.KEY_MAIL_FROM_SECRET, "invalid-ciphertext");
        assertEquals(400, save("{\"enabled\":true}").getResponse().getStatus());
        assertEquals("false", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
    }

    @Test void templateRemainsAvailableToTeamAdmin() throws Exception {
        SysUser manager = users.findByUsername("mail_manager").orElseThrow();
        manager.setRole(SysUser.ROLE_ADMIN);
        users.saveAndFlush(manager);
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        assertEquals(200, save("{\"codeSubject\":\"new subject\",\"codeBody\":\"Code: {code}\"}")
            .getResponse().getStatus());
        assertEquals("new subject", settings.findById(SystemConfigService.KEY_MAIL_CODE_SUBJECT).orElseThrow().getValue());
    }

    @Test void incompleteSaveKeepsEnteredFieldsButLeavesSwitchOff() throws Exception {
        assertEquals(400, save("{\"enabled\":true,\"smtpHost\":\"smtp.example.test\"}")
            .getResponse().getStatus());
        assertEquals("false", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
        assertEquals("smtp.example.test", settings.findById(SystemConfigService.KEY_MAIL_SMTP_HOST).orElseThrow().getValue());
    }

    @Test void enablingCanReuseExistingFieldsAndSupplyTheRemainingSecret() throws Exception {
        config.set(SystemConfigService.KEY_MAIL_SMTP_HOST, "smtp.example.test");
        config.set(SystemConfigService.KEY_MAIL_FROM_ADDRESS, "ops@example.test");
        assertEquals(200, save("{\"enabled\":true,\"secret\":\"synthetic-secret\"}")
            .getResponse().getStatus());
        assertEquals("true", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
        assertTrue(mail.configuration().complete());
    }
}
