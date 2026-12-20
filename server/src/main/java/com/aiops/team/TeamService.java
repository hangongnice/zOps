package com.aiops.team;

import com.aiops.common.BizException;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 团队管理服务（企业版）。
 *
 * <p>核心功能：
 * <ul>
 *   <li>创建团队：创建者自动成为管理员</li>
 *   <li>邀请成员：只有管理员可以邀请</li>
 *   <li>移除成员：只有管理员可以移除</li>
 *   <li>修改成员角色：只有管理员可以修改</li>
 *   <li>解散团队：只有所有者可以解散</li>
 * </ul>
 */
@Service
public class TeamService {
    private final TeamRepository teamRepo;
    private final TeamMemberRepository memberRepo;
    private final TeamInvitationRepository invitationRepo;
    private final com.aiops.repo.UserRepositories.UserRepo users;
    private final com.aiops.repo.HostRepositories.HostRepo hosts;
    private final TeamApprovalRepository approvals;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.team.work.WorkLedger work;
    private final TeamHandoffRepository handoffs;
    private final TeamHandoffChangeRepository changes;
    private final org.springframework.beans.factory.ObjectProvider<com.aiops.notice.NoticeService> notices;

    public TeamService(TeamRepository teamRepo, TeamMemberRepository memberRepo,
                       TeamInvitationRepository invitationRepo,
                       com.aiops.repo.UserRepositories.UserRepo users,
                       com.aiops.repo.HostRepositories.HostRepo hosts, TeamApprovalRepository approvals,
                       TeamHandoffRepository handoffs, TeamHandoffChangeRepository changes,
                       org.springframework.beans.factory.ObjectProvider<com.aiops.notice.NoticeService> notices) {
        this.handoffs = handoffs; this.changes = changes; this.notices = notices;
        this.teamRepo = teamRepo;
        this.memberRepo = memberRepo;
        this.invitationRepo = invitationRepo;
        this.users = users;
        this.hosts = hosts;
        this.approvals = approvals;
    }

    /**
     * 创建团队。
     *
     * @param name 团队名称
     * @param description 团队描述
     * @param creator 创建者
     * @return 创建的团队
     */
    @Transactional
    public Team createTeam(String name, String description, SysUser creator) {
        creator = users.lockById(creator.getId()).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(403, "账号不可用，无法创建团队"));
        if (creator.isTeamSelectionRequired()) throw new BizException(403, "请先选择组别并等待组长审核");
        // 检查团队名是否已存在
        if (teamRepo.existsByName(name)) {
            throw new BizException(400, "团队名称已存在");
        }

        // 创建团队
        Team team = new Team();
        team.setName(name);
        team.setDescription(description);
        team.setOwnerId(creator.getId());
        team = teamRepo.save(team);

        // 创建者自动成为管理员
        TeamMember member = new TeamMember();
        member.setTeamId(team.getId());
        member.setUserId(creator.getId());
        member.setRole(TeamRole.ADMIN);
        memberRepo.save(member);

