package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SessionEventService {
    private static final Set<String> SAVED = Set.of("ToolCall", "ToolResult", "Report",
        "PanelPlan", "ExpertOpinion", "Executor", "Failed", "Cancelled", "MemoryUsed", "MemoryReferenced", "MemoryReviewStarted", "MaterialSource", "KubeEvidenceScope");
    private final SessionRepositories.SessionEventRepo repo;
    private final ObjectMapper mapper;
    public SessionEventService(SessionRepositories.SessionEventRepo repo, ObjectMapper mapper) {
        this.repo = repo; this.mapper = mapper;
    }
    public void capture(Long sessionId, AgentEvent event) {
        String type = event.getClass().getSimpleName();
        if (!SAVED.contains(type)) return;
        SessionEvent row = new SessionEvent();
        row.setSessionId(sessionId); row.setEventType(type);
        ObjectNode payload = (ObjectNode) mapper.valueToTree(event);
        if ("ToolResult".equals(type)) {
            for (String key : List.of("stdout", "stderr", "errorMessage")) {
                if (payload.hasNonNull(key)) payload.put(key,
                    com.aiops.audit.AuditQueryService.sanitize(payload.path(key).asText()));
            }
        }
        row.setPayload(mapper.writeValueAsString(payload));
        row = repo.saveAndFlush(row);
        // SSE 序号与数据库行号各自递增，补发时用行号核对已读的 REST 事件。
        if (event instanceof AgentEvent.ToolCall call) call.setStoredEventId(row.getId());
        if (event instanceof AgentEvent.ToolResult result) result.setStoredEventId(row.getId());
        if (event instanceof AgentEvent.Report report) report.setReportId(row.getId());
    }
    public boolean isScriptDraft(Long sessionId) {
        return repo.findFirstBySessionIdAndEventTypeOrderByIdAsc(sessionId, "MaterialSource")
            .map(event -> "script".equals(mapper.readTree(event.getPayload()).path("kind").asText("")))
            .orElse(false);
    }
    public AgentEvent.MaterialSource materialSource(Long sessionId) {
        return repo.findFirstBySessionIdAndEventTypeOrderByIdAsc(sessionId, "MaterialSource")
            .map(row -> mapper.readValue(row.getPayload(), AgentEvent.MaterialSource.class)).orElse(null);
    }
    public List<Long> kubeEvidenceScope(Long sessionId) {
        return repo.findFirstBySessionIdAndEventTypeOrderByIdDesc(sessionId, "KubeEvidenceScope")
            .map(row -> mapper.readValue(row.getPayload(), AgentEvent.KubeEvidenceScope.class).evidenceIds())
            .orElse(List.of());
    }
    public List<Map<String, Object>> list(Long sessionId) {
        return repo.findBySessionIdOrderByIdAsc(sessionId).stream().map(row -> {
            ObjectNode data = (ObjectNode) mapper.readTree(row.getPayload());
            if ("Report".equals(row.getEventType())) data.put("reportId", row.getId());
            return Map.<String, Object>of("id", row.getId(), "type", row.getEventType(),
                "data", mapper.convertValue(data, Object.class));
        }).toList();
    }
    public ObjectNode report(Long sessionId, Long reportId) {
        SessionEvent event = repo.findById(reportId)
            .filter(e -> sessionId.equals(e.getSessionId()) && "Report".equals(e.getEventType()))
            .orElseThrow(() -> new BizException(404, "结论不存在或不属于当前会话"));
        return (ObjectNode) mapper.readTree(event.getPayload());
    }
}

