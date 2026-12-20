package com.aiops.memory;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MemoryHistoryIntegrationTest {
    @Autowired FaultMemoryService faults;
    @Autowired MemoryHistoryService history;

    @Autowired com.aiops.repo.SessionRepositories.SessionEventRepo sessionEvents;
    @Autowired com.aiops.repo.MemoryRepositories.MemoryEventRepo memoryEvents;

    @Test void currentReferencesReadTheNewestMarkerAndReviewFiltersTimeBeforeLimiting() {
        long session = 991001L;
        var start = java.time.Instant.parse("2026-01-01T10:00:00Z");
        for (int i = 0; i < 2; i++) {
            var turn = new com.aiops.agent.SessionEvent();
            turn.setSessionId(session); turn.setEventType("MemoryReviewStarted"); turn.setPayload("{}");
            org.springframework.test.util.ReflectionTestUtils.setField(turn, "createdAt", start.plusSeconds(i));
            sessionEvents.saveAndFlush(turn);
        }
        var last = sessionEvents.findFirstBySessionIdAndEventTypeOrderByIdDesc(session, "MemoryReviewStarted").orElseThrow();
        for (int i = 0; i < 65; i++) {
            var ref = new MemoryEvent();
            ref.userId = 9107L; ref.sessionId = i == 1 ? session + 1 : session;
            ref.memoryId = 100L + i; ref.action = i == 2 ? "CREATED" : "REFERENCED";
            ref.revision = 1; ref.snapshot = "{\"symptom\":\"fixture\"}"; ref.note = "";
            ref.createdAt = start.plusSeconds(i == 0 ? 1 : i + 1);
            ref.eventKey = (i == 0 || i == 64) ? FaultMemoryService.fingerprint("reference:" + session + ":" + ref.memoryId,
                String.valueOf(last.getId())) : java.util.UUID.randomUUID().toString();
            memoryEvents.save(ref);
        }
        var ids = memoryEvents.referenceIdsInWindow(session, start.plusSeconds(1), start.plusSeconds(3),
            org.springframework.data.domain.PageRequest.of(0, 60));
        assertEquals(java.util.List.of(100L), ids);
        assertEquals(start.plusSeconds(1), last.getCreatedAt());
        assertEquals(java.util.List.of(164L), faults.references(session, "fixture").stream().map(r -> r.get("id")).toList());
    }

    @Test void manualRevisionKeepsPreviousContentAndPrivateHistoryCannotCrossAccounts() {
        var owner = new MemoryScopeService.Scope(9107L, null);
        var other = new MemoryScopeService.Scope(9108L, null);
        FaultMemory memory = faults.addManualForScope(owner, "站点不通", "空配置目录覆盖默认文件", "", "curl localhost");
        faults.updateForScope(memory.getId(), owner, "站点不通", "实际监听端口错误", "", "curl localhost");
        var records = history.list(owner, memory.getId());
        assertEquals(2, records.size());
        assertEquals("空配置目录覆盖默认文件", records.getLast().snapshot().path("rootCause").asText());
        assertEquals("实际监听端口错误", records.getFirst().snapshot().path("rootCause").asText());
        assertEquals(2, records.getFirst().revision());
        assertEquals(0, memory.getVerified());
        assertTrue(history.list(other, memory.getId()).isEmpty());
        faults.deleteForScope(memory.getId(), owner);
        assertTrue(history.list(owner, memory.getId()).isEmpty());
    }
}
