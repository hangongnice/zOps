package com.aiops.team.work;

import com.aiops.alert.OpsAlert;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.notice.NoticeService;
import com.aiops.repo.AlertRepositories.OpsAlertRepo;
import com.aiops.repo.HostRepositories.HostRepo;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly=true)
public class TeamWorkService {
    private final SystemConfigService config;
    private final NoticeService notices;
    private final TeamService teams;
    private final TeamMemberRepository members;
    private final UserRepo users;
    private final HostRepo hosts;
    private final OpsAlertRepo alerts;
    private final TeamApprovalRepository approvals;
    private final TeamHandoffRepository handoffs;
    private final WorkLedger ledger;
    private final WorkRepositories.Changes changes;
    private final WorkRepositories.Events events;

    public TeamWorkService(SystemConfigService config, TeamService teams, TeamMemberRepository members,
            UserRepo users, HostRepo hosts, OpsAlertRepo alerts, TeamApprovalRepository approvals,
            TeamHandoffRepository handoffs, WorkLedger ledger,
            WorkRepositories.Changes changes, WorkRepositories.Events events, NoticeService notices) {
        this.notices=notices;
        this.changes=changes; this.events=events;
        this.config=config; this.teams=teams; this.members=members; this.users=users;
        this.hosts=hosts; this.alerts=alerts; this.approvals=approvals; this.handoffs=handoffs; this.ledger=ledger;
    }

    TeamRole access(Long team, SysUser user, boolean writing) {
        if (config.personalMode()) throw new BizException(403, "此功能仅供团队使用");
        if (writing) teams.lockActiveTeam(team);
        TeamRole role = teams.getUserRoleInTeam(team,user.getId())
            .or(() -> writing ? java.util.Optional.empty() : teams.getArchivedRole(team,user.getId()))
            .orElseThrow(() -> new BizException(403,"当前账号不在这个团队"));
        if (writing && !role.canOperate()) throw new BizException(403,"只读成员不能变更团队工作");
        return role;
    }

    Host host(Long team, Long id, boolean lock) {
        if (id == null) throw new BizException(400,"请选择主机");
        return (lock ? hosts.lockById(id) : hosts.findById(id))
            .filter(h -> team.equals(h.getTeamId())).orElseThrow(() -> new BizException(403,"主机不属于当前团队"));
    }

    public record Card(Long id, String title, Long hostId, String hostName, Long alertId,
                       Long ownerId, String ownerName, String state, Long revision, Instant updatedAt) {}
    public record Incident(Long id, Long hostId, String hostName, String rule, String priority,
                           String status, Instant lastAt) {}
    public record Person(Long id, String username, String nickname) {}
    public record Board(TeamRole role, Long me, List<Person> people, List<Card> changes, List<Incident> alerts) {}
    private Card card(WorkChange c) {
        return new Card(c.id,c.title,c.hostId,c.hostName,c.alertId,c.ownerId,c.ownerName,c.state,c.revision,c.updatedAt);
    }

    public Board board(Long team, SysUser user) {
        var role = access(team,user,false);
        var ids = hosts.findByTeamIdInOrderByIdDesc(List.of(team)).stream()
            .map(Host::getId).collect(Collectors.toSet());
        var work = new ArrayList<>(changes.findByTeamIdAndStateOrderByUpdatedAtDesc(team,"OPEN"));
        work.addAll(changes.findTop100ByTeamIdAndStateOrderByUpdatedAtDesc(team,"CLOSED"));
        var cards = work.stream().filter(c -> "CLOSED".equals(c.state) || ids.contains(c.hostId)).map(this::card).toList();
        var incidents = alerts.findByScopeTeamIdAndAlertScopeAndStatusNotOrderByLastAtDesc(team,
                OpsAlert.SCOPE_TEAM,OpsAlert.STATUS_RESOLVED).stream()
            .filter(a -> ids.contains(a.getHostId()))
            .map(a -> new Incident(a.getId(),a.getHostId(),a.getHostName(),a.getRuleName(),a.getPriority(),
                a.getStatus(),a.getLastAt())).toList();
        var eligible = members.findByTeamId(team).stream().filter(m -> m.getRole().canOperate())
            .map(TeamMember::getUserId).toList();
        var people = users.findAllById(eligible).stream().filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .map(u -> new Person(u.getId(),u.getUsername(),u.getNickname())).toList();
        return new Board(role,user.getId(),people,cards,incidents);
    }

