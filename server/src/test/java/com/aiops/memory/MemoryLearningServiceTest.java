package com.aiops.memory;

import com.aiops.agent.AgentEvent;
import com.aiops.agent.SessionEvent;
import com.aiops.llm.LlmClient;
import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.SessionRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MemoryLearningServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final MemoryScopeService scopes = mock(MemoryScopeService.class);
    private final FaultMemoryService faults = mock(FaultMemoryService.class);
    private final MemoryHistoryService history = mock(MemoryHistoryService.class);
    private final MemoryRepositories.FaultMemoryRepo memories = mock(MemoryRepositories.FaultMemoryRepo.class);
    private final MemoryRepositories.MemoryEventRepo events = mock(MemoryRepositories.MemoryEventRepo.class);
    private final SessionRepositories.SessionEventRepo sessionEvents = mock(SessionRepositories.SessionEventRepo.class);
    private final MemoryScopeService.Scope scope = new MemoryScopeService.Scope(7L, null);
    private final List<String> actions = new ArrayList<>();
    private final Set<String> committed = new HashSet<>();
    private FaultMemory old;
    private MemoryLearningService service;
    private AgentEvent.Report report;

    @BeforeEach
    void setup() {
        old = new FaultMemory(); old.setId(11L); old.setOwnerId(7L); old.setHostId(4L);
        old.setSymptom("Nginx 网站打不开"); old.setRootCause("空挂载覆盖默认配置");
        old.setVerified(1); old.setEnabled(1);
        var transaction = mock(TransactionTemplate.class);
        doAnswer(call -> { call.<Consumer<org.springframework.transaction.TransactionStatus>>getArgument(0)
            .accept(mock(org.springframework.transaction.TransactionStatus.class)); return null; })
            .when(transaction).executeWithoutResult(any());
        service = new MemoryLearningService(llm, mapper, scopes, faults, history, memories, events, sessionEvents,
            transaction);
        when(scopes.forAgent("qa", 4L, null, 9L)).thenReturn(Optional.of(scope));
        when(faults.candidates(scope, 4L, false)).thenReturn(List.of(old));
        when(faults.inScope(11L, scope)).thenReturn(old);
        when(events.existsByEventKey(anyString())).thenAnswer(call -> committed.contains(call.getArgument(0)));
        when(events.referenceIdsInWindow(eq(9L), any(), any(), any())).thenReturn(List.of(11L));
        doAnswer(call -> { actions.add(call.getArgument(3)); committed.add(call.getArgument(5)); return null; })
            .when(history).record(any(), eq(7L), nullable(Long.class), anyString(), anyString(), nullable(String.class));
        when(memories.saveAndFlush(any())).thenAnswer(call -> { FaultMemory m = call.getArgument(0); if (m.getId() == null) m.setId(22L); return m; });
        report = new AgentEvent.Report("medium", "空挂载覆盖默认配置", "容器配置目录为空", "", "curl -fsS localhost/health", false, List.of(), "");
        report.setReportId(30L); ReflectionTestUtils.setField(report, "verifyExpected", "返回 HTTP 200 和 healthy");
        when(sessionEvents.reviewEvidence(9L, 0L, 30L)).thenReturn(List.of(
            event(21, "ToolCall", "{\"callId\":\"a\",\"readOnly\":true,\"command\":\"curl -fsS localhost/health\"}"),
            event(22, "ToolResult", "{\"callId\":\"a\",\"ok\":true,\"exitCode\":0,\"stdout\":\"HTTP 200 healthy\"}")));
    }

    @Test void paraphrasedSymptomRevisesTheSameExperienceAndRetryIsIdempotent() {
        when(llm.chat(anyList())).thenReturn(answer(11, "MATCHED", true, 22));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        assertEquals(2, old.getRevision());
        assertEquals(1, old.getSuccessCount());
        assertEquals(1, old.getEnabled());
        verify(memories, times(1)).saveAndFlush(same(old));
        verify(history).baseline(old, 7L);
        assertEquals(List.of("REVISED", "MATCHED"), actions);
        verify(llm, times(1)).chat(anyList());
    }

    @Test void sameSymptomWithDifferentRootCauseCreatesAnotherCaseAndRecordsExclusion() {
        when(llm.chat(anyList())).thenReturn(answer(-1, "EXCLUDED", false, 22));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        var saved = org.mockito.ArgumentCaptor.forClass(FaultMemory.class);
        verify(memories).saveAndFlush(saved.capture());
        assertNotSame(old, saved.getValue());
        assertEquals(0, saved.getValue().getEnabled());
        assertEquals(1, old.getEnabled());
        assertEquals(0, old.getSuccessCount());
        assertEquals(List.of("CREATED", "EXCLUDED"), actions);
    }

    @Test void inventedEvidenceCannotEnableOrRewriteAnExperience() {
        when(llm.chat(anyList())).thenReturn(answer(11, "MATCHED", true, 999));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        verifyNoInteractions(memories);
        assertEquals(1, old.getRevision());
        assertTrue(actions.contains("UNDETERMINED"));
    }

    @Test void newHistoryUsesTheManagedInstanceReturnedByJpa() {
        var managed = new FaultMemory();
        managed.setId(348L);
        doReturn(managed).when(memories).saveAndFlush(any());
        when(llm.chat(anyList())).thenReturn(answer(-1, "UNDETERMINED", false, 22L));
        service.review("qa",4L,9L,"磁盘异常",report,30L);
        verify(history).record(same(managed),eq(7L),eq(9L),eq("CREATED"),anyString(),anyString());
    }

    @Test void unstructuredFailureCanProduceOnlyAPendingCaseWithRealEvidence() {
        var boundary = event(18, "MemoryReviewStarted", "{}");
        when(sessionEvents.findFirstBySessionIdAndEventTypeInAndIdLessThanOrderByIdDesc(eq(9L),anyList(),eq(30L)))
            .thenReturn(Optional.of(boundary));
        when(sessionEvents.reviewEvidence(9L,18L,30L)).thenReturn(List.of(
            event(21,"ToolCall","{\"callId\":\"attempt\",\"readOnly\":false,\"command\":\"virsh start qa\"}"),
            event(22,"ToolResult","{\"callId\":\"attempt\",\"ok\":false,\"exitCode\":1,\"stderr\":\"network 'qa-lan' is not active\"}")));
        when(llm.chat(anyList())).thenReturn(answer(-1,"UNDETERMINED",true,22));
        service.review("qa",4L,9L,"开机失败",null,30L);
        verify(memories).saveAndFlush(argThat(m -> m.getVerified()==0 && m.getEnabled()==0));
    }

    private void longTurn(Set<Integer> verificationCalls) {
        var rows = new ArrayList<SessionEvent>();
        for (int i = 1; i <= 10; i++) {
            String key = "call-" + i;
            String command = verificationCalls.contains(i) ? report.getVerify() : "df -h";
            rows.add(event(2L * i - 1, "ToolCall", mapper.writeValueAsString(Map.of("callId", key, "readOnly", true, "command", command))));
            rows.add(event(2L * i, "ToolResult", mapper.writeValueAsString(Map.of("callId", key, "ok", true, "exitCode", 0, "stdout", "marker-" + i))));
        }
        when(sessionEvents.reviewEvidence(9L, 0L, 30L)).thenReturn(rows);
    }

    @Test void newestVerificationAndEarlyVerificationReachTheModelWithinEightItems() {
        longTurn(Set.of(1, 10));
        when(llm.chat(anyList())).thenAnswer(call -> {
            List<LlmClient.ChatMessage> messages = call.getArgument(0);
            var shown = new ArrayList<Long>();
            mapper.readTree(messages.getLast().getContent()).path("observations").forEach(n -> shown.add(n.path("id").asLong()));
            assertEquals(List.of(2L, 8L, 10L, 12L, 14L, 16L, 18L, 20L), shown);
            return answer(11, "MATCHED", true, 20L);
        });
        service.review("qa", 4L, 9L, "现场检查", report, report.getReportId());
        verify(memories).saveAndFlush(old);
        assertEquals(1, old.getVerified());
    }

    @Test void authenticVerificationOmittedFromThePromptCannotBeCited() {
        longTurn(Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        when(llm.chat(anyList())).thenAnswer(call -> {
            List<LlmClient.ChatMessage> messages = call.getArgument(0);
            var shown = mapper.readTree(messages.getLast().getContent()).path("observations");
            assertEquals(8, shown.size());
            assertEquals(6L, shown.get(0).path("id").asLong());
            return answer(11, "MATCHED", true, 2L);
        });
        service.review("qa", 4L, 9L, "现场检查", report, report.getReportId());
        verifyNoInteractions(memories);
        assertTrue(actions.contains("UNDETERMINED"));
    }

    @Test void manuallyDisabledCaseStaysDisabled() {
        old.setEnabled(0);
        when(llm.chat(anyList())).thenReturn(answer(11, "MATCHED", true, 22));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        assertEquals(0, old.getEnabled());
        verifyNoInteractions(memories);
    }

    @Test void missingBusinessExpectationKeepsNewExperiencePending() {
        ReflectionTestUtils.setField(report, "verifyExpected", "");
        when(llm.chat(anyList())).thenReturn(answer(-1, "UNDETERMINED", true, 22));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        verify(memories).saveAndFlush(argThat(m -> m.getEnabled() == 0 && m.getVerified() == 0));
    }

    @Test void permissionRevokedDuringReviewPreventsWrites() {
        when(scopes.forAgent("qa", 4L, null, 9L)).thenReturn(Optional.of(scope), Optional.empty());
        when(llm.chat(anyList())).thenReturn(answer(11, "MATCHED", true, 22));
        service.review("qa", 4L, 9L, "nginx 站点不通", report, report.getReportId());
        verifyNoInteractions(memories);
        assertTrue(actions.isEmpty());
    }

    private String answer(long related, String outcome, boolean confirmed, long evidenceId) {
        return mapper.writeValueAsString(Map.of(
            "learn", true, "symptom", "nginx 站点不通", "rootCause", related > 0 ? "空挂载覆盖默认配置" : "服务未监听",
            "applicability", "Docker Nginx", "steps", "先检查挂载，再核对监听", "evidence", "已核对配置目录及站点响应",
            "evidenceIds", List.of(evidenceId), "confirmed", confirmed, "relatedId", related,
            "references", List.of(Map.of("id", 11, "outcome", outcome, "reason", "本轮现场已核对"))));
    }

    private SessionEvent event(long id, String type, String payload) {
        var event = new SessionEvent(); ReflectionTestUtils.setField(event, "id", id);
        event.setSessionId(9L); event.setEventType(type); event.setPayload(payload); return event;
    }
}
