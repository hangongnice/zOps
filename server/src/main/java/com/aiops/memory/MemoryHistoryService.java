package com.aiops.memory;

import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class MemoryHistoryService {
    private final MemoryRepositories.MemoryEventRepo events;
    private final SessionRepositories.SessionRepo sessions;
    private final UserRepositories.UserRepo users;
    private final ObjectMapper mapper;

    public MemoryHistoryService(MemoryRepositories.MemoryEventRepo events, SessionRepositories.SessionRepo sessions,
                                UserRepositories.UserRepo users, ObjectMapper mapper) {
        this.events = events; this.sessions = sessions; this.users = users; this.mapper = mapper;
    }

    public static String clean(String value, int limit) {
        String text = com.aiops.audit.AuditQueryService.sanitize(value == null ? "" : value).trim();
        return text.substring(0, Math.min(limit, text.length()));
    }

    public void record(FaultMemory memory, Long actor, Long sessionId, String action, String note, String key) {
        MemoryEvent event = new MemoryEvent();
        event.memoryId = memory.getId(); event.userId = actor; event.teamId = memory.getTeamId();
        event.sessionId = sessionId; event.action = action; event.note = clean(note, 1000);
        event.revision = memory.getRevision();
        event.snapshot = mapper.writeValueAsString(Map.of(
            "symptom", clean(memory.getSymptom(), 2000), "rootCause", clean(memory.getRootCause(), 4000),
            "applicability", clean(memory.getApplicability(), 2000), "procedure", clean(memory.getProcedure(), 4000),
            "evidence", clean(memory.getEvidence(), 4000), "verifyCommand", clean(memory.getVerifyCommand(), 2000),
            "fixCommand", clean(memory.getFixCommand(), 2000), "enabled", memory.getEnabled(), "verified", memory.getVerified()));
        event.eventKey = key == null ? UUID.randomUUID().toString() : key;
        events.saveAndFlush(event);
    }

    public void baseline(FaultMemory memory, Long actor) {
        if (events.findByMemoryIdOrderByIdDesc(memory.getId(), PageRequest.of(0, 1)).isEmpty())
            record(memory, actor, memory.getSourceSessionId(), "BASELINE", "修改前的经验", null);
    }

    public record View(Long id, Long memoryId, Long sessionId, boolean sourceAccessible, Integer revision,
                       String action, String note, JsonNode snapshot, Instant createdAt) {}

    public List<View> list(MemoryScopeService.Scope scope, Long memoryId) {
        List<MemoryEvent> rows = memoryId == null
            ? (scope.shared() ? events.findByTeamIdOrderByIdDesc(scope.teamId(), PageRequest.of(0, 100))
                : events.findByUserIdAndTeamIdIsNullOrderByIdDesc(scope.userId(), PageRequest.of(0, 100)))
            : events.findByMemoryIdOrderByIdDesc(memoryId, PageRequest.of(0, 100));
        String username = users.findById(scope.userId()).map(com.aiops.user.SysUser::getUsername).orElse("");
        var sessionIds = rows.stream().map(row -> row.sessionId).filter(Objects::nonNull).distinct().toList();
        var accessible = sessions.findAllById(sessionIds).stream().filter(s -> username.equals(s.getCreatedBy()))
            .map(com.aiops.agent.AgentSession::getId).collect(java.util.stream.Collectors.toSet());
        return rows.stream().filter(row -> scope.shared() ? Objects.equals(row.teamId, scope.teamId())
                : row.teamId == null && Objects.equals(row.userId, scope.userId()))
            .map(row -> new View(row.id, row.memoryId, row.sessionId,
                accessible.contains(row.sessionId),
                row.revision, row.action, row.note, mapper.readTree(row.snapshot), row.createdAt)).toList();
    }

    public void remove(Long memoryId) { events.deleteByMemoryId(memoryId); }
}