    public record Open(Long hostId, Long alertId, String title, String plan) {}
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Card open(Long team, Open input, SysUser user) {
        access(team,user,true);
        Host target = host(team,input.hostId(),true);
        if (input.alertId() != null) {
            var alert = alerts.lockById(input.alertId()).filter(a -> team.equals(a.getScopeTeamId())
                && OpsAlert.SCOPE_TEAM.equals(a.getAlertScope()) && target.getId().equals(a.getHostId()))
                .orElseThrow(() -> new BizException(403,"告警不属于该团队和主机"));
            if (OpsAlert.STATUS_RESOLVED.equals(alert.getStatus()))
                throw new BizException(409,"该告警已恢复，请刷新列表");
            if (changes.findByAlertId(alert.getId()).isPresent())
                throw new BizException(409,"该告警已有处理记录，请刷新查看负责人");
            var c = ledger.create(team,target.getId(),target.getName(),alert.getId(),
                alert.getRuleName()+" · "+alert.getHostName(),user);
            ledger.append(c,"CLAIM",user,"认领告警 #"+alert.getId(),null);
            return card(c);
        }
        String plan = WorkLedger.clean(input.plan(),1000);
        var c = ledger.create(team,target.getId(),target.getName(),null,input.title(),user);
        ledger.append(c,"OPEN",user,plan,null);
        return card(c);
    }

    public record Action(String kind, Long revision, Long targetId, String note) {}
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Card update(Long team, Long id, Action action, SysUser user) {
        var role = access(team,user,true);
        WorkChange c = ledger.require(team,id);
        host(team,c.hostId,true);
        if (!c.revision.equals(action.revision())) throw new BizException(409,"记录已更新，请刷新后重试");
        boolean isOwner = Objects.equals(c.ownerId,user.getId());
        boolean manage = role == TeamRole.ADMIN || isOwner;
        String kind = Objects.toString(action.kind(),"");
        if ("REOPEN".equals(kind)) {
            if (!manage || !"CLOSED".equals(c.state)) throw new BizException(403,"只有负责人或组长可重开已完成记录");
            c.state="OPEN";
            c.ownerId=user.getId(); c.ownerName=user.getUsername();
            ledger.append(c,kind,user,WorkLedger.clean(action.note(),1000),null);
            return card(c);
        }
        if (!"OPEN".equals(c.state)) throw new BizException(409,"该变更已完成");
        switch (kind) {
            case "CLAIM" -> {
                if (c.ownerId != null) throw new BizException(409,"已有负责人，请先交接");
                ledger.assign(c,user,user,"主动认领");
            }
            case "ASSIGN","RELEASE" -> {
                if (!manage) throw new BizException(403,"只有负责人或组长可交接");
                SysUser next=null;
                if ("ASSIGN".equals(kind)) {
                    Long recipient = action.targetId();
                    if (recipient == null || recipient.equals(c.ownerId) || !teams.canOperate(team,recipient))
                        throw new BizException(400,"请选择本组其他可操作成员");
                    next = users.findById(recipient).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                        .orElseThrow(() -> new BizException(400,"接手账号不可用"));
                } else if (c.ownerId == null) throw new BizException(409,"该变更尚未认领");
                ledger.assign(c,next,user,WorkLedger.clean(action.note(),800));
                if (next != null && !next.getId().equals(user.getId()))
                    notices.pushTeamText(next.getId(),team,"变更单已转交给你",
                        "请在团队总览的变更追踪中查看 CHG-"+c.id+"。","TEAM_WORK", "ASSIGNED", "CHANGE", c.id, user.getId());
            }
            case "NOTE" -> ledger.append(c,kind,user,WorkLedger.clean(action.note(),1000),null);
            case "HANDOFF" -> {
                if (!manage) throw new BizException(403,"只有负责人或组长可关联交接");
                if (action.targetId()==null) throw new BizException(400,"请选择交接单");
                var item = handoffs.findById(action.targetId()).filter(h -> team.equals(h.getTeamId())
                        && c.hostId.equals(h.getHostId()))
                    .orElseThrow(() -> new BizException(403,"只能关联本组同一主机的交接单"));
                if (events.findByKindAndRefId(kind,item.getId()).isPresent())
                    throw new BizException(409,"交接已关联其他记录或已添加");
                ledger.append(c,kind,user,null,item.getId());
            }
            case "CLOSE" -> {
                if (!manage) throw new BizException(403,"只有负责人或组长可完成变更");
                if (c.alertId != null && alerts.lockById(c.alertId)
                        .filter(a -> !OpsAlert.STATUS_RESOLVED.equals(a.getStatus())).isPresent())
                    throw new BizException(409,"关联告警未恢复，请先核实并在告警中心处理");
                for (var e : events.findByChangeIdOrderByIdAsc(c.id)) {
                    if ("APPROVAL".equals(e.kind) && approvals.findById(e.refId)
                            .map(a -> Set.of("PENDING","EXECUTING","UNKNOWN").contains(a.getStatus())).orElseThrow(() -> new BizException(409,"找不到关联审批 #" + e.refId + "，请联系组长核实原记录")))
                        throw new BizException(409,"仍有审批或执行未结束");
                    if ("HANDOFF".equals(e.kind) && handoffs.findById(e.refId)
                            .map(h -> Set.of("PENDING","ACCEPTED").contains(h.getStatus())).orElseThrow(() -> new BizException(409,"找不到关联交接 #" + e.refId + "，请联系组长核实原记录")))
                        throw new BizException(409,"请先完成关联的交接复核");
                }
                c.state="CLOSED";
                ledger.append(c,kind,user,WorkLedger.clean(action.note(),1000),null);
            }
            default -> throw new BizException(400,"操作类型无效");
        }
        return card(c);
    }

