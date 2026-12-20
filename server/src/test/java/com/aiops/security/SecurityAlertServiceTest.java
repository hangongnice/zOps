package com.aiops.security;

import com.aiops.notice.NoticeService;
import com.aiops.repo.AuditRepositories;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SecurityAlertServiceTest {

    @Test
    void repeatedRejects_createAlertAndNotifyAdmins() {
        AuditRepositories.AuditRepo audit = mock(AuditRepositories.AuditRepo.class);
        AuditRepositories.SecurityAlertRepo alerts = mock(AuditRepositories.SecurityAlertRepo.class);
        NoticeService notice = mock(NoticeService.class);

        when(alerts.existsByOperatorAndKindAndCreatedAtAfter(anyString(), anyString(), any()))
            .thenReturn(false);
        when(alerts.save(any())).thenAnswer(inv -> inv.getArgument(0));

        SecurityAlertService svc = new SecurityAlertService(audit, alerts, notice);
        svc.scan(List.of(new Object[][]{{"alice", 7L}}),
            SecurityAlert.KIND_REPEATED_REJECT, "10 分钟内被护栏拦截 %d 次");

        verify(alerts).save(any(SecurityAlert.class));
        verify(notice).pushTextToAdmins(anyString(), anyString(), eq("security"));
    }

    @Test
    void withinDedupWindow_skips() {
        AuditRepositories.AuditRepo audit = mock(AuditRepositories.AuditRepo.class);
        AuditRepositories.SecurityAlertRepo alerts = mock(AuditRepositories.SecurityAlertRepo.class);
        NoticeService notice = mock(NoticeService.class);

        when(alerts.existsByOperatorAndKindAndCreatedAtAfter(anyString(), anyString(), any()))
            .thenReturn(true);

        SecurityAlertService svc = new SecurityAlertService(audit, alerts, notice);
        svc.scan(List.of(new Object[][]{{"alice", 7L}}),
            SecurityAlert.KIND_REPEATED_REJECT, "10 分钟内被护栏拦截 %d 次");

        verify(alerts, never()).save(any());
        verify(notice, never()).pushTextToAdmins(anyString(), anyString(), anyString());
    }

    @Test
    void noRows_doesNothing() {
        AuditRepositories.AuditRepo audit = mock(AuditRepositories.AuditRepo.class);
        AuditRepositories.SecurityAlertRepo alerts = mock(AuditRepositories.SecurityAlertRepo.class);
        NoticeService notice = mock(NoticeService.class);

        new SecurityAlertService(audit, alerts, notice)
            .scan(List.of(), SecurityAlert.KIND_HARD_BLOCK_PROBE, "x %d");

        verify(alerts, never()).save(any());
    }
}
