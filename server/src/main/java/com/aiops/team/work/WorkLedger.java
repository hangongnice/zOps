package com.aiops.team.work;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.team.TeamApproval;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class WorkLedger {
    private final WorkRepositories.Changes changes;
    private final WorkRepositories.Events events;

    private final WorkRepositories.Proposals proposals;
    private final com.aiops.repo.HostRepositories.HostRepo hosts;

    public WorkLedger(WorkRepositories.Changes changes, WorkRepositories.Events events, WorkRepositories.Proposals proposals,
                      com.aiops.repo.HostRepositories.HostRepo hosts) {
        this.proposals = proposals;
        this.hosts = hosts;
        this.changes = changes;
        this.events = events;
    }

    static String clean(String input, int max) {
        String value = input == null ? "" : AuditQueryService.sanitize(input.strip());
        if (value == null || value.isBlank() || value.length() > max)
            throw new BizException(400, "请填写 1 至 " + max + " 个字符");
        return value;
    }

    WorkChange create(long team, long host, String name, Long alert, String title, SysUser actor) {
        WorkChange change = new WorkChange();
        change.teamId = team;
        change.hostId = host;
        change.hostName = name;
        change.alertId = alert;
        change.title = clean(title, 180);
        change.revision = 0L;
        change.state = "OPEN";
        change.createdAt = change.updatedAt = Instant.now();
        change.ownerId = actor.getId();
        change.ownerName = actor.getUsername();
        return changes.save(change);
    }

    // Writers hold the active team's database lock. Every change invalidates older action forms.
    void append(WorkChange change, String kind, SysUser actor, String note, Long ref) {
        change.updatedAt = Instant.now();
        change.revision++;
        WorkEvent event = new WorkEvent();
        event.changeId = change.id;
        event.actorId = actor.getId();
        event.actorName = actor.getUsername();
        event.createdAt = change.updatedAt;
        event.kind = kind;
        event.note = note == null ? null : clean(note, 1200);
        event.refId = ref;
        events.save(event);
    }

    WorkChange require(long team, long change) {
        return changes.findById(change).filter(c -> c.teamId == team)
            .orElseThrow(() -> new BizException(404, "找不到本组变更单"));
    }

    void assign(WorkChange change, SysUser target, SysUser actor, String reason) {
        String from = Objects.toString(change.ownerName, "待认领");
        change.ownerId = target == null ? null : target.getId();
        change.ownerName = target == null ? null : target.getUsername();
        append(change, target == null ? "RELEASE" : "ASSIGN", actor,
            from + " → " + Objects.toString(change.ownerName, "待认领") + " · " + reason, null);
    }

    public void checkResolution(Long alertId, Long teamId, SysUser actor, boolean leader) {
        if (teamId==null || leader) return;
        changes.findByAlertId(alertId).filter(c -> teamId.equals(c.teamId) && "OPEN".equals(c.state))
            .filter(c -> !actor.getId().equals(c.ownerId)).ifPresent(c -> {
                throw new BizException(409,"请由当前负责人或组长标记恢复，未分配时请先认领");
            });
    }

    public void beforeDissolve(long team) {
        if (changes.existsByTeamIdAndState(team,"OPEN") || proposals.existsByTeamIdAndState(team,"PENDING"))
            throw new BizException(409,"仍有未完成变更或待审知识，请先在团队总览处理");
    }

    public void beforeMove(Long team,Long host) {
        if (team==null) return;
        if (changes.existsByTeamIdAndHostIdAndState(team,host,"OPEN"))
            throw new BizException(409,"请先在原团队完成该主机的变更");
        var ids = changes.findByTeamIdAndHostId(team,host).stream().map(c -> c.id).toList();
        if (!ids.isEmpty() && proposals.existsByTeamIdAndChangeIdInAndState(team,ids,"PENDING"))
            throw new BizException(409,"请先处理原团队关联的待审知识");
    }

    public void onDeparture(long teamId, long departing, SysUser successor, SysUser actor) {
        for (var c : changes.findByTeamIdAndOwnerIdAndState(teamId, departing, "OPEN"))
            assign(c, hosts.findById(c.hostId).filter(h -> Objects.equals(h.getTeamId(),teamId)).isPresent()
                    ? successor : null, actor, "原负责人已退出或不再有操作权限");
    }

    // In the same transaction as approval creation. Do not copy the command or reason into the shared feed.
    public void onSubmission(TeamApproval approval, Long changeId, SysUser actor, boolean leader) {
        WorkChange change = changeId == null
            ? create(approval.getTeamId(), approval.getHostId(), approval.getHostName(), null,
                "主机变更 · " + approval.getHostName(), actor)
            : require(approval.getTeamId(), changeId);
        if (!change.hostId.equals(approval.getHostId()) || !"OPEN".equals(change.state))
            throw new BizException(409, "请选择同一主机的进行中变更单");
        if (changeId != null && !leader && !Objects.equals(change.ownerId, actor.getId()))
            throw new BizException(403,"请先认领变更，只有负责人或组长能关联审批");
        append(change, "APPROVAL", actor, null, approval.getId());
    }

    @Transactional
    public void onAudit(TeamApproval approval, CommandAudit result) {
        if (result == null || result.getId() == null || !Objects.equals(result.getHostId(), approval.getHostId())
                || !Objects.equals(result.getTeamId(), approval.getTeamId())) return;
        events.findByKindAndRefId("APPROVAL", approval.getId()).ifPresent(event -> {
            if (event.auditId == null) event.auditId = result.getId();
        });
    }

    @Transactional(readOnly=true)
    public void decorate(List<Map<String,Object>> rows) {
        if (rows.isEmpty()) return;
        var byId = new HashMap<Long,Map<String,Object>>();
        for (var row : rows) byId.put((Long)row.get("id"), row);
        for (var event : events.findByKindAndRefIdIn("APPROVAL", byId.keySet())) {
            var row = byId.get(event.refId);
            row.put("changeId", event.changeId);
            row.put("auditId", event.auditId);
        }
    }
}
