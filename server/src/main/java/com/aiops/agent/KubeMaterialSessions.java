package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.k8s.KubeEvidenceService;
import com.aiops.k8s.KubeEvidenceService.CaseView;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Resolves only the evidence the case owner can still read, including on replay. */
@Service
public class KubeMaterialSessions {
    private final KubeEvidenceService cases;
    private final SessionEventService events;
    private final UserRepositories.UserRepo users;
    private final ObjectMapper json;

    public KubeMaterialSessions(KubeEvidenceService cases, SessionEventService events,
                                UserRepositories.UserRepo users, ObjectMapper json) {
        this.cases = cases;
        this.events = events;
        this.users = users;
        this.json = json;
    }

    public SysUser actor(String username) {
        return users.findByUsername(username).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(401, "当前账号不可用"));
    }

    public CaseView resolve(AgentEvent.MaterialSource source, SysUser actor) {
        if (source.clusterId() == null || source.clusterId() < 1 || source.caseId() == null || source.caseId() < 1)
            throw new BizException(400, "请选择集群排查记录");
        CaseView current = cases.forDiagnosis(source.clusterId(), source.caseId(), actor);
        if (!Objects.equals(current.uid(), source.uid()) || !Objects.equals(current.namespace(), source.namespace())
                || !Objects.equals(current.name(), source.name())) throw new BizException(409, "排查对象已变更，请重新选择");
        if (current.entries().isEmpty()) throw new BizException(409, "暂无可读取的排查证据");
        return current;
    }

    public static AgentEvent.MaterialSource source(CaseView c) {
        return new AgentEvent.MaterialSource("k8s", null, null, null, null, null,
            c.clusterId(), c.id(), c.namespace(), c.name(), c.uid());
    }

    public void bind(CaseView c, SysUser actor, Long id) {
        cases.bindSession(c.clusterId(), c.id(), actor, id, c.sessionId());
    }

    private List<Long> verifyScope(Long sessionId, Long boundSession, List<Long> visible) {
        var previous = events.kubeEvidenceScope(sessionId);
        if (!sessionId.equals(boundSession) || visible.isEmpty() || !visible.containsAll(previous))
            throw new BizException(409, "本会话使用的证据已移除或权限已变更，请从排查记录使用当前可见证据重新开始。");
        return previous;
    }

    public boolean requireVisible(Long sessionId, String username) {
        var source = events.materialSource(sessionId);
        if (source == null || !"k8s".equals(source.kind())) return false;
        var current = cases.access(source.clusterId(), source.caseId(), actor(username));
        if (!Objects.equals(current.uid(), source.uid()) || !Objects.equals(current.namespace(), source.namespace())
                || !Objects.equals(current.name(), source.name())) throw new BizException(409, "排查对象已变更，请重新选择");
        verifyScope(sessionId, current.sessionId(), current.evidenceIds());
        return true;
    }

    public boolean canRead(Long sessionId, String username) {
        try { requireVisible(sessionId, username); return true; }
        catch (BizException e) {
            if (e.getCode() == 403 || e.getCode() == 404 || e.getCode() == 409) return false;
            throw e;
        }
    }

    /** Check the owner's current bindings before counting or paginating audit search results. */
    public org.springframework.data.jpa.domain.Specification<AgentSession> auditScope(SysUser viewer) {
        List<Long> allowed = cases.boundSessions(viewer).stream()
            .filter(id -> canRead(id, viewer.getUsername())).toList();
        return (session, query, cb) -> {
            var restricted = query.subquery(Long.class);
            var event = restricted.from(SessionEvent.class);
            // KubeEvidenceScope is persisted at creation; MaterialSource covers earlier unopened cases.
            restricted.select(event.get("id")).where(cb.equal(event.get("sessionId"), session.get("id")),
                cb.or(cb.equal(event.get("eventType"), "KubeEvidenceScope"),
                    cb.and(cb.equal(event.get("eventType"), "MaterialSource"),
                        cb.like(event.get("payload"), "%\"kind\":\"k8s\"%"))));
            var unrestricted = cb.not(cb.exists(restricted));
            return allowed.isEmpty() ? unrestricted : cb.or(unrestricted, session.get("id").in(allowed));
        };
    }

    public String modelEvidence(Long sessionId, String username) {
        var source = events.materialSource(sessionId);
        if (source == null || !"k8s".equals(source.kind())) return null;
        CaseView c = resolve(source, actor(username));
        var visible = c.entries().stream().map(KubeEvidenceService.Entry::id).toList();
        var previous = verifyScope(sessionId, c.sessionId(), visible);
        if (!previous.equals(visible)) events.capture(sessionId, new AgentEvent.KubeEvidenceScope(visible));
        int limit = Math.min(3000, 20000 / c.entries().size());
        var evidence = c.entries().stream().map(e -> {
            String text = e.text();
            if (text.length() > limit) text = text.substring(0, limit) + "…（节选）";
            return Map.of("编号", e.id(), "类型", e.kind(), "来源", e.source(), "采样时间", e.sampledAt().toString(), "内容", text);
        }).toList();
        return json.writeValueAsString(Map.of("集群编号", c.clusterId(), "命名空间", c.namespace(), "工作负载", c.name(),
            "对象UID", c.uid(), "故障开始时间", c.windowStart().toString(), "证据", evidence));
    }
}
