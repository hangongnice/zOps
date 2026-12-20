package com.aiops.team.work;

import com.aiops.common.BizException;
import com.aiops.memory.FaultMemoryService;
import com.aiops.memory.MemoryScopeService;
import com.aiops.notice.NoticeService;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
@Transactional(readOnly=true)
public class KnowledgeReviewService {
    private final TeamWorkService work;
    private final WorkLedger ledger;
    private final WorkRepositories.Proposals proposals;
    private final MemoryScopeService scopes;
    private final FaultMemoryService memories;
    private final TeamMemberRepository members;
    private final TeamService teams;
    private final NoticeService notices;

    public KnowledgeReviewService(TeamWorkService work, WorkLedger ledger, WorkRepositories.Proposals proposals,
            MemoryScopeService scopes, FaultMemoryService memories, TeamMemberRepository members,
            TeamService teams, NoticeService notices) {
        this.work=work; this.ledger=ledger; this.proposals=proposals; this.scopes=scopes;
        this.memories=memories; this.members=members; this.teams=teams; this.notices=notices;
    }

    public record Draft(Long changeId, Long previousId, String symptom, String rootCause, String verification) {}
    public record Decision(String action, String note) {}
    public record Proposal(Long id, Long changeId, Long previousId, int revision, Long authorId,
        String author, String symptom, String rootCause, String verification, String state,
        String reviewer, String reviewNote, Long memoryId, Instant createdAt, Instant reviewedAt) {}

    private Proposal view(KnowledgeProposal p) {
        return new Proposal(p.id,p.changeId,p.previousId,p.revision,p.authorId,p.authorName,p.symptom,
            p.rootCause,p.verification,p.state,p.reviewerName,p.reviewNote,p.memoryId,p.createdAt,p.reviewedAt);
    }

    public List<Proposal> list(Long team, SysUser user) {
        var role=work.access(team,user,false);
        if (!role.canOperate()) throw new BizException(403,"只读成员无法查看未发布的经验");
        var rows = role == TeamRole.ADMIN ? proposals.findByTeamIdOrderByIdDesc(team)
            : proposals.findByTeamIdAndAuthorIdOrderByIdDesc(team,user.getId());
        return rows.stream().map(this::view).toList();
    }

    private KnowledgeProposal require(Long team, Long id) {
        return proposals.findById(id).filter(p -> p.teamId.equals(team))
            .orElseThrow(() -> new BizException(404,"找不到本组投稿"));
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Proposal submit(Long team, Draft draft, SysUser user) {
        work.access(team,user,true);
        com.aiops.memory.MemoryContent.requireSafe(draft.symptom(),draft.rootCause(),draft.verification());
        KnowledgeProposal p = new KnowledgeProposal();
        p.teamId=team;
        p.changeId=draft.changeId();
        p.authorId=user.getId();
        p.authorName=user.getUsername();
        p.createdAt=Instant.now();
        p.state="PENDING";
        p.revision=1;
        p.symptom=WorkLedger.clean(draft.symptom(),2000);
        p.rootCause=WorkLedger.clean(draft.rootCause(),4000);
        p.verification=WorkLedger.clean(draft.verification(),1000);
        if (draft.previousId()!=null) {
            var previous=require(team,draft.previousId());
            if (!p.authorId.equals(previous.authorId)) throw new BizException(403,"只能修订自己的投稿");
            if (!"RETURNED".equals(previous.state) || proposals.existsByPreviousId(previous.id))
                throw new BizException(409,"仅退回的最新版本可以修订");
            if (!Objects.equals(previous.changeId,p.changeId)) throw new BizException(409,"不能更换原变更单");
            p.previousId=previous.id;
            p.revision=previous.revision+1;
        }
        if (p.changeId!=null) work.host(team,ledger.require(team,p.changeId).hostId,true);
        proposals.save(p);
        for (var m : members.findByTeamIdAndRole(team,TeamRole.ADMIN)) {
            if (!p.authorId.equals(m.getUserId()))
                notices.pushTeamText(m.getUserId(),team,"团队经验待审核",
                    "投稿 #"+p.id+" 已提交，请在团队总览的知识审核中查看。","TEAM_WORK", "SUBMITTED", "KNOWLEDGE", p.id, p.authorId);
        }
        return view(p);
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Proposal decide(Long team, Long id, Decision decision, SysUser user) {
        var role=work.access(team,user,true);
        var p=require(team,id);
        boolean withdraw="WITHDRAW".equals(decision.action());
        if (withdraw) {
            if (!p.authorId.equals(user.getId())) throw new BizException(403,"只能撤回自己的投稿");
        } else if (role!=TeamRole.ADMIN || p.authorId.equals(user.getId())) {
            throw new BizException(403,"需要本组其他组长审核");
        }
        if (!"PENDING".equals(p.state)) throw new BizException(409,"投稿已处理，请刷新");
        if (withdraw) {
            p.state="WITHDRAWN";
            p.reviewedAt=Instant.now();
            return view(p);
        }
        p.reviewNote=WorkLedger.clean(decision.note(),1000);
        p.reviewerId=user.getId();
        p.reviewerName=user.getUsername();
        p.reviewedAt=Instant.now();
        if ("RETURN".equals(decision.action())) {
            p.state="RETURNED";
        } else if ("PUBLISH".equals(decision.action())) {
            if (!teams.canOperate(team,p.authorId)) throw new BizException(409,"投稿人已离组或失去操作权限，请退回");
            var change=p.changeId==null ? null : ledger.require(team,p.changeId);
            if (change!=null) work.host(team,change.hostId,true);
            // Pending and returned drafts never enter recall, even as disabled fault records.
            var memory=memories.publishReviewed(scopes.requireManagement(user,team),p.symptom,p.rootCause,
                    null,null,p.verification,p.authorId,change==null ? null : change.hostId);
            p.memoryId=memory.getId();
            p.state="PUBLISHED";
            if (change!=null) ledger.append(change,"KNOWLEDGE",user,"审核通过并发布团队经验",p.memoryId);
        } else throw new BizException(400,"请选择通过或退回");
        if (teams.isTeamMember(team,p.authorId))
            notices.pushTeamText(p.authorId,team,"团队经验审核结果",
                "投稿 #"+id+("RETURNED".equals(p.state) ? " 已退回，请根据审核意见修订。" : " 已发布到团队知识库。"),"TEAM_WORK", "REVIEWED", "KNOWLEDGE", p.id, p.reviewerId);
        return view(p);
    }
}
