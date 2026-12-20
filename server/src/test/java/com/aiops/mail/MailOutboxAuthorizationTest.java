package com.aiops.mail;

import com.aiops.alert.OpsAlert;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MailOutboxAuthorizationTest {
    @Test void revocationAfterEnqueueIsCheckedBeforeSmtp() {
        for (String change : List.of("disabled", "deleted", "moved", "removed", "preference", "source")) {
            Fixture f = new Fixture(); f.enqueue();
            switch (change) {
                case "disabled" -> f.user.setStatus(0);
                case "deleted" -> when(f.hosts.find(4L)).thenReturn(Optional.empty());
                case "moved" -> f.host.setTeamId(9L);
                case "removed" -> doThrow(new BizException(403, "removed")).when(f.hosts).assertCanView(f.host, "alice");
                case "preference" -> when(f.config.get(SystemConfigService.userMailEventKey(7L, "alert"))).thenReturn("false");
                case "source" -> when(f.alerts.findById(5L)).thenReturn(Optional.empty());
            }
            f.service.drainPending();
            assertEquals("CANCELLED", f.job.status, change);
            assertNotNull(f.job.cancelReason, change);
            verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
            f.service.shutdown();
        }
    }
    @Test void authorizedRecipientIsRecheckedAndUsesCurrentAddress() {
        Fixture f = new Fixture(); f.enqueue();
        when(f.config.get(SystemConfigService.userMailAddressKey(7L))).thenReturn("new@example.com");
        f.service.drainPending();
        assertEquals("SENT", f.job.status);
        verify(f.sender).send(any(), eq("new@example.com"), eq("title"), eq("body"));
        f.service.shutdown();
    }
    @Test void databaseFailureKeepsPendingAndDoesNotSend() {
        Fixture f = new Fixture(); f.enqueue();
        when(f.alerts.findById(5L)).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(IllegalStateException.class, f.service::drainPending);
        assertEquals("PENDING", f.job.status);
        assertEquals(0, f.job.attempts);
        verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
        f.service.shutdown();
    }
    @Test void legacyPendingWithoutSourceIsCancelled() {
        Fixture f = new Fixture(); f.enqueue(); f.job.sourceType = null;
        f.service.drainPending();
        assertEquals("CANCELLED", f.job.status);
        assertNotNull(f.job.cancelReason);
        verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
        f.service.shutdown();
    }
    @Test void securityMailRechecksCurrentAdminAndSource() {
        for (boolean sourceDeleted : List.of(false, true)) {
            Fixture f = new Fixture();
            var securityAlerts = mock(com.aiops.repo.AuditRepositories.SecurityAlertRepo.class);
            var identity = mock(com.aiops.user.IdentityPolicy.class);
            ReflectionTestUtils.setField(f.service, "securityAlerts", securityAlerts);
            ReflectionTestUtils.setField(f.service, "identity", identity);
            when(securityAlerts.findById(6L)).thenReturn(sourceDeleted ? Optional.empty()
                : Optional.of(new com.aiops.security.SecurityAlert()));
            when(identity.isPlatformAdmin(f.user)).thenReturn(false);
            f.service.sendSecurityAlert(7L, "title", "body", 6L);
            f.service.drainPending();
            assertEquals("CANCELLED", f.job.status);
            verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
            f.service.shutdown();
        }
    }
    @Test void inspectionMailChecksPolicyOwnerAndHost() {
        Fixture f = new Fixture();
        var run = mock(com.aiops.inspect.InspectionRun.class);
        when(run.getHostId()).thenReturn(4L); when(run.getPolicyId()).thenReturn(11L);
        when(f.runs.findById(10L)).thenReturn(Optional.of(run));
        var policy = new com.aiops.inspect.InspectionPolicy(); policy.setCreatedBy("another-user");
        when(f.policies.findById(11L)).thenReturn(Optional.of(policy));
        f.service.sendToUserForHost(7L, "inspection", "title", "body", "INSPECTION", 10L, f.host);
        f.service.drainPending();
        assertEquals("CANCELLED", f.job.status);
        verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
        f.service.shutdown();
    }
    @Test void unscopedEventMailFailsClosed() {
        Fixture f = new Fixture();
        f.service.sendToUser(7L, "alert", "title", "body");
        f.service.drainPending();
        assertEquals("CANCELLED", f.job.status);
        verify(f.sender, never()).send(any(), anyString(), anyString(), anyString());
        f.service.shutdown();
    }
    static class Fixture {
        final SystemConfigService config = mock(SystemConfigService.class);
        final SecurityService security = mock(SecurityService.class);
        final MailSender sender = mock(MailSender.class);
        final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
        final MailOutboxRepo outbox = mock(MailOutboxRepo.class);
        final HostService hosts = mock(HostService.class);
        final AlertRepositories.OpsAlertRepo alerts = mock(AlertRepositories.OpsAlertRepo.class);
        final InspectRepositories.InspectionRunRepo runs = mock(InspectRepositories.InspectionRunRepo.class);
        final InspectRepositories.InspectionPolicyRepo policies = mock(InspectRepositories.InspectionPolicyRepo.class);
        final Host host = new Host(); final SysUser user = new SysUser();
        final MailService service; MailOutbox job;
        Fixture() {
            when(config.get(anyString())).thenReturn("");
            when(config.get(SystemConfigService.KEY_MAIL_ENABLED)).thenReturn("true");
            when(config.get(SystemConfigService.KEY_MAIL_SMTP_HOST)).thenReturn("smtp.example.com");
            when(config.get(SystemConfigService.KEY_MAIL_SMTP_PORT)).thenReturn("465");
            when(config.get(SystemConfigService.KEY_MAIL_SMTP_SSL)).thenReturn("SSL");
            when(config.get(SystemConfigService.KEY_MAIL_FROM_ADDRESS)).thenReturn("ops@example.com");
            when(config.get(SystemConfigService.KEY_MAIL_FROM_SECRET)).thenReturn("secret");
            when(config.get(SystemConfigService.userMailAddressKey(7L))).thenReturn("old@example.com");
            when(security.encrypt(anyString())).thenAnswer(i -> i.getArgument(0));
            when(security.decrypt(anyString())).thenAnswer(i -> i.getArgument(0));
            user.setId(7L); user.setUsername("alice");
            when(users.findById(7L)).thenReturn(Optional.of(user));
            host.setId(4L); host.setTeamId(8L); host.setCreatedBy("alice");
            when(hosts.find(4L)).thenReturn(Optional.of(host));
            OpsAlert alert = mock(OpsAlert.class); when(alert.getHostId()).thenReturn(4L);
            when(alerts.findById(5L)).thenReturn(Optional.of(alert));
            service = new MailService(config, security, sender, users); service.setOutbox(outbox);
            ReflectionTestUtils.setField(service, "hosts", hosts);
            ReflectionTestUtils.setField(service, "alerts", alerts);
            ReflectionTestUtils.setField(service, "runs", runs);
            ReflectionTestUtils.setField(service, "policies", policies);
            when(outbox.save(any())).thenAnswer(i -> { job = i.getArgument(0); return job; });
            when(outbox.findTop20ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(anyString(), any()))
                .thenAnswer(i -> List.of(job));
        }
        void enqueue() { service.sendToUserForHost(7L, "alert", "title", "body", "ALERT", 5L, host); }
    }
}