    public record Step(String kind, Instant at, String actor, String note, Long refId, Long auditId) {}
    public record Detail(Card change, List<Step> steps, String alertStatus) {}

    public Detail detail(Long team, Long id, SysUser user) {
        var role = access(team,user,false);
        WorkChange c = ledger.require(team,id);
        if (!"CLOSED".equals(c.state)) host(team,c.hostId,false);
        var entries = events.findByChangeIdOrderByIdAsc(c.id);
        var requests = approvals.findAllById(refs(entries,"APPROVAL")).stream()
            .filter(a -> team.equals(a.getTeamId()) && c.hostId.equals(a.getHostId()))
            .collect(Collectors.toMap(TeamApproval::getId,Function.identity()));
        var transfers = handoffs.findAllById(refs(entries,"HANDOFF")).stream()
            .filter(h -> team.equals(h.getTeamId()) && c.hostId.equals(h.getHostId()))
            .collect(Collectors.toMap(TeamHandoff::getId,Function.identity()));
        var steps = new ArrayList<Step>();
        for (var event : entries) {
            if ("APPROVAL".equals(event.kind)) {
                TeamApproval a = requests.get(event.refId);
                if (a == null) continue;
                if (role == TeamRole.OPERATOR && !user.getId().equals(a.getApplicantId())) {
                    steps.add(new Step(event.kind,event.createdAt,null,"其他成员的申请，详情仅按审批权限开放",null,null));
                    continue;
                }
                steps.add(new Step(event.kind,a.getCreatedAt(),a.getApplicantName(),a.getStatus(),a.getId(),null));
                if (a.getReviewedAt()!=null)
                    steps.add(new Step("REVIEW",a.getReviewedAt(),a.getReviewerName(),a.getStatus(),a.getId(),null));
                if (a.getExecutedAt()!=null || "UNKNOWN".equals(a.getStatus())) {
                    String result = "UNKNOWN".equals(a.getStatus()) ? "执行结果未知，需人工核实" :
                        a.getExitCode()==null ? "未取得退出码" : a.getExitCode()==0 && a.getExecError()==null ?
                            "执行成功" : "执行失败，退出码 "+a.getExitCode();
                    steps.add(new Step("EXECUTION", a.getExecutedAt()==null ? a.getUpdatedAt() : a.getExecutedAt(),
                        a.getReviewerName(),result,a.getId(),event.auditId));
                }
            } else if ("HANDOFF".equals(event.kind)) {
                var h = transfers.get(event.refId);
                if (h!=null) {
                    steps.add(new Step(event.kind,event.createdAt,event.actorName,
                        h.getSenderName()+" → "+h.getRecipientName(),h.getId(),null));
                    if (h.getAcceptedAt()!=null) steps.add(new Step("ACCEPTED",h.getAcceptedAt(),h.getRecipientName(),null,h.getId(),null));
                    if (h.getReviewedAt()!=null) steps.add(new Step("REVIEWED",h.getReviewedAt(),h.getRecipientName(),null,h.getId(),null));
                }
            } else steps.add(new Step(event.kind,event.createdAt,event.actorName,event.note,event.refId,null));
        }
        var alert = c.alertId==null ? null : alerts.findById(c.alertId)
            .filter(a -> team.equals(a.getScopeTeamId()) && c.hostId.equals(a.getHostId())).orElse(null);
        if (alert!=null && alert.getResolvedAt()!=null)
            steps.add(new Step("RESOLVED",alert.getResolvedAt(),null,"告警恢复",alert.getId(),null));
        steps.sort(Comparator.comparing(Step::at,Comparator.nullsLast(Comparator.naturalOrder())));
        return new Detail(card(c),steps,alert==null ? null : alert.getStatus());
    }

    private List<Long> refs(List<WorkEvent> events, String kind) {
        return events.stream().filter(e -> kind.equals(e.kind)).map(e -> e.refId).toList();
    }
}
