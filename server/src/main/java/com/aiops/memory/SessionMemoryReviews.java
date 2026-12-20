package com.aiops.memory;

import com.aiops.agent.AgentEvent;
import com.aiops.agent.SessionEvent;
import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 复盘边界和回执与对应会话同寿命。没有生成经验的轮次也能解释原因。 */
@Service
public class SessionMemoryReviews {
    private static final Logger log = LoggerFactory.getLogger(SessionMemoryReviews.class);
    private final SessionRepositories.SessionEventRepo events;
    private final SessionRepositories.SessionRepo sessions;
    private final MemoryLearningService learning;
    private final MemoryScopeService scopes;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final TaskExecutor executor;
    private final Set<Long> active = ConcurrentHashMap.newKeySet();

    public SessionMemoryReviews(SessionRepositories.SessionEventRepo events, SessionRepositories.SessionRepo sessions,
            MemoryLearningService learning, MemoryScopeService scopes, TransactionTemplate tx, ObjectMapper mapper,
            @Qualifier("scheduledWorkExecutor") TaskExecutor executor) {
        this.events=events; this.sessions=sessions; this.learning=learning; this.scopes=scopes;
        this.tx=tx; this.mapper=mapper; this.executor=executor;
    }

    public void submit(String owner, Long host, Long session, String question, AgentEvent.Report report) {
        var scope = scopes.forAgent(owner, host, null, session).orElse(null);
        if (scope == null) return;
        Long id;
        if (report == null) {
            var end = new SessionEvent();
            end.setSessionId(session); end.setEventType("MemoryReviewEnd"); end.setPayload("{}");
            id = events.saveAndFlush(end).getId();
        } else {
            id = report.getReportId();
            if (id == null) return;
        }
        enqueue(owner, host, session, question, report, id, scope);
    }

    private void enqueue(String owner, Long host, Long session, String question, AgentEvent.Report report,
                         long id, MemoryScopeService.Scope scope) {
        if (!active.add(id)) return;
        try {
            mark(id, scope, host, "PENDING");
            executor.execute(() -> {
                try {
                    if (!scopes.forAgent(owner, host, null, session).filter(scope::equals).isPresent()) return;
                    mark(id, scope, host, learning.review(owner, host, session, question, report, id));
                } catch (RuntimeException ex) {
                    mark(id, scope, host, "FAILED");
                    log.warn("会话 {} 的记忆复盘失败：{}", session, ex.getClass().getSimpleName());
                } finally { active.remove(id); }
            });
        } catch (RuntimeException ex) {
            active.remove(id); mark(id, scope, host, "FAILED");
            log.warn("会话 {} 的复盘未排入队列：{}", session, ex.getClass().getSimpleName());
        }
    }

    private void mark(long id, MemoryScopeService.Scope scope, Long host, String status) {
        tx.executeWithoutResult(ignored -> events.findById(id).ifPresent(row -> {
            ObjectNode payload = (ObjectNode) mapper.readTree(row.getPayload());
            var outcome = mapper.createObjectNode().put("status",status).put("user",scope.userId().longValue())
                .put("at",Instant.now().toEpochMilli());
            if (host != null) outcome.put("host",host.longValue());
            if (scope.teamId() != null) outcome.put("team",scope.teamId().longValue());
            payload.set("memoryReview",outcome); row.setPayload(mapper.writeValueAsString(payload));
        }));
    }

    public record View(long id, long sessionId, String title, Instant at, String status, boolean retryable) {}
    public List<View> recent(String owner, MemoryScopeService.Scope scope) {
        List<View> views = new ArrayList<>();
        var rows = events.memoryReviews(owner, PageRequest.of(0,60));
        var byId = new java.util.HashMap<Long,com.aiops.agent.AgentSession>();
        sessions.findAllById(rows.stream().map(SessionEvent::getSessionId).distinct().toList()).forEach(s -> byId.put(s.getId(),s));
        for (var row : rows) {
            var session = byId.get(row.getSessionId());
            JsonNode review = mapper.readTree(row.getPayload()).path("memoryReview");
            if (session == null || !belongs(review,scope)) continue;
            String status = review.path("status").asText();
            boolean retryable = "FAILED".equals(status) || ("PENDING".equals(status) && !active.contains(row.getId())
                && review.path("at").asLong() < Instant.now().minus(Duration.ofMinutes(5)).toEpochMilli());
            views.add(new View(row.getId(),row.getSessionId(), session.getTitle(),row.getCreatedAt(),
                retryable && "PENDING".equals(status) ? "INTERRUPTED" : status,retryable));
        }
        return views;
    }

    private boolean belongs(JsonNode review, MemoryScopeService.Scope scope) {
        return review.path("user").asLong(-1)==scope.userId()
            && Objects.equals(review.hasNonNull("team") ? Long.valueOf(review.path("team").asLong()) : null,scope.teamId());
    }

    public void retry(String owner, MemoryScopeService.Scope scope, long id) {
        var row = events.findById(id).filter(e -> Set.of("Report","MemoryReviewEnd").contains(e.getEventType()))
            .orElseThrow(() -> new BizException(404,"复盘记录不存在"));
        var session = sessions.findById(row.getSessionId()).filter(s -> owner.equals(s.getCreatedBy()))
            .orElseThrow(() -> new BizException(404,"复盘记录不存在"));
        var data = mapper.readTree(row.getPayload());
        var state = data.path("memoryReview");
        Long host = state.hasNonNull("host") ? state.path("host").asLong() : null;
        if (!belongs(state,scope) || scopes.forAgent(owner,host,null,session.getId()).filter(scope::equals).isEmpty())
            throw new BizException(403,"复盘范围已变更");
        if (!"FAILED".equals(state.path("status").asText()) && !("PENDING".equals(state.path("status").asText())
                && !active.contains(id) && state.path("at").asLong() < Instant.now().minus(Duration.ofMinutes(5)).toEpochMilli()))
            throw new BizException(409,"当前复盘无需重试");
        enqueue(owner,host,session.getId(),session.getTitle(),storedReport(row,data),id,scope);
    }

    private AgentEvent.Report storedReport(SessionEvent row, JsonNode data) {
        if (!"Report".equals(row.getEventType())) return null;
        var report = new AgentEvent.Report(data.path("severity").asText(""),data.path("rootCause").asText(""),
            data.path("evidence").asText(""),"",data.path("verify").asText(""),false,List.of(),"");
        // 历史补复盘不重新断言当时的验收预期，只恢复待验证经验。
        report.setReportId(row.getId()); return report;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverReports() {
        for (var row : events.unreviewedReports(Instant.now().minus(Duration.ofDays(30)), PageRequest.of(0,20))) {
            try {
                var s = sessions.findById(row.getSessionId()).orElse(null);
                if (s == null) continue;
                var data = mapper.readTree(row.getPayload());
                Long host = data.hasNonNull("hostId") ? Long.valueOf(data.path("hostId").asLong()) : s.getHostId();
                scopes.forAgent(s.getCreatedBy(),host,null,s.getId()).ifPresent(scope ->
                    enqueue(s.getCreatedBy(),host,s.getId(),s.getTitle(),storedReport(row,data),row.getId(),scope));
            } catch (RuntimeException ex) { log.warn("历史复盘 {} 暂不可用：{}",row.getId(),ex.getClass().getSimpleName()); }
        }
    }
}
