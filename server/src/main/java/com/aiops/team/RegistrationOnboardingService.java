package com.aiops.team;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.time.Instant;
import java.util.List;

@Service
public class RegistrationOnboardingService {
    private final TeamRepository teams;
    private final TeamMemberRepository members;
    private final TeamJoinRequestRepository requests;
    private final TeamService teamService;
    private final UserRepositories.UserRepo users;
    private final IdentityPolicy identity;
    public RegistrationOnboardingService(TeamRepository teams, TeamMemberRepository members,
        TeamJoinRequestRepository requests, TeamService teamService, UserRepositories.UserRepo users, IdentityPolicy identity) {
        this.teams = teams; this.members = members; this.requests = requests;
        this.teamService = teamService; this.users = users; this.identity = identity;
    }
    public record Choice(Long id, String name) { }
    public record State(boolean required, List<Choice> teams, String pendingTeam) { }
    public record RequestView(Long id, Long userId, String username, String nickname, Instant createdAt) { }

    private void requireTeamEdition(SysUser user) {
        if (user == null) throw new BizException(401, "请先登录");
        if (identity.personalMode()) throw new BizException(403, "入组申请仅团队版可用");
    }
    private List<TeamJoinRequest> activePending(Long userId) {
        return requests.findByUserIdAndStatusOrderByIdDesc(userId, "PENDING").stream()
            .filter(r -> teams.findById(r.teamId).filter(t -> t.getDissolvedAt() == null).isPresent()).toList();
    }
    public State state(SysUser user) {
        requireTeamEdition(user);
        if (!user.isTeamSelectionRequired() || identity.isPlatformAdmin(user) || !teams.findTeamsByUserId(user.getId()).isEmpty())
            return new State(false, List.of(), null);
        var pending = activePending(user.getId());
        if (!pending.isEmpty()) return new State(false, List.of(), teams.findById(pending.getFirst().teamId).map(Team::getName).orElse(null));
        return new State(true, teams.findByDissolvedAtIsNullOrderByIdAsc().stream().map(t -> new Choice(t.getId(), t.getName())).toList(), null);
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void apply(Long teamId, SysUser operator) {
        requireTeamEdition(operator);
        if (teamId == null) throw new BizException(400, "请选择组别");
        activeTeam(teamId);
        SysUser user = users.lockById(operator.getId()).orElseThrow(() -> new BizException(401, "账号不可用"));
        if (!user.isTeamSelectionRequired() || !teams.findTeamsByUserId(user.getId()).isEmpty())
            throw new BizException(409, "当前账号无需选择注册组别");
        if (!activePending(user.getId()).isEmpty()) throw new BizException(409, "已有待审核的入组申请");
        var request = new TeamJoinRequest(); request.teamId = teamId; request.userId = user.getId();
        requests.saveAndFlush(request);
    }
    public List<RequestView> pending(Long teamId, SysUser operator) {
        requireTeamEdition(operator);
        if (!teamService.isTeamAdmin(teamId, operator.getId())) throw new BizException(403, "只有本组组长可以审核入组申请");
        return requests.findByTeamIdAndStatusOrderByIdAsc(teamId, "PENDING").stream().map(r -> {
            var applicant = users.findById(r.userId).orElse(null);
            return new RequestView(r.id, r.userId, applicant == null ? "已删除账号" : applicant.getUsername(),
                applicant == null ? null : applicant.getNickname(), r.createdAt);
        }).toList();
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void review(Long teamId, Long requestId, boolean approve, SysUser operator) {
        requireTeamEdition(operator);
        activeTeam(teamId);
        if (!teamService.isTeamAdmin(teamId, operator.getId())) throw new BizException(403, "只有本组组长可以审核入组申请");
        var request = requests.lockByIdAndTeamId(requestId, teamId).orElseThrow(() -> new BizException(404, "入组申请不存在"));
        if (!"PENDING".equals(request.status)) throw new BizException(409, "这条申请已经处理");
        if (approve) {
            SysUser user = users.lockById(request.userId).orElseThrow(() -> new BizException(404, "申请账号不存在"));
            if (!Integer.valueOf(1).equals(user.getStatus())) throw new BizException(400, "申请账号已停用");
            if (!members.existsByTeamIdAndUserId(teamId, user.getId())) {
                var member = new TeamMember(); member.setTeamId(teamId); member.setUserId(user.getId());
                member.setRole(TeamRole.OPERATOR); member.setInvitedBy(operator.getId()); members.save(member);
            }
            if (user.getDefaultTeamId() == null) user.setDefaultTeamId(teamId);
            user.setTeamSelectionRequired(false); users.save(user);
        }
        request.status = approve ? "APPROVED" : "REJECTED";
        request.reviewedBy = operator.getId(); request.reviewedAt = Instant.now(); requests.save(request);
    }
    private Team activeTeam(Long id) {
        var team = teams.lockById(id).orElseThrow(() -> new BizException(404, "组别不存在"));
        if (team.getDissolvedAt() != null) throw new BizException(400, "组别已经解散");
        return team;
    }
}
