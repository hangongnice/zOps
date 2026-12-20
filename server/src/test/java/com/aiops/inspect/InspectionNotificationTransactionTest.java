package com.aiops.inspect;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.mail.MailService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
class InspectionNotificationTransactionTest {
    @Autowired InspectRepositories.InspectionRunRepo runs;
    @Autowired NoticeRepositories.NoticeRepo notices;
    @Autowired NoticeService noticeService;
    @Autowired PlatformTransactionManager manager;
    @Autowired com.aiops.host.HostService hosts;

    @Test
    void deletedHostNotificationCommitsWithRealHostServiceTransactionProxy() {
        var users = mock(UserRepositories.UserRepo.class);
        var user = new SysUser(); user.setId(987655L);
        when(users.findByUsername("deleted-host-test")).thenReturn(Optional.of(user));
        var mail = mock(MailService.class);
        var engine = new InspectionEngine(runs, mock(DutyDiagnosisService.class), noticeService);
        engine.setUserRepo(users); engine.setMailService(mail); engine.setHostService(hosts);
        engine.setTransactionManager(manager);
        var policy = new InspectionPolicy(); policy.setId(987655L);
        policy.setCreatedBy("deleted-host-test"); policy.setName("deleted host");
        var run = new InspectionRun(); run.setPolicyId(policy.getId()); run.setHostId(Long.MAX_VALUE);
        run.setStartedAt(Instant.now()); run.setStatus("FAILED"); run.setSummary("主机不存在");
        runs.saveAndFlush(run);
        try {
            var tx = new TransactionTemplate(manager);
            tx.executeWithoutResult(s -> engine.deliverNotification(policy, run.getHostId(), run));
            tx.executeWithoutResult(s -> engine.deliverNotification(policy, run.getHostId(), run));
            var delivered = notices.findTop50ByUserIdOrderByCreatedAtDesc(user.getId());
            assertTrue(delivered.isEmpty());
            assertNull(runs.findById(run.getId()).orElseThrow().getNotifiedAt());
            verify(mail, never()).sendToUserForHost(any(), any(), any(), any(), any(), any(), any());
        } finally {
            notices.findTop50ByUserIdOrderByCreatedAtDesc(user.getId()).forEach(notices::delete);
            runs.deleteById(run.getId());
        }
    }

    @Test
    void failedMailInsertRollsBackNoticeAndSuccessfulRetryIsIdempotent() {
        var tx = new TransactionTemplate(manager);
        var users = mock(UserRepositories.UserRepo.class);
        var user = new SysUser(); user.setId(987654L);
        when(users.findByUsername("transaction-test")).thenReturn(Optional.of(user));
        var mail = mock(MailService.class);
        var engine = new InspectionEngine(runs, mock(DutyDiagnosisService.class), noticeService);
        engine.setUserRepo(users); engine.setMailService(mail); engine.setTransactionManager(manager);
        var hostService = mock(com.aiops.host.HostService.class);
        var host = new com.aiops.host.Host(); host.setId(987654L);
        when(hostService.find(987654L)).thenReturn(Optional.of(host));
        engine.setHostService(hostService);
        var policy = new InspectionPolicy(); policy.setId(987654L); policy.setCreatedBy("transaction-test"); policy.setName("test");
        var run = new InspectionRun(); run.setPolicyId(policy.getId()); run.setHostId(987654L);
        run.setStartedAt(Instant.now()); run.setStatus("NORMAL"); run.setRecoveryPending(true);
        runs.saveAndFlush(run);
        long before = notices.count();
        try {
            doThrow(new RuntimeException("outbox unavailable")).when(mail).sendToUserForHost(any(), eq("inspection"), anyString(), anyString(), eq("INSPECTION"), any(), any());
            assertThrows(RuntimeException.class, () -> tx.executeWithoutResult(s -> engine.deliverNotification(policy, run.getHostId(), run)));
            assertEquals(before, notices.count());
            assertNull(runs.findById(run.getId()).orElseThrow().getNotifiedAt());
            doNothing().when(mail).sendToUserForHost(any(), eq("inspection"), anyString(), anyString(), eq("INSPECTION"), any(), any());
            tx.executeWithoutResult(s -> engine.deliverNotification(policy, run.getHostId(), run));
            tx.executeWithoutResult(s -> engine.deliverNotification(policy, run.getHostId(), run));
            assertEquals(before + 1, notices.count());
            assertFalse(runs.findById(run.getId()).orElseThrow().isRecoveryPending());
            verify(mail, times(2)).sendToUserForHost(any(), eq("inspection"), anyString(), anyString(), eq("INSPECTION"), any(), any());
        } finally {
            notices.findTop50ByUserIdOrderByCreatedAtDesc(987654L).forEach(notices::delete);
            runs.deleteById(run.getId());
        }
    }
}