        return team;
    }

    /**
     * 创建一条团队邀请。
     *
     * <p>邀请只是「待确认」，被邀请人接受后才写入 team_member。
     *
     * @param teamId 团队 ID
     * @param userId 被邀请用户 ID
     * @param role 角色
     * @param inviterId 邀请人 ID
     */
    @Transactional
    public TeamInvitation inviteMember(Long teamId, Long userId, TeamRole role, Long inviterId) {
        lockActiveTeam(teamId);
        // 检查邀请人是否是管理员
        if (!isTeamAdmin(teamId, inviterId)) {
            throw new BizException(403, "只有管理员可以邀请成员");
        }
        users.lockById(userId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .orElseThrow(() -> new BizException(400, "被邀请账号不存在或已停用"));
        if (userId.equals(inviterId)) {
            throw new BizException(400, "不能邀请自己");
        }

        // 检查用户是否已经是成员
        if (memberRepo.existsByTeamIdAndUserId(teamId, userId)) {
            throw new BizException(400, "用户已经是团队成员");
        }
        if (invitationRepo.existsByTeamIdAndInviteeIdAndStatus(
                teamId, userId, TeamInvitation.STATUS_PENDING)) {
            throw new BizException(400, "已经向该用户发出过邀请，等待对方确认");
        }

        TeamInvitation invitation = new TeamInvitation();
        invitation.setTeamId(teamId);
        invitation.setInviterId(inviterId);
        invitation.setInviteeId(userId);
        invitation.setRole(role);
        invitation.setStatus(TeamInvitation.STATUS_PENDING);
        return invitationRepo.save(invitation);
    }

    /** 我收到的待处理邀请。 */
    @Transactional(readOnly = true)
    public List<TeamInvitation> getMyPendingInvitations(Long userId) {
        return invitationRepo.findByInviteeIdAndStatusOrderByCreatedAtDesc(
                userId, TeamInvitation.STATUS_PENDING);
    }

    /** 团队发出的待处理邀请（团队管理员查看）。 */
    @Transactional(readOnly = true)
    public List<TeamInvitation> getTeamPendingInvitations(Long teamId, Long operatorId) {
        if (!isTeamAdmin(teamId, operatorId)) {
            throw new BizException(403, "只有管理员可以查看团队邀请");
        }
        return invitationRepo.findByTeamIdAndStatusOrderByCreatedAtDesc(
                teamId, TeamInvitation.STATUS_PENDING);
    }

    /**
     * 接受邀请：写入成员表并把邀请标记为已接受。
     *
     * @return 加入的团队 ID
     */
    @Transactional
    public Long acceptInvitation(Long invitationId, Long userId) {
        Long teamId = invitationRepo.findTeamIdForInvitee(invitationId, userId)
                .orElseThrow(() -> new BizException(404, "邀请不存在或不是发给你的"));
        Team team = lockActiveTeam(teamId);
        TeamInvitation invitation = invitationRepo.lockForInvitee(invitationId, userId)
                .orElseThrow(() -> new BizException(404, "邀请不存在或不是发给你的"));
        if (!invitation.isPending()) {
            throw new BizException(400, "这条邀请已经处理过了");
        }
        if (!memberRepo.existsByTeamIdAndUserId(team.getId(), userId)) {
            TeamMember member = new TeamMember();
            member.setTeamId(team.getId());
            member.setUserId(userId);
            member.setRole(invitation.getRole());
            member.setInvitedBy(invitation.getInviterId());
            memberRepo.save(member);
        }
        SysUser joined = users.lockById(userId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .orElseThrow(() -> new BizException(403, "入组账号已不可用"));
        joined.setTeamSelectionRequired(false);
        if (joined.getDefaultTeamId() == null) joined.setDefaultTeamId(team.getId());
        users.save(joined);
        invitation.setStatus(TeamInvitation.STATUS_ACCEPTED);
        invitation.setRespondedAt(java.time.Instant.now());
        invitationRepo.save(invitation);
        return team.getId();
    }

    /** 拒绝邀请。 */
    @Transactional
    public Long rejectInvitation(Long invitationId, Long userId) {
        TeamInvitation invitation = invitationRepo.lockForInvitee(invitationId, userId)
                .orElseThrow(() -> new BizException(404, "邀请不存在或不是发给你的"));
        if (!invitation.isPending()) {
            throw new BizException(400, "这条邀请已经处理过了");
        }
        invitation.setStatus(TeamInvitation.STATUS_REJECTED);
        invitation.setRespondedAt(java.time.Instant.now());
        invitationRepo.save(invitation);
        return invitation.getTeamId();
    }

    /** 团队管理员撤回一条尚未处理的邀请。 */
    @Transactional
    public void cancelInvitation(Long invitationId, Long operatorId) {
        Long teamId = invitationRepo.findTeamId(invitationId)
                .orElseThrow(() -> new BizException(404, "邀请不存在"));
        lockActiveTeam(teamId);
        TeamInvitation invitation = invitationRepo.lockById(invitationId)
                .orElseThrow(() -> new BizException(404, "邀请不存在"));
        if (!isTeamAdmin(invitation.getTeamId(), operatorId)) {
            throw new BizException(403, "只有管理员可以撤回邀请");
        }
        if (!invitation.isPending()) {
            throw new BizException(400, "这条邀请已经处理过了");
        }
        invitation.setStatus(TeamInvitation.STATUS_CANCELED);
        invitation.setRespondedAt(java.time.Instant.now());
        invitationRepo.save(invitation);
    }

    /**
     * 移除团队成员。
     *
     * @param teamId 团队 ID
     * @param userId 被移除用户 ID
     * @param operatorId 操作人 ID
     */
    @Transactional
    public void removeMember(Long teamId, Long userId, Long operatorId) {
        removeMember(teamId, userId, operatorId, null);
    }

    @Transactional
    public void removeMember(Long teamId, Long userId, Long operatorId, Long successorId) {
        Team team = lockActiveTeam(teamId);
        // 检查操作人是否是管理员
        if (!isTeamAdmin(teamId, operatorId)) {
            throw new BizException(403, "只有管理员可以移除成员");
        }

        // 不能移除所有者
        if (team.getOwnerId().equals(userId)) {
            throw new BizException(400, "不能移除团队所有者");
        }

        settleHandoffs(teamId, userId, operatorId, successorId);
        memberRepo.deleteByTeamIdAndUserId(teamId, userId);
        users.clearDefaultTeamForUser(userId, teamId);
    }

    @Transactional
    public void leaveTeam(Long teamId, Long userId) { leaveTeam(teamId, userId, null); }

    @Transactional
    public void leaveTeam(Long teamId, Long userId, Long successorId) {
        Team team = lockActiveTeam(teamId);
        if (team.getOwnerId().equals(userId)) throw new BizException(400, "团队所有者不能退出，只能解散团队");
        if (!memberRepo.existsByTeamIdAndUserId(teamId, userId)) throw new BizException(403, "你不是这个团队的成员");
        settleHandoffs(teamId, userId, userId, successorId);
        memberRepo.deleteByTeamIdAndUserId(teamId, userId);
        users.clearDefaultTeamForUser(userId, teamId);
    }

    private void settleHandoffs(Long teamId, Long departingId, Long operatorId, Long successorId) {
        SysUser successor = null;
        if (successorId != null) {
            if (successorId.equals(departingId) || !canOperate(teamId, successorId))
                throw new BizException(400, "请选择本团队的其他运维成员或管理员接任");
            successor = users.findById(successorId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .orElseThrow(() -> new BizException(400, "接任账号不可用"));
        }
        if (work != null) work.onDeparture(teamId, departingId, successor,
            users.findById(operatorId).orElseThrow(() -> new BizException(403, "当前账号已失效")));
        for (TeamHandoff item : handoffs.lockUnfinished(teamId, departingId)) {
            var change = new TeamHandoffChange();
            change.handoffId = item.getId(); change.oldStatus = item.getStatus();
            change.oldRecipientId = item.getRecipientId(); change.oldRecipientName = item.getRecipientName();
            change.oldAcceptedAt = item.getAcceptedAt(); change.operatorId = operatorId;
            change.changedAt = java.time.Instant.now();
            SysUser replacement = successor;
            if (replacement != null && hosts.lockById(item.getHostId()).filter(h -> teamId.equals(h.getTeamId())).isEmpty()) {
                replacement = null;
            }
            if (replacement != null) {
                change.newRecipientId = replacement.getId(); change.newRecipientName = replacement.getUsername();
                notices.getObject().pushTeamText(replacement.getId(), teamId, "团队诊断交接已改派给你", item.getId().toString(), "TEAM_HANDOFF", "REASSIGNED", "HANDOFF", item.getId(), operatorId);
            }
            changes.save(change);
            item.transferTo(replacement);
        }
    }

    @Transactional
    public void setDefaultTeam(Long userId, Long teamId) {
        if (teamId != null) {
            lockActiveTeam(teamId);
            if (!memberRepo.existsByTeamIdAndUserId(teamId, userId)) throw new BizException(400, "只能把自己已加入的团队设为默认");
        }
        users.updateDefaultTeam(userId, teamId);
    }

    /**
     * 修改成员角色。
     *
     * @param teamId 团队 ID
     * @param userId 用户 ID
     * @param newRole 新角色
     * @param operatorId 操作人 ID
     */
    @Transactional
    public void updateMemberRole(Long teamId, Long userId, TeamRole newRole, Long operatorId) {
        updateMemberRole(teamId, userId, newRole, operatorId, null);
    }

    @Transactional
    public void updateMemberRole(Long teamId, Long userId, TeamRole newRole, Long operatorId, Long successorId) {
        Team team = lockActiveTeam(teamId);
        // 检查操作人是否是管理员
        if (!isTeamAdmin(teamId, operatorId)) {
            throw new BizException(403, "只有管理员可以修改成员角色");
        }

        // 不能修改所有者的角色
        if (team.getOwnerId().equals(userId)) {
            throw new BizException(400, "不能修改团队所有者的角色");
        }

        // 修改角色
        TeamMember member = memberRepo.findByTeamIdAndUserId(teamId, userId)
                .orElseThrow(() -> new BizException(404, "用户不是团队成员"));
        if (newRole == TeamRole.READONLY) {
            settleHandoffs(teamId, userId, operatorId, successorId);
        }
        member.setRole(newRole);
        memberRepo.save(member);
    }

    /**
     * 解散团队。
     *
     * @param teamId 团队 ID
     * @param operatorId 操作人 ID
     */
    @Transactional
    public void deleteTeam(Long teamId, Long operatorId) {
        Team team = lockActiveTeam(teamId);

        // 只有所有者可以解散团队
        // 团队角色只认成员关系与创建人；没有跨团队的全局特权
        if (!team.getOwnerId().equals(operatorId)) {
            throw new BizException(403, "只有团队所有者可以解散团队");
        }

        DissolutionDependencies dependencies = dependencies(teamId);
        if (dependencies.hosts() > 0 || dependencies.unfinishedApprovals() > 0) {
            throw new BizException(409, "仍有 " + dependencies.hosts() + " 台共享主机和 "
                + dependencies.unfinishedApprovals() + " 条未结申请，请先迁移主机并处理申请");
        }
        invitationRepo.cancelPendingByTeamId(teamId, java.time.Instant.now());
        users.clearDefaultTeamForAll(teamId);
        if (work != null) work.beforeDissolve(teamId);
        team.setDissolvedAt(java.time.Instant.now());
        teamRepo.save(team);
    }

    public record HostDependency(Long id, String name) {}
    public record ApprovalDependency(Long id, String hostName, String applicant, String status) {}
    public record DissolutionDependencies(long hosts, long unfinishedApprovals,
                                          List<HostDependency> hostItems, List<ApprovalDependency> approvalItems) {}
    private static final List<String> UNFINISHED = List.of(TeamApproval.STATUS_PENDING, TeamApproval.STATUS_EXECUTING);

    private DissolutionDependencies dependencies(Long teamId) {
        return new DissolutionDependencies(hosts.countByTeamId(teamId), approvals.countByTeamIdAndStatusIn(teamId, UNFINISHED),
            List.of(), List.of());
    }

    @Transactional(readOnly = true)
    public DissolutionDependencies dissolutionDependencies(Long teamId, Long operatorId) {
        Team team = teamRepo.findById(teamId).filter(t -> t.getDissolvedAt() == null)
            .orElseThrow(() -> new BizException(404, "团队不存在或已解散"));
        if (!team.getOwnerId().equals(operatorId)) throw new BizException(403, "只有团队所有者可以解散团队");
        List<HostDependency> hostItems = hosts.findByTeamIdInOrderByIdDesc(List.of(teamId)).stream()
            .map(h -> new HostDependency(h.getId(), h.getName())).toList();
        List<ApprovalDependency> approvalItems = approvals.findByTeamIdAndStatusInOrderByCreatedAtDesc(teamId, UNFINISHED).stream()
            .map(a -> new ApprovalDependency(a.getId(), a.getHostName(), a.getApplicantName(), a.getStatus())).toList();
        return new DissolutionDependencies(hostItems.size(), approvalItems.size(), hostItems, approvalItems);
    }

    /** 必须在调用者事务内持有，和解散、加入主机、提交申请共用同一把团队行锁。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Team lockActiveTeam(Long teamId) {
        Team team = teamRepo.lockById(teamId).orElseThrow(() -> new BizException(404, "团队不存在"));
        if (team.getDissolvedAt() != null) throw new BizException(409, "团队已解散");
        return team;
    }

    public List<Team> getArchivedTeams(Long userId) { return teamRepo.findArchivedTeamsByUserId(userId); }

    public List<TeamInvitation> getInvitationHistory(Long teamId) {
        return invitationRepo.findByTeamIdOrderByCreatedAtDesc(teamId);
    }

    /** 已解散团队只保留解散时成员的角色，用于受限查看历史。 */
    public Optional<TeamRole> getArchivedRole(Long teamId, Long userId) {
        return teamRepo.findById(teamId).filter(t -> t.getDissolvedAt() != null)
            .flatMap(t -> memberRepo.findByTeamIdAndUserId(teamId, userId)).map(TeamMember::getRole);
    }

    /**
     * 获取团队信息。
     */
    public Optional<Team> getTeam(Long teamId) {
        return teamRepo.findById(teamId);
    }

    /**
     * 获取团队成员列表。
     */
    public List<TeamMember> getTeamMembers(Long teamId) {
        return teamRepo.findById(teamId).filter(t -> t.getDissolvedAt() == null).isPresent()
            ? memberRepo.findByTeamId(teamId) : List.of();
    }

    /**
     * 获取用户参与的所有团队。
     */
    public List<Team> getUserTeams(Long userId) {
        return teamRepo.findTeamsByUserId(userId);
    }

    /**
     * 获取用户加入的所有团队 ID（企业版主机共享用）。
     */
    public List<Long> getTeamIdsOfUser(Long userId) {
        return teamRepo.findTeamsByUserId(userId).stream()
                .map(Team::getId)
                .toList();
    }

    /** 当前请求的主机可见范围和管理权限共用这次查询。 */
    @Transactional(readOnly = true)
    public Map<Long, TeamRole> activeRolesOf(String username) {
        return memberRepo.findActiveRolesByUsername(username).stream().collect(Collectors.toUnmodifiableMap(
                TeamMemberRepository.ActiveRole::getTeamId, TeamMemberRepository.ActiveRole::getRole));
    }

    /** 用户是否是任意一个团队的管理员（决定能不能拉邀请用户列表）。 */
    public boolean isAdminOfAnyTeam(Long userId) {
        return memberRepo.findActiveForUser(userId).stream().anyMatch(m -> m.getRole() == TeamRole.ADMIN);
    }

    /**
     * 获取用户在团队中的角色。
     */
    public Optional<TeamRole> getUserRoleInTeam(Long teamId, Long userId) {
        if (teamRepo.findById(teamId).filter(t -> t.getDissolvedAt() == null).isEmpty()) return Optional.empty();
        return memberRepo.findByTeamIdAndUserId(teamId, userId)
                .map(TeamMember::getRole);
    }

    /**
     * 判断用户是否是团队管理员。
     */
    public boolean isTeamAdmin(Long teamId, Long userId) {
        return getUserRoleInTeam(teamId, userId)
                .map(role -> role == TeamRole.ADMIN)
                .orElse(false);
    }

    /**
     * 判断用户是否是团队成员。
     */
    public boolean isTeamMember(Long teamId, Long userId) {
        return getUserRoleInTeam(teamId, userId).isPresent();
    }

    /**
     * 判断用户在团队中是否有操作权限。
     */
    public boolean canOperate(Long teamId, Long userId) {
        return getUserRoleInTeam(teamId, userId)
                .map(TeamRole::canOperate)
                .orElse(false);
    }

    /**
     * 统计团队成员数量。
     */
    public long countMembers(Long teamId) {
        return memberRepo.countByTeamId(teamId);
    }
}
