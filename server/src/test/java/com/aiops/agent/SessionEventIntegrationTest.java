package com.aiops.agent;
import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SessionEventIntegrationTest {
    @Autowired SessionEventService events;
    @Autowired SessionRepositories.SessionEventRepo repo;
    @Autowired SessionRepositories.RemediationRepo tasks;
    @Autowired AgentSessionService sessions;
    @Test void streamedToolEventsExposeTheSameIdsAsStoredHistoryAcrossRepeatedCallIds() {
        var mapper = new tools.jackson.databind.ObjectMapper();
        for (int turn = 0; turn < 2; turn++) {
            var call = new AgentEvent.ToolCall("same", "exec_command", "df -h", "disk", 7L, true);
            var result = new AgentEvent.ToolResult("same", "exec_command", 0, true, 2, "ok", "", null);
            events.capture(994L, call);
            events.capture(994L, result);
            var rows = events.list(994L);
            assertEquals(rows.get(turn * 2).get("id"), mapper.valueToTree(call).path("storedEventId").asLong());
            assertEquals(rows.get(turn * 2 + 1).get("id"), mapper.valueToTree(result).path("storedEventId").asLong());
        }
    }
    @Test void reportIdSurvivesReloadAndCannotBeUsedForAnotherSession() {
        AgentEvent.Report report = new AgentEvent.Report("high", "nginx failed", "status failed",
            "systemctl restart nginx", "curl localhost", false, List.of(), "");
        report.setHostId(7L);
        events.capture(991L, report);
        assertNotNull(report.getReportId());
        assertEquals("nginx failed", events.report(991L, report.getReportId()).path("rootCause").asText());
        assertEquals(7L, events.report(991L, report.getReportId()).path("hostId").asLong());
        assertEquals(report.getReportId(), events.list(991L).getFirst().get("id"));
        assertThrows(BizException.class, () -> events.report(992L, report.getReportId()));
    }
    @Test void onlyCriticalEventsAreStoredAndToolOutputsAreRedacted() {
        events.capture(992L, new AgentEvent.ToolCall("c", "exec_command", "df -h", "disk", 7L, true));
        events.capture(992L, new AgentEvent.ToolResult("c", "exec_command", 0, true, 2,
            "password=secret-value", "token=private-token", null));
        events.capture(992L, new AgentEvent.Report("none", "healthy", "", "", "", false, List.of(), ""));
        assertEquals(3, events.list(992L).size());
        String payload = repo.findBySessionIdOrderByIdAsc(992L).get(1).getPayload();
        assertFalse(payload.contains("secret-value"));
        assertFalse(payload.contains("private-token"));
    }
    @Test void sessionDeletionAlsoRemovesStructuredHistoryAndTasks() {
        AgentSession session = sessions.create("event-cleanup", 7L, "check");
        Long id = session.getId();
        AgentEvent.Report report = new AgentEvent.Report("high", "down", "", "restart", "check", false, List.of(), "");
        events.capture(id, report);
        RemediationTask task = new RemediationTask();
        task.setSessionId(id); task.setReportId(report.getReportId()); task.setHostId(7L);
        task.setOwnerId(1L); task.setStage("UNKNOWN"); tasks.saveAndFlush(task);
        sessions.delete(id);
        assertTrue(events.list(id).isEmpty());
        assertTrue(tasks.findBySessionIdOrderByIdAsc(id).isEmpty());
    }
    @Test void memoryReferenceCountSurvivesReload() {
        events.capture(993L, new AgentEvent.MemoryUsed(2));
        var event = events.list(993L).getFirst();
        assertEquals("MemoryUsed", event.get("type"));
        assertEquals(java.util.Map.of("count", 2), event.get("data"));
    }
    @Test void legacyEvidenceKeepsExplicitHostAndRespectsScope() {
        AgentSession session = sessions.create("event-evidence", null, "check");
        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", null);
        assistant.toolCallsJson = "[{\"id\":\"a\",\"function\":{\"name\":\"exec_command\",\"arguments\":\"{\\\"command\\\":\\\"df -h\\\",\\\"hostId\\\":7}\"}}]";
        sessions.appendMessage(session.getId(), assistant);
        sessions.appendMessage(session.getId(), AgentLoop.Msg.tool("a", "real historical output"));
        com.aiops.agent.panel.EvidencePool pool = new com.aiops.agent.panel.EvidencePool();
        sessions.seedEvidence(session.getId(), new com.aiops.agent.tool.AgentTool.ToolContext("event-evidence", 7L), pool);
        assertEquals(1, pool.size());
        assertEquals(7L, pool.all().getFirst().hostId());
        assertTrue(pool.renderAll(6000).contains("real historical output"));
    }

}

