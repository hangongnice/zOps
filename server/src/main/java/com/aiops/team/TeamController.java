package com.aiops.team;

import org.springframework.transaction.annotation.Transactional;
import com.aiops.collaboration.ResourceType;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.notice.NoticeService;
import com.aiops.repo.HostRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 团队管理接口（企业版）。
 */
@RestController
@RequestMapping("/api/teams")
public class TeamController {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private com.aiops.audit.AuditQueryService businessAudit;

    private final TeamService teamService;
    private final TeamRepository teamRepo;
    private final TeamMemberRepository memberRepo;
    private final UserRepositories.UserRepo userRepo;
    private final NoticeService noticeService;
    private final HostRepositories.HostRepo hostRepo;

    public TeamController(TeamService teamService,
                         TeamRepository teamRepo,
                         TeamMemberRepository memberRepo,
                         UserRepositories.UserRepo userRepo,
                         NoticeService noticeService,
                         HostRepositories.HostRepo hostRepo) {
        this.teamService = teamService;
        this.teamRepo = teamRepo;
        this.memberRepo = memberRepo;
        this.userRepo = userRepo;
        this.noticeService = noticeService;
        this.hostRepo = hostRepo;
    }

    /**
     * 创建团队。
     */
    @PostMapping
    public ApiResponse<TeamView> createTeam(@Valid @RequestBody CreateTeamRequest req,
                                           HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        Team team = teamService.createTeam(req.name(), req.description(), user);
        if (businessAudit != null) businessAudit.business(null,team.getId(),user.getUsername(),"创建团队 #" + team.getId());
        return ApiResponse.ok(toView(team, TeamRole.ADMIN.name()));
    }

    /**
     * 获取我参与的所有团队。
     */
    @GetMapping("/my")
    public ApiResponse<List<TeamView>> getMyTeams(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        return ApiResponse.ok(joinedTeams(user.getId(), false));
    }

    private List<TeamView> joinedTeams(Long userId, boolean archived) {
        return teamRepo.memberships(userId, archived).stream()
            .map(m -> toView(m.getTeam(), m.getMemberRole().name())).toList();
    }

    @GetMapping("/archived")
    public ApiResponse<List<TeamView>> archivedTeams(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        return ApiResponse.ok(joinedTeams(user.getId(), true));
    }

    /**
     * 获取团队详情。
     */
    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public ApiResponse<TeamDetailView> getTeam(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);

