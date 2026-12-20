package com.aiops.mail;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MailServiceTest {

    @Test
    void disabledEventDoesNotQueueMailAndPendingEventIsCancelledAfterOptOut() {
        var config = configured("true", "true", "me@example.com");
        when(config.get(SystemConfigService.userMailEventKey(USER_ID, "alert"))).thenReturn("false");
        when(config.get(SystemConfigService.userMailEventKey(USER_ID, "inspection"))).thenReturn("");
        var outbox = mock(MailOutboxRepo.class);
        var sender = mock(MailSender.class);
        var service = new MailService(config, security(), sender, userRepo());
        service.setOutbox(outbox);
        service.sendToUser(USER_ID, "alert", "host alert", "body");
        verify(outbox, never()).save(any());
        service.sendToUser(USER_ID, "inspection", "inspection", "body");
        var captured = org.mockito.ArgumentCaptor.forClass(MailOutbox.class);
        verify(outbox).save(captured.capture());
        assertEquals("inspection", captured.getValue().eventType);
        when(config.get(SystemConfigService.userMailEventKey(USER_ID, "inspection"))).thenReturn("false");
        when(outbox.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(anyString(), any())).thenReturn(java.util.List.of(captured.getValue()));
        service.drainPending();
        assertEquals("CANCELLED", captured.getValue().status);
        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
        service.shutdown();
    }

    private static final Long USER_ID = 7L;

    private static SystemConfigService configured(String enabled, String userEnabled,
                                                  String userAddress) {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.get(SystemConfigService.KEY_MAIL_ENABLED)).thenReturn(enabled);
        when(config.get(SystemConfigService.KEY_MAIL_SMTP_HOST)).thenReturn("smtp.example.com");
        when(config.get(SystemConfigService.KEY_MAIL_SMTP_PORT)).thenReturn("465");
        when(config.get(SystemConfigService.KEY_MAIL_SMTP_SSL)).thenReturn("SSL");
        when(config.get(SystemConfigService.KEY_MAIL_FROM_ADDRESS)).thenReturn("ops@example.com");
        when(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET)).thenReturn("cipher");
        when(config.get(SystemConfigService.KEY_MAIL_DEFAULT_RECIPIENT)).thenReturn("");
        when(config.get(SystemConfigService.userMailEnabledKey(USER_ID))).thenReturn(userEnabled);
        when(config.get(SystemConfigService.userMailAddressKey(USER_ID))).thenReturn(userAddress);
        return config;
    }

    private static SecurityService security() {
        SecurityService s = mock(SecurityService.class);
        when(s.encrypt(anyString())).thenAnswer(i -> i.getArgument(0));
        when(s.decrypt(anyString())).thenAnswer(i -> i.getArgument(0));
        when(s.decrypt("cipher")).thenReturn("secret");
        return s;
    }

    private static UserRepositories.UserRepo userRepo() {
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        SysUser u = new SysUser();
        u.setId(USER_ID);
        when(repo.findById(USER_ID)).thenReturn(Optional.of(u));
        return repo;
    }

    @Test
    void configuration_decryptsSecret() {
        MailService svc = new MailService(configured("true", "true", "me@example.com"),
            security(), mock(MailSender.class), userRepo());
        MailConfiguration cfg = svc.configuration();
        assertEquals("smtp.example.com", cfg.host());
        assertEquals(465, cfg.port());
        assertEquals("secret", cfg.secret());
        assertTrue(cfg.complete());
    }

    @Test
    void sendToUser_skipsWhenGlobalOff() {
        MailSender sender = mock(MailSender.class);
        MailService svc = new MailService(configured("false", "true", "me@example.com"),
            security(), sender, userRepo());

        svc.setOutbox(queue());
        svc.sendToUser(USER_ID, "标题", "正文");

        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
    }

    @Test
    void sendToUser_skipsWhenUserDisabled() {
        MailSender sender = mock(MailSender.class);
        MailService svc = new MailService(configured("true", "false", "me@example.com"),
            security(), sender, userRepo());

        svc.setOutbox(queue());
        svc.sendToUser(USER_ID, "标题", "正文");

        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
    }

    @Test
    void sendToUser_skipsWhenAddressBlank() {
        MailSender sender = mock(MailSender.class);
        MailService svc = new MailService(configured("true", "true", ""),
            security(), sender, userRepo());

        svc.setOutbox(queue());
        svc.sendToUser(USER_ID, "标题", "正文");

        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
    }

    @Test
    void sendToUser_sendsWhenEnabled() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        MailSender sender = mock(MailSender.class);
        org.mockito.Mockito.doAnswer(inv -> {
            latch.countDown();
            return null;
        }).when(sender).send(any(), anyString(), anyString(), anyString());

        MailService svc = new MailService(configured("true", "true", "me@example.com"),
            security(), sender, userRepo());
        svc.setOutbox(queue());
        svc.sendToUser(USER_ID, "巡检发现异常", "磁盘 95%");

        svc.drainPending();
        assertTrue(latch.await(3, TimeUnit.SECONDS), "异步发送应在 3 秒内发生");
        verify(sender).send(any(), org.mockito.ArgumentMatchers.eq("me@example.com"),
            org.mockito.ArgumentMatchers.eq("巡检发现异常"), anyString());
    }

    @Test
    void sendToUser_fallsBackToAccountEmailWhenNothingConfigured() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        MailSender sender = mock(MailSender.class);
        org.mockito.Mockito.doAnswer(inv -> {
            latch.countDown();
            return null;
        }).when(sender).send(any(), anyString(), anyString(), anyString());

        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        SysUser u = new SysUser();
        u.setId(USER_ID);
        u.setEmail("account@example.com");
        when(repo.findById(USER_ID)).thenReturn(Optional.of(u));

        // 设置页里既没配通知开关也没配通知邮箱：默认开启，并回落到账号邮箱
        MailService svc = new MailService(configured("true", "", ""), security(), sender, repo);
        svc.setOutbox(queue());
        svc.sendToUser(USER_ID, "巡检发现异常", "磁盘 95%");

        svc.drainPending();
        assertTrue(latch.await(3, TimeUnit.SECONDS), "未单独配置时也应发到账号邮箱");
        verify(sender).send(any(),
            org.mockito.ArgumentMatchers.eq("account@example.com"), anyString(), anyString());
    }

    @Test
    void sendTest_rejectsIncompleteConfig() {
        SystemConfigService config = configured("true", "false", "");
        when(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET)).thenReturn("");
        MailService svc = new MailService(config, security(), mock(MailSender.class), userRepo());

        BizException e = assertThrows(BizException.class, () -> svc.sendTest("me@example.com"));
        assertEquals(400, e.getCode());
    }

    @Test
    void ready_requiresSwitchAndCompleteConfig() {
        MailService on = new MailService(configured("true", "true", "me@example.com"),
            security(), mock(MailSender.class), userRepo());
        MailService off = new MailService(configured("false", "true", "me@example.com"),
            security(), mock(MailSender.class), userRepo());

        assertTrue(on.ready());
        assertFalse(off.ready());
    }
    private static MailOutboxRepo queue() {
        var repo = mock(MailOutboxRepo.class);
        var jobs = new java.util.ArrayList<MailOutbox>();
        when(repo.save(any())).thenAnswer(i -> {
            MailOutbox job = i.getArgument(0);
            if (!jobs.contains(job)) jobs.add(job);
            return job;
        });
        when(repo.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(anyString(), any()))
            .thenAnswer(i -> jobs.stream().filter(j -> "PENDING".equals(j.status)).toList());
        return repo;
    }

    @Test
    void queuedMailSurvivesServiceRecreationAndRetries() {
        var repo = queue();
        var sender = mock(MailSender.class);
        org.mockito.Mockito.doThrow(new RuntimeException("temporary SMTP failure")).doNothing()
            .when(sender).send(any(), anyString(), anyString(), anyString());
        var config = configured("true", "true", "me@example.com");
        var first = new MailService(config, security(), sender, userRepo());
        first.setOutbox(repo);
        first.sendToUser(USER_ID, "title", "body");
        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
        first.shutdown();
        var restarted = new MailService(config, security(), sender, userRepo());
        restarted.setOutbox(repo);
        restarted.drainPending();
        var pending = repo.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc("PENDING", java.time.Instant.now());
        assertEquals(1, pending.getFirst().attempts);
        restarted.drainPending();
        restarted.drainPending();
        verify(sender, org.mockito.Mockito.times(2)).send(any(), anyString(), anyString(), anyString());
        assertEquals("SENT", pending.getFirst().status);
        restarted.shutdown();
    }

    @Test
    void retryBudgetAndOptOutAreRespected() {
        var repo = queue();
        var sender = mock(MailSender.class);
        org.mockito.Mockito.doThrow(new RuntimeException("offline"))
            .when(sender).send(any(), anyString(), anyString(), anyString());
        var config = configured("true", "true", "me@example.com");
        var svc = new MailService(config, security(), sender, userRepo()); svc.setOutbox(repo);
        svc.sendToUser(USER_ID, "title", "body");
        var job = repo.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc("PENDING", java.time.Instant.now()).getFirst();
        svc.drainPending(); svc.drainPending(); svc.drainPending(); svc.drainPending();
        assertEquals("FAILED", job.status);
        verify(sender, org.mockito.Mockito.times(3)).send(any(), anyString(), anyString(), anyString());
        svc.sendToUser(USER_ID, "another", "body");
        when(config.get(SystemConfigService.userMailEnabledKey(USER_ID))).thenReturn("false");
        svc.drainPending();
        verify(sender, org.mockito.Mockito.times(3)).send(any(), anyString(), anyString(), anyString());
        svc.shutdown();
    }
    @Test
    void incompleteSmtpQueuesWithoutConsumingAttemptsAndSendsAfterRepair() {
        var config = configured("true", "true", "me@example.com");
        when(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET)).thenReturn("");
        var repo = queue(); var sender = mock(MailSender.class);
        var svc = new MailService(config, security(), sender, userRepo()); svc.setOutbox(repo);
        svc.sendToUser(USER_ID, "title", "body");
        var job = repo.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc("PENDING", java.time.Instant.now()).getFirst();
        svc.drainPending(); assertEquals(0, job.attempts);
        verify(sender, never()).send(any(), anyString(), anyString(), anyString());
        when(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET)).thenReturn("cipher");
        svc.drainPending(); assertEquals("SENT", job.status); svc.shutdown();
    }
}
