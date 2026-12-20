package com.aiops.agent;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.HostExecutionService;
import com.aiops.repo.SessionRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RemediationServiceTest {
    final SessionRepositories.RemediationRepo repo = mock(SessionRepositories.RemediationRepo.class);
    final SessionEventService events = mock(SessionEventService.class);
    final HostExecutionService execution = mock(HostExecutionService.class);
    final ObjectMapper mapper = new ObjectMapper();
    final RemediationService service = new RemediationService(repo, events, execution, new CommandGuard(), mapper);
    final AgentSession session = new AgentSession();
    final SysUser owner = new SysUser();
    final Map<Long, RemediationTask> stored = new ConcurrentHashMap<>();
    ObjectNode report;
    @BeforeEach void setUp() {
        session.setId(9L); session.setHostId(7L); owner.setId(1L);
        report = mapper.createObjectNode().put("hostId", 7L).put("fixCommand", "systemctl restart nginx")
            .put("verify", "curl -fsS http://localhost/health");
        when(events.report(9L, 101L)).thenReturn(report);
        when(repo.findByReportId(anyLong())).thenAnswer(i -> Optional.ofNullable(stored.get(i.getArgument(0))));
        when(repo.saveAndFlush(any())).thenAnswer(i -> {
            RemediationTask task = i.getArgument(0); stored.put(task.getReportId(), task); return task;
        });
    }
    Map<String,Object> ok() { return Map.of("exitCode", 0, "stdout", "healthy", "stderr", "", "blocked", false); }
    @Test void materialSessionCannotApplyARecordedReport() {
        session.setTaskMode(TaskMode.MATERIAL.wire());
        assertThrows(BizException.class, () -> service.execute(session, owner, 101L, true));
        verifyNoInteractions(events, repo, execution);
    }
    @Test void repeatedAndConcurrentRequestsExecuteWriteOnce() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        when(execution.execute(7L, "systemctl restart nginx", true, owner)).thenAnswer(i -> {
            entered.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS)); return ApiResponse.ok(ok());
        });
        when(execution.execute(7L, "curl -fsS http://localhost/health", false, owner)).thenReturn(ApiResponse.ok(ok()));
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<Map<String,Object>> first = workers.submit(() -> service.execute(session, owner, 101L, true));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            Future<Map<String,Object>> second = workers.submit(() -> service.execute(session, owner, 101L, true));
            release.countDown();
            assertEquals("VERIFY_OK", first.get(3, TimeUnit.SECONDS).get("stage"));
            assertEquals("VERIFY_OK", second.get(3, TimeUnit.SECONDS).get("stage"));
        }
        service.execute(session, owner, 101L, true);
        verify(execution, times(1)).execute(7L, "systemctl restart nginx", true, owner);
        assertFalse(service.isBusy(9L));
    }
    @Test void approvalOnlyRetriesAfterExplicitConfirmation() {
        when(execution.execute(7L, "systemctl restart nginx", false, owner))
            .thenReturn(ApiResponse.ok(Map.of("blocked", true, "forceable", true, "reason", "需要确认")));
        assertEquals("NEEDS_APPROVAL", service.execute(session, owner, 101L, false).get("stage"));
        when(execution.execute(7L, "systemctl restart nginx", true, owner)).thenReturn(ApiResponse.ok(ok()));
        when(execution.execute(7L, "curl -fsS http://localhost/health", false, owner)).thenReturn(ApiResponse.ok(ok()));
        assertEquals("VERIFY_OK", service.execute(session, owner, 101L, true).get("stage"));
    }
    @Test void writeVerificationIsNeverExecuted() {
        report.put("verify", "systemctl restart nginx");
        when(execution.execute(7L, "systemctl restart nginx", true, owner)).thenReturn(ApiResponse.ok(ok()));
        assertEquals("VERIFY_BLOCKED", service.execute(session, owner, 101L, true).get("stage"));
        verify(execution, times(1)).execute(anyLong(), anyString(), anyBoolean(), any());
    }
    @Test void exceptionsBecomeUnknownAndCannotReplay() {
        when(execution.execute(anyLong(), anyString(), anyBoolean(), any())).thenThrow(new RuntimeException("socket closed"));
        assertEquals("UNKNOWN", service.execute(session, owner, 101L, true).get("stage"));
        assertEquals("UNKNOWN", service.execute(session, owner, 101L, true).get("stage"));
        verify(execution, times(1)).execute(anyLong(), anyString(), anyBoolean(), any());
    }
    @Test void hostChangeCannotApplyAnOldReportToAnotherMachine() {
        session.setHostId(8L);
        assertThrows(BizException.class, () -> service.execute(session, owner, 101L, true));
        verifyNoInteractions(execution);
    }
    @Test void anotherOwnerCannotReadOrReplayTask() {
        RemediationTask task = new RemediationTask(); task.setReportId(101L);
        task.setSessionId(9L); task.setOwnerId(2L); task.setStage("VERIFY_OK"); stored.put(101L, task);
        assertThrows(BizException.class, () -> service.execute(session, owner, 101L, true));
        verifyNoInteractions(execution);
    }
    @Test void interruptedTaskIsReportedWithoutReexecution() {
        RemediationTask task = new RemediationTask(); task.setReportId(101L);
        task.setSessionId(9L); task.setOwnerId(1L); task.setStage("EXECUTING"); stored.put(101L, task);
        var result = service.execute(session, owner, 101L, true);
        assertTrue(result.get("message").toString().contains("中断"));
        verifyNoInteractions(execution);
    }
    @Test void legacyVerificationFlagIsNotExecutedAsACommand() {
        report.put("verify", "需要");
        when(execution.execute(7L, "systemctl restart nginx", true, owner)).thenReturn(ApiResponse.ok(ok()));
        assertEquals("NO_VERIFY", service.execute(session, owner, 101L, true).get("stage"));
        verify(execution, times(1)).execute(anyLong(), anyString(), anyBoolean(), any());
    }
}