        // 有效团队和当前成员资格在同一条查询中判定，平台管理员也必须是成员。
        if (user == null) throw new BizException(403, "无权查看该团队");
        var team = teamRepo.activeForMember(id, user.getId())
                .orElseThrow(() -> new BizException(403, "无权查看该团队"));
        var members = memberRepo.memberDetails(id).stream().map(row -> {
            var m = row.getMembership();
            return new TeamMemberView(m.getId(), m.getUserId(),
                row.getUsername() == null ? "未知用户" : row.getUsername(), row.getNickname(),
                m.getRole().name(), m.getJoinedAt());
        }).toList();
        return ApiResponse.ok(new TeamDetailView(team.getId(), team.getName(), team.getDescription(),
            team.getOwnerId(), members, team.getCreatedAt(), team.getUpdatedAt()));
    }

    /**
     * 可邀请的用户列表。
     *
     * <p>团队管理员邀请成员时需要按用户名挑选；这里只返回必要的展示字段，
     * 不暴露邮箱、角色等账号信息。
     */
    @GetMapping("/invitable-users")
    public ApiResponse<List<InvitableUserView>> invitableUsers(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        // 只有本团队管理员能看到可邀请名单；平台管理员身份不代替团队成员资格
        if (user == null || !teamService.isAdminOfAnyTeam(user.getId())) {
            throw new BizException(403, "只有团队管理员可以查看可邀请用户");
        }
        List<InvitableUserView> users = userRepo.findAllByOrderByIdAsc().stream()
            .filter(u -> Integer.valueOf(1).equals(u.getStatus()) && !u.getId().equals(user.getId()))
                .map(u -> new InvitableUserView(u.getId(), u.getUsername(), u.getNickname()))
                .collect(Collectors.toList());
        return ApiResponse.ok(users);
    }

    /**
     * 我的默认团队。
     */
    @GetMapping("/default")
    public ApiResponse<Map<String, Object>> defaultTeam(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        Long teamId = user.getDefaultTeamId();
        String teamName = teamId == null ? null
                : teamRepo.findById(teamId).map(Team::getName).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("teamId", teamId);
        m.put("teamName", teamName);
        return ApiResponse.ok(m);
    }

    /**
     * 设置默认团队；传 null 表示清除。
     */
    @PutMapping("/default")
    public ApiResponse<Void> setDefaultTeam(@RequestBody DefaultTeamRequest body,
                                            HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        Long teamId = body == null ? null : body.teamId();
        teamService.setDefaultTeam(user.getId(), teamId);
        return ApiResponse.ok(null);
    }

    /**
     * 我的团队总览：团队数 / 成员数 / 共享主机数 / 占用中主机数 / 近 15 分钟在线成员。
     */
    @GetMapping("/overview")
    @Transactional(readOnly = true)
    public ApiResponse<TeamOverviewView> overview(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        var teams = joinedTeams(user.getId(), false);
        if (teams.isEmpty()) return ApiResponse.ok(new TeamOverviewView(0, 0, 0, 0, 0, List.of()));
        // 查询仅限本人的有效团队。总人数跨组去重，组内各自统计。
        var ids = teams.stream().map(TeamView::id).toList();
        Instant now = Instant.now(), cutoff = now.minus(15, ChronoUnit.MINUTES);
        var members = memberRepo.presenceByTeam(ids).stream()
            .collect(Collectors.groupingBy(TeamMemberRepository.Presence::getTeamId));
        var counts = hostRepo.teamTotals(ids, ResourceType.HOST, now).stream()
            .collect(Collectors.toMap(HostRepositories.HostRepo.TeamTotals::getTeamId, row -> row));
        Set<Long> people = new HashSet<>(), online = new HashSet<>();
        List<TeamSummaryView> summaries = new ArrayList<>();
        int hosts = 0, occupied = 0;
        for (var team : teams) {
            var rows = members.getOrDefault(team.id(), List.of());
            int recent = 0;
            for (var row : rows) {
                people.add(row.getUserId());
                if (row.getLastLoginAt() != null && row.getLastLoginAt().isAfter(cutoff)) {
                    online.add(row.getUserId());
                    recent++;
                }
            }
            var totals = counts.get(team.id());
            int shared = totals == null ? 0 : totals.getHosts();
            int locked = totals == null ? 0 : totals.getOccupied();
            hosts += shared;
            occupied += locked;
            summaries.add(new TeamSummaryView(team.id(), team.name(), team.myRole(), rows.size(), shared, locked, recent));
        }
        return ApiResponse.ok(new TeamOverviewView(teams.size(), people.size(), hosts, occupied, online.size(), summaries));
    }

    /**
     * 我收到的待处理团队邀请。
     */
    @GetMapping("/invitations/my")
    public ApiResponse<List<InvitationView>> myInvitations(HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        return ApiResponse.ok(invitationViews(teamService.getMyPendingInvitations(user.getId())));
    }

    /** 本团队发出的待处理邀请，仅团队管理员可见。 */
    @GetMapping("/{id}/invitations")
    public ApiResponse<List<InvitationView>> teamInvitations(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        return ApiResponse.ok(invitationViews(teamService.getTeamPendingInvitations(id, user.getId())));
    }

    @GetMapping("/{id}/invitations/history")
    public ApiResponse<List<InvitationView>> invitationHistory(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        if (teamService.getArchivedRole(id, user.getId()).orElse(null) != TeamRole.ADMIN) {
            throw new BizException(403, "只有该团队解散时的管理员可以查看邀请历史");
        }
        return ApiResponse.ok(invitationViews(teamService.getInvitationHistory(id)));
    }

    /**
     * 接受团队邀请。
     */
    @PostMapping("/invitations/{invitationId}/accept")
    public ApiResponse<Map<String, Object>> acceptInvitation(@PathVariable Long invitationId,
                                                             HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        Long teamId = teamService.acceptInvitation(invitationId, user.getId());
        return ApiResponse.ok(Map.of("teamId", teamId));
    }

    /**
     * 拒绝团队邀请。
     */
    @PostMapping("/invitations/{invitationId}/reject")
    public ApiResponse<Void> rejectInvitation(@PathVariable Long invitationId,
                                              HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.rejectInvitation(invitationId, user.getId());
        return ApiResponse.ok(null);
    }

    /**
     * 团队管理员撤回邀请。
     */
    @DeleteMapping("/invitations/{invitationId}")
    public ApiResponse<Void> cancelInvitation(@PathVariable Long invitationId,
                                              HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.cancelInvitation(invitationId, user.getId());
        return ApiResponse.ok(null);
    }

    /**
     * 邀请成员。
     */
    @PostMapping("/{id}/members")
    public ApiResponse<Void> inviteMember(@PathVariable Long id,
                                         @Valid @RequestBody InviteMemberRequest req,
                                         HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        var invite = teamService.inviteMember(id, req.userId(), req.role(), user.getId());
        Team team = teamRepo.findById(id).orElse(null);
        if (team != null) {
            noticeService.pushTeamText(req.userId(), null, "团队邀请",
                user.getUsername() + " 邀请你加入团队「" + team.getName()
                    + "」，角色：" + req.role().name() + "。请到「团队管理」页接受或拒绝。",
                "INVITE", "INVITED", "INVITE", invite.getId(), user.getId());
        }
        return ApiResponse.ok(null);
    }

    /**
     * 移除成员。
     */
    @DeleteMapping("/{id}/members/{userId}")
    public ApiResponse<Void> removeMember(@PathVariable Long id,
                                         @org.springframework.web.bind.annotation.RequestParam(required = false) Long successorId,
                                         @PathVariable Long userId,
                                         HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.removeMember(id, userId, user.getId(), successorId);
        if (businessAudit != null) businessAudit.business(null,id,user.getUsername(),"移除团队成员 #" + userId);
        return ApiResponse.ok(null);
    }

    /**
     * 修改成员角色。
     */
    @PutMapping("/{id}/members/{userId}/role")
    public ApiResponse<Void> updateMemberRole(@PathVariable Long id,
                                             @PathVariable Long userId,
                                             @Valid @RequestBody UpdateRoleRequest req,
                                             HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.updateMemberRole(id, userId, req.role(), user.getId(), req.successorId());
        if (businessAudit != null) businessAudit.business(null,id,user.getUsername(),"调整成员 #" + userId + " 角色为 " + req.role());
        return ApiResponse.ok(null);
    }

    /**
     * 解散团队。
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteTeam(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.deleteTeam(id, user.getId());
        if (businessAudit != null) businessAudit.business(null,id,user.getUsername(),"解散团队 #" + id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/{id}/dissolution")
    public ApiResponse<TeamService.DissolutionDependencies> dissolution(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        return ApiResponse.ok(teamService.dissolutionDependencies(id, user.getId()));
    }

    /**
     * 退出团队。
     */
    @PostMapping("/{id}/leave")
    public ApiResponse<Void> leaveTeam(@PathVariable Long id, @org.springframework.web.bind.annotation.RequestParam(required = false) Long successorId, HttpServletRequest httpReq) {
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        teamService.leaveTeam(id, user.getId(), successorId);
        if (businessAudit != null) businessAudit.business(null,id,user.getUsername(),"退出团队 #" + id);
        return ApiResponse.ok(null);
    }

    // DTO classes
    public record CreateTeamRequest(
            @NotBlank(message = "团队名称不能为空")
            @Size(max = 64, message = "团队名称最长 64 个字符")
            String name,
            @Size(max = 255, message = "团队描述最长 255 个字符")
            String description
    ) {
        @Override public String toString() { return "CreateTeamRequest"; }
    }

    public record InviteMemberRequest(
            @NotNull(message = "用户 ID 不能为空")
            Long userId,
            @NotNull(message = "角色不能为空")
            TeamRole role
    ) {}

    public record UpdateRoleRequest(
            @NotNull(message = "角色不能为空")
            TeamRole role,
            Long successorId
    ) {}

    public record DefaultTeamRequest(
            /** null 表示清除默认团队。 */
            Long teamId
    ) {}

    public record TeamView(
            Long id,
            String name,
            String description,
            Long ownerId,
            Instant createdAt,
            /** 当前登录人在该团队中的角色，前端据此决定显示哪些操作。 */
            String myRole
    ) {}

    public record TeamDetailView(
            Long id,
            String name,
            String description,
            Long ownerId,
            List<TeamMemberView> members,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record TeamMemberView(
            Long id,
            Long userId,
            String username,
            String nickname,
            String role,
            Instant joinedAt
    ) {}

    public record InvitableUserView(
            Long id,
            String username,
            String nickname
    ) {}

    public record TeamSummaryView(
            Long id,
            String name,
            String myRole,
            long memberCount,
            long hostCount,
            long occupiedCount,
            /** 本团队中最近 15 分钟有过登录的成员数。 */
            int recentLoginCount
    ) {}

    public record TeamOverviewView(
            int teamCount,
            int memberCount,
            int hostCount,
            int occupiedCount,
            int onlineCount,
            List<TeamSummaryView> teams
    ) {}

    public record InvitationView(
            Long id,
            Long teamId,
            String teamName,
            Long inviterId,
            String inviterName,
            Long inviteeId,
            String inviteeName,
            String role,
            String status,
            Instant createdAt
    ) {}

    private List<InvitationView> invitationViews(List<TeamInvitation> invitations) {
        if (invitations.isEmpty()) return List.of();
        var teamIds = invitations.stream().map(TeamInvitation::getTeamId).collect(Collectors.toSet());
        var teamNames = teamRepo.findAllById(teamIds).stream().collect(Collectors.toMap(Team::getId, Team::getName));
        Set<Long> ids = new HashSet<>();
        invitations.forEach(i -> { ids.add(i.getInviterId()); ids.add(i.getInviteeId()); });
        var names = userRepo.findAllById(ids).stream().collect(Collectors.toMap(SysUser::getId, SysUser::getUsername));
        return invitations.stream().map(i -> new InvitationView(i.getId(), i.getTeamId(),
            teamNames.getOrDefault(i.getTeamId(), "已删除的团队"),
            i.getInviterId(), names.getOrDefault(i.getInviterId(), "未知用户"),
            i.getInviteeId(), names.getOrDefault(i.getInviteeId(), "未知用户"),
            i.getRole().name(), i.getStatus(), i.getCreatedAt())).toList();
    }

    private TeamView toView(Team team, String myRole) {
        return new TeamView(
                team.getId(),
                team.getName(),
                team.getDescription(),
                team.getOwnerId(),
                team.getCreatedAt(),
                myRole
        );
    }
}
