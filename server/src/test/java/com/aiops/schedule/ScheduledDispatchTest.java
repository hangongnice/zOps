package com.aiops.schedule;

import com.aiops.audit.AuditQueryService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.TaskRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class ScheduledDispatchTest {
    @Test void leaseLostWhilePreparingSshPreventsDispatchAndCompletion() {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
            "db/migration/V118__distributed_coordination.sql")).execute(db);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(db);
        var manager = new org.springframework.jdbc.support.JdbcTransactionManager(db);
        var leases = new com.aiops.config.DistributedLeaseService(jdbc, manager, "first");
        var other = new com.aiops.config.DistributedLeaseService(jdbc, manager, "other");
        var repo = mock(TaskRepositories.ScheduledTaskRepo.class);
        var hosts = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var service = new ScheduleService(repo, hosts, ssh, new CommandGuard(), mock(AuditQueryService.class));
        var log = mock(ScheduleRunLog.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "runLog", log);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "leases", leases);
        var queued = new ArrayList<Runnable>();
        service.setScheduledExecutor(queued::add);
        var task = task(1L);
        var host = new Host(); host.setId(1L); host.setHostKeyFp("fixture");
        when(repo.findByEnabled(1)).thenReturn(List.of(task));
        when(repo.findById(1L)).thenReturn(Optional.of(task));
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenAnswer(call -> {
            jdbc.update("UPDATE distributed_task_lease SET lease_until = TIMESTAMPADD(SECOND, -1, CURRENT_TIMESTAMP(3))");
            assertTrue(other.reserveWork(ScheduleRunLog.leaseKey(1L)).isPresent());
            return "pw";
        });
        service.tick();
        queued.getFirst().run();
        verify(log).start(anyString(), eq(task), any(), eq(true));
        verify(log, never()).finish(anyString(), any(), any(), anyString(), anyString());
        verifyNoInteractions(ssh);
    }

    @Test void dispatchIsNonBlockingDeduplicatedAndRechecksQueuedTask() {
        var repo = mock(TaskRepositories.ScheduledTaskRepo.class);
        var hosts = mock(HostService.class); var ssh = mock(SshExecutor.class);
        var service = new ScheduleService(repo, hosts, ssh, new CommandGuard(), mock(AuditQueryService.class));
        var runLog = mock(ScheduleRunLog.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "runLog", runLog);
        var queued = new ArrayList<Runnable>(); service.setScheduledExecutor(queued::add);
        ScheduledTask one = task(1L), two = task(2L);
        when(repo.findByEnabled(1)).thenReturn(List.of(one, two));
        when(repo.findById(1L)).thenReturn(Optional.of(one));
        when(repo.findById(2L)).thenReturn(Optional.of(two));
        service.tick(); service.tick();
        assertEquals(2, queued.size()); verifyNoInteractions(ssh);
        one.setEnabled(0); queued.getFirst().run(); verifyNoInteractions(ssh);
        Host host = new Host(); host.setId(1L); host.setHostKeyFp("fixture");
        when(hosts.require(1L)).thenReturn(host); when(hosts.decryptPassword(host)).thenReturn("pw");
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0, "ok", "", 1, false, null));
        queued.get(1).run();
        verify(ssh).exec(any(), eq("pw"), eq("df -h"), anyInt());
        verify(runLog).finish(any(), eq(two), any(), eq("SUCCESS"), eq("ok"));
        verify(repo, never()).save(any());
    }
    private ScheduledTask task(Long id) {
        var t = new ScheduledTask(); t.setId(id); t.setCreatedBy("alice"); t.setHostId(1L);
        t.setCommand("df -h"); t.setCronExpr("0 * * * * *"); t.setEnabled(1);
        t.setLastRunAt(Instant.now().minusSeconds(120)); return t;
    }
}
