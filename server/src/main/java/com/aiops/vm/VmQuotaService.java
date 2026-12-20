package com.aiops.vm;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.notice.AppNotice;
import com.aiops.notice.NoticeService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.Team;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 团队版虚拟机治理服务：成员跨宿主机配额、虚拟机归属分配与额度申请审批。
 *
 * <p>核心约束：
 * <ul>
 *   <li>个人版（{@code personalMode=true}）及个人主机（{@code host.teamId == null}）完全不受约束；</li>
 *   <li>团队主机上，{@code ADMIN} 可查看、管理、分配与收回全部虚拟机，未单独设限时默认不限额，设限后同样受额度约束；</li>
 *   <li>{@code OPERATOR} 仅可操作归属给自己的虚拟机，新建、调配与扩容强制校验团队内跨宿主机汇总额度；</li>
 *   <li>额度审批遵循双人复核原则：成员提交申请后由团队管理员审批（不能自批），批准后自动生效额度并推送站内通知。</li>
 * </ul>
 */
@Service
public class VmQuotaService {

    static final int MAX_VMS_BOUND = 1000;
    static final int MAX_VCPUS_BOUND = 4096;
    static final int MAX_MEMORY_MB_BOUND = 16 * 1024 * 1024;
    static final int MAX_DISK_GB_BOUND = 1024 * 1024;
    static final int MAX_REASON_LEN = 500;
    static final Duration REQUEST_TTL = Duration.ofDays(7);
    static final Duration RESERVATION_TTL = Duration.ofMinutes(5);

    private final TeamVmQuotaRepository quotaRepo;
    private final TeamVmAllocationRepository allocRepo;
    private final TeamVmQuotaRequestRepository requestRepo;
    private final TeamService teamService;
    private final TeamMemberRepository memberRepo;
    private final HostRepositories.HostRepo hostRepo;
    private final UserRepositories.UserRepo userRepo;
    private final NoticeService notices;
    private SystemConfigService systemConfig;

    public VmQuotaService(TeamVmQuotaRepository quotaRepo,
                          TeamVmAllocationRepository allocRepo,
                          TeamVmQuotaRequestRepository requestRepo,
                          TeamService teamService,
                          TeamMemberRepository memberRepo,
                          HostRepositories.HostRepo hostRepo,
                          UserRepositories.UserRepo userRepo,
                          NoticeService notices) {
        this.quotaRepo = quotaRepo;
        this.allocRepo = allocRepo;
        this.requestRepo = requestRepo;
        this.teamService = teamService;
        this.memberRepo = memberRepo;
        this.hostRepo = hostRepo;
        this.userRepo = userRepo;
        this.notices = notices;
    }

    @Autowired(required = false)
    public void setSystemConfig(SystemConfigService systemConfig) {
        this.systemConfig = systemConfig;
    }

    public boolean isTeamGovernanceActive(Host host) {
        return host != null && host.getTeamId() != null && !isPersonalMode();
    }

    private boolean isPersonalMode() {
        return systemConfig != null && systemConfig.personalMode();
    }

    private void requireTeamEdition() {
        if (isPersonalMode()) {
            throw new BizException(403, "虚拟机团队分配与额度审批仅在团队版可用");
        }
    }

    // ==================== 视图 DTO ====================

    public record Usage(int vms, int vcpus, int memoryMb, int diskGb) {}

    public record MemberQuotaView(
        Long userId, String username, String nickname, String role,
        boolean quotaConfigured, boolean unlimited,
        int maxVms, int maxVcpus, int maxMemoryMb, int maxDiskGb,
        int usedVms, int usedVcpus, int usedMemoryMb, int usedDiskGb,
        String updatedBy, String updatedAt
    ) {}

    public record AllocationView(
        Long id, Long teamId, Long hostId, String hostName,
        String vmName, String vmUuid,
        Long ownerUserId, String ownerUsername,
        int vcpus, int memoryMb, int diskGb,
        String assignedBy, String assignedAt,
        boolean canOperate
    ) {}

    public record GovernanceOverview(
        Long teamId, String teamName, String myRole, Long myUserId,
        MemberQuotaView myQuota,
        List<MemberQuotaView> members,
        List<AllocationView> allocations,
        long pendingRequestCount,
        long actionablePendingCount
    ) {}

    public record CreateReservation(
        Long allocationId,
        boolean hadPrevious,
        Long previousTeamId,
        Long previousOwnerId,
        String previousOwnerName,
        int previousVcpus,
        int previousMemoryMb,
        int previousDiskGb,
        String previousUuid,
        String previousAssignedBy,
        Instant previousAssignedAt
    ) {}

    public record SpecChange(
        Long allocationId,
        boolean createdNew,
        int previousVcpus,
        int previousMemoryMb,
        int previousDiskGb
    ) {}

    // ==================== 概览与管理接口 ====================

    @Transactional
    public GovernanceOverview overview(Long teamId, Long hostIdFilter, SysUser viewer) {
        requireTeamEdition();
        TeamRole myRole = requireActiveRole(teamId, viewer.getId());
        Team team = teamService.getTeam(teamId)
            .filter(t -> t.getDissolvedAt() == null)
            .orElseThrow(() -> new BizException(404, "团队不存在或已解散"));

        cleanupStaleReservations();
        requestRepo.expireOverdue(teamId, Instant.now());

        List<Host> teamHosts = hostRepo.findByTeamIdInOrderByIdDesc(List.of(teamId));
        Map<Long, Host> hostMap = teamHosts.stream()
            .collect(Collectors.toMap(Host::getId, h -> h, (a, b) -> a, LinkedHashMap::new));
        Set<Long> activeHostIds = hostMap.keySet();

        if (hostIdFilter != null && !activeHostIds.contains(hostIdFilter)) {
            throw new BizException(400, "所选主机不属于当前团队");
        }

        List<TeamVmAllocation> allAllocations = allocRepo.findByTeamIdOrderByHostIdAscVmNameAsc(teamId)
            .stream()
            .filter(a -> activeHostIds.contains(a.getHostId()))
            .toList();

        Map<Long, Usage> usageByUser = aggregateUsage(allAllocations);
        Map<Long, TeamVmQuota> quotaByUser = quotaRepo.findByTeamId(teamId).stream()
            .collect(Collectors.toMap(TeamVmQuota::getUserId, q -> q, (a, b) -> a));

        List<TeamMember> members = teamService.getTeamMembers(teamId);
        List<Long> userIds = members.stream().map(TeamMember::getUserId).toList();
        Map<Long, SysUser> userMap = userRepo.findAllById(userIds).stream()
            .collect(Collectors.toMap(SysUser::getId, u -> u, (a, b) -> a));

        List<MemberQuotaView> memberViews = members.stream()
            .map(m -> toMemberQuotaView(m, userMap.get(m.getUserId()),
                quotaByUser.get(m.getUserId()), usageByUser.getOrDefault(m.getUserId(), new Usage(0, 0, 0, 0))))
            .sorted(Comparator.comparingInt((MemberQuotaView v) -> roleRank(v.role()))
                .thenComparing(v -> v.username() == null ? "" : v.username()))
            .toList();

        MemberQuotaView myQuota = memberViews.stream()
            .filter(m -> Objects.equals(m.userId(), viewer.getId()))
            .findFirst()
            .orElseGet(() -> new MemberQuotaView(
                viewer.getId(), viewer.getUsername(), viewer.getNickname(), myRole.name(),
                false, myRole == TeamRole.ADMIN, 0, 0, 0, 0, 0, 0, 0, 0, null, null));

        List<AllocationView> allocationViews = allAllocations.stream()
            .filter(a -> TeamVmAllocation.STATE_ACTIVE.equals(a.getState()))
            .filter(a -> hostIdFilter == null || Objects.equals(a.getHostId(), hostIdFilter))
            .map(a -> {
                Host h = hostMap.get(a.getHostId());
                boolean canOp = myRole == TeamRole.ADMIN
                    || (myRole == TeamRole.OPERATOR && Objects.equals(a.getOwnerUserId(), viewer.getId()));
                return new AllocationView(
                    a.getId(), a.getTeamId(), a.getHostId(), h != null ? h.getName() : ("主机 #" + a.getHostId()),
                    a.getVmName(), a.getVmUuid(),
                    a.getOwnerUserId(), a.getOwnerUsername(),
                    nz(a.getVcpus()), nz(a.getMemoryMb()), nz(a.getDiskGb()),
                    a.getAssignedBy(), iso(a.getAssignedAt()), canOp
                );
            })
            .toList();

        List<TeamVmQuotaRequest> allRequests = requestRepo.findByTeamIdOrderByCreatedAtDesc(teamId);
        long pendingTotal = allRequests.stream()
            .filter(r -> TeamVmQuotaRequest.STATUS_PENDING.equals(r.getStatus()))
            .count();
        long actionable = myRole == TeamRole.ADMIN
            ? allRequests.stream()
                .filter(r -> TeamVmQuotaRequest.STATUS_PENDING.equals(r.getStatus())
                    && !Objects.equals(r.getApplicantId(), viewer.getId()))
                .count()
            : 0L;

        return new GovernanceOverview(
            team.getId(), team.getName(), myRole.name(), viewer.getId(),
            myQuota, memberViews, allocationViews, pendingTotal, actionable
        );
    }

    /** 团队管理员直接配置成员虚拟机额度。 */
    @Transactional
    public MemberQuotaView setMemberQuota(Long teamId, Long targetUserId,
                                          int maxVms, int maxVcpus, int maxMemoryMb, int maxDiskGb,
                                          SysUser operator) {
        requireTeamEdition();
        Team team = teamService.lockActiveTeam(teamId);
        requireAdmin(teamId, operator.getId(), "只有团队管理员可以配置成员虚拟机额度");
        validateQuotaBounds(maxVms, maxVcpus, maxMemoryMb, maxDiskGb, false);

        TeamMember member = memberRepo.findByTeamIdAndUserId(teamId, targetUserId)
            .orElseThrow(() -> new BizException(404, "目标用户不是当前团队成员"));
        if (member.getRole() == TeamRole.READONLY) {
            throw new BizException(400, "只读成员无法使用虚拟机，请先调整其团队角色");
        }
        SysUser targetUser = userRepo.findById(targetUserId)
            .orElseThrow(() -> new BizException(404, "目标账号不存在"));

        TeamVmQuota quota = quotaRepo.findByTeamIdAndUserId(teamId, targetUserId).orElseGet(() -> {
            TeamVmQuota q = new TeamVmQuota();
            q.setTeamId(teamId);
            q.setUserId(targetUserId);
            return q;
        });
        quota.setMaxVms(maxVms);
        quota.setMaxVcpus(maxVcpus);
        quota.setMaxMemoryMb(maxMemoryMb);
        quota.setMaxDiskGb(maxDiskGb);
        quota.setUpdatedBy(operator.getUsername());
        quota = quotaRepo.save(quota);

        if (!Objects.equals(targetUserId, operator.getId())) {
            notices.pushTeamText(targetUserId, teamId, "虚拟机额度已更新",
                operator.getUsername() + " 已将你在团队「" + team.getName() + "」的虚拟机额度更新为："
                    + formatQuota(maxVms, maxVcpus, maxMemoryMb, maxDiskGb),
                AppNotice.TYPE_TEAM_APPROVAL, "QUOTA_UPDATED", "VM", null, operator.getId());
        }

        Usage used = usageOfMember(teamId, targetUserId);
        return toMemberQuotaView(member, targetUser, quota, used);
    }

    /** 团队管理员取消对管理员自身的显式配额限制（恢复为不限额）。 */
    @Transactional
    public void clearAdminQuota(Long teamId, Long targetUserId, SysUser operator) {
        requireTeamEdition();
        teamService.lockActiveTeam(teamId);
        requireAdmin(teamId, operator.getId(), "只有团队管理员可以调整配额配置");
        TeamMember member = memberRepo.findByTeamIdAndUserId(teamId, targetUserId)
            .orElseThrow(() -> new BizException(404, "目标用户不是当前团队成员"));
        if (member.getRole() != TeamRole.ADMIN) {
            throw new BizException(400, "普通运维成员必须保留明确额度，可将额度设为 0 以收回新建权限");
        }
        quotaRepo.findByTeamIdAndUserId(teamId, targetUserId).ifPresent(quotaRepo::delete);
    }

    /** 团队管理员分配或收回虚拟机归属（ownerUserId == null 表示收回至团队未分配池）。 */
    @Transactional
    public AllocationView assignVm(Long teamId, Long hostId, String vmName, Long ownerUserId,
                                   Integer vcpusHint, Integer memoryMbHint, Integer diskGbHint,
                                   SysUser operator) {
        requireTeamEdition();
        Team team = teamService.lockActiveTeam(teamId);
        requireAdmin(teamId, operator.getId(), "只有团队管理员可以分配或收回虚拟机");
        if (!VmParsers.isValidName(vmName)) {
            throw new BizException(400, "虚拟机名称无效");
        }
        Host host = hostRepo.findById(hostId)
            .orElseThrow(() -> new BizException(404, "主机不存在：" + hostId));
        if (!Objects.equals(host.getTeamId(), teamId)) {
            throw new BizException(400, "该主机不属于当前团队");
        }

        SysUser newOwner = null;
        if (ownerUserId != null) {
            TeamMember targetMember = memberRepo.findByTeamIdAndUserId(teamId, ownerUserId)
                .orElseThrow(() -> new BizException(400, "目标成员不属于当前团队"));
            if (targetMember.getRole() == TeamRole.READONLY) {
                throw new BizException(400, "不能将虚拟机分配给只读成员，请先调整其角色");
            }
            newOwner = userRepo.findById(ownerUserId)
                .filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .orElseThrow(() -> new BizException(400, "目标成员账号不可用"));
        }

        TeamVmAllocation alloc = allocRepo.findByHostIdAndVmName(hostId, vmName).orElseGet(() -> {
            TeamVmAllocation created = new TeamVmAllocation();
            created.setTeamId(teamId);
            created.setHostId(hostId);
            created.setVmName(vmName);
            created.setVcpus(vcpusHint != null && vcpusHint > 0 ? Math.min(vcpusHint, 64) : 1);
            created.setMemoryMb(memoryMbHint != null && memoryMbHint >= 128 ? Math.min(memoryMbHint, 262144) : 512);
            created.setDiskGb(diskGbHint != null && diskGbHint >= 0 ? Math.min(diskGbHint, 4096) : 0);
            created.setState(TeamVmAllocation.STATE_ACTIVE);
            return created;
        });

        Long previousOwnerId = alloc.getOwnerUserId();
        alloc.setTeamId(teamId);
        alloc.setOwnerUserId(newOwner != null ? newOwner.getId() : null);
        alloc.setOwnerUsername(newOwner != null ? newOwner.getUsername() : null);
        alloc.setAssignedBy(operator.getUsername());
        alloc.setAssignedAt(Instant.now());
        alloc = allocRepo.save(alloc);

        if (newOwner != null && !Objects.equals(newOwner.getId(), previousOwnerId)
            && !Objects.equals(newOwner.getId(), operator.getId())) {
            notices.pushTeamText(newOwner.getId(), teamId, "收到新的虚拟机分配",
                operator.getUsername() + " 已将宿主机「" + host.getName() + "」上的虚拟机「" + vmName
                    + "」分配给你（团队：" + team.getName() + "）。",
                AppNotice.TYPE_TEAM_APPROVAL, "ASSIGNED", "VM", alloc.getId(), operator.getId());
        }
        if (previousOwnerId != null && !Objects.equals(previousOwnerId, ownerUserId)
            && !Objects.equals(previousOwnerId, operator.getId())
            && teamService.isTeamMember(teamId, previousOwnerId)) {
            notices.pushTeamText(previousOwnerId, teamId, "虚拟机归属已变更",
                operator.getUsername() + " 已将宿主机「" + host.getName() + "」上的虚拟机「" + vmName
                    + "」" + (newOwner == null ? "收回至团队未分配池。" : "重新分配给 " + newOwner.getUsername() + "。"),
                AppNotice.TYPE_TEAM_APPROVAL, "TRANSFERRED", "VM", alloc.getId(), operator.getId());
        }

        return new AllocationView(
            alloc.getId(), alloc.getTeamId(), alloc.getHostId(), host.getName(),
            alloc.getVmName(), alloc.getVmUuid(),
            alloc.getOwnerUserId(), alloc.getOwnerUsername(),
            nz(alloc.getVcpus()), nz(alloc.getMemoryMb()), nz(alloc.getDiskGb()),
            alloc.getAssignedBy(), iso(alloc.getAssignedAt()), true
        );
    }

    // ==================== 额度申请与审批 ====================

    @Transactional
    public List<TeamVmQuotaRequest> listRequests(Long teamId, SysUser viewer) {
        requireTeamEdition();
        TeamRole role = teamService.getUserRoleInTeam(teamId, viewer.getId())
            .or(() -> teamService.getArchivedRole(teamId, viewer.getId()))
            .orElseThrow(() -> new BizException(403, "你无权查看这个团队的虚拟机额度申请"));
        requestRepo.expireOverdue(teamId, Instant.now());
        if (role == TeamRole.ADMIN || role == TeamRole.READONLY) {
            return requestRepo.findByTeamIdOrderByCreatedAtDesc(teamId);
        }
        return requestRepo.findByTeamIdAndApplicantIdOrderByCreatedAtDesc(teamId, viewer.getId());
    }

    @Transactional
    public long pendingRequestCount(Long teamId, SysUser viewer) {
        requireTeamEdition();
        TeamRole role = requireActiveRole(teamId, viewer.getId());
        if (role != TeamRole.ADMIN) return 0L;
        requestRepo.expireOverdue(teamId, Instant.now());
        return requestRepo.findByTeamIdOrderByCreatedAtDesc(teamId).stream()
            .filter(r -> TeamVmQuotaRequest.STATUS_PENDING.equals(r.getStatus())
                && !Objects.equals(r.getApplicantId(), viewer.getId()))
            .count();
    }

    @Transactional
    public TeamVmQuotaRequest submitRequest(Long teamId,
                                            int requestedVms, int requestedVcpus,
                                            int requestedMemoryMb, int requestedDiskGb,
                                            String reason, SysUser applicant) {
        requireTeamEdition();
        Team team = teamService.lockActiveTeam(teamId);
        TeamRole role = requireActiveRole(teamId, applicant.getId());
        if (role == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能发起虚拟机额度申请");
        }
        validateQuotaBounds(requestedVms, requestedVcpus, requestedMemoryMb, requestedDiskGb, true);
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw new BizException(400, "请填写申请理由，审批人需要据此评估资源需求");
        }
        if (why.length() > MAX_REASON_LEN) {
            throw new BizException(400, "申请理由最长 " + MAX_REASON_LEN + " 字");
        }

        Instant now = Instant.now();
        requestRepo.expireOverdue(teamId, now);
        if (requestRepo.existsByTeamIdAndApplicantIdAndStatus(teamId, applicant.getId(), TeamVmQuotaRequest.STATUS_PENDING)) {
            throw new BizException(409, "你已有一条待审批的虚拟机额度申请，请等待处理或撤回后重新提交");
        }

        TeamVmQuota current = quotaRepo.findByTeamIdAndUserId(teamId, applicant.getId()).orElse(null);
        int curVms = current == null ? 0 : nz(current.getMaxVms());
        int curVcpus = current == null ? 0 : nz(current.getMaxVcpus());
        int curMem = current == null ? 0 : nz(current.getMaxMemoryMb());
        int curDisk = current == null ? 0 : nz(current.getMaxDiskGb());
        if (current != null && requestedVms == curVms && requestedVcpus == curVcpus
            && requestedMemoryMb == curMem && requestedDiskGb == curDisk) {
            throw new BizException(400, "申请的目标额度与当前额度一致，无需重复申请");
        }

        TeamVmQuotaRequest req = new TeamVmQuotaRequest();
        req.setTeamId(teamId);
        req.setApplicantId(applicant.getId());
        req.setApplicantName(applicant.getUsername());
        req.setCurrentVms(curVms);
        req.setCurrentVcpus(curVcpus);
        req.setCurrentMemoryMb(curMem);
        req.setCurrentDiskGb(curDisk);
        req.setRequestedVms(requestedVms);
        req.setRequestedVcpus(requestedVcpus);
        req.setRequestedMemoryMb(requestedMemoryMb);
        req.setRequestedDiskGb(requestedDiskGb);
        req.setReason(why);
        req.setStatus(TeamVmQuotaRequest.STATUS_PENDING);
        req.setExpiresAt(now.plus(REQUEST_TTL));
        TeamVmQuotaRequest saved = requestRepo.save(req);

        for (TeamMember m : memberRepo.findByTeamId(teamId)) {
            if (m.getRole() == TeamRole.ADMIN && !Objects.equals(m.getUserId(), applicant.getId())) {
                notices.pushTeamText(m.getUserId(), teamId, "新的虚拟机额度申请",
                    applicant.getUsername() + " 在团队「" + team.getName() + "」申请虚拟机额度："
                        + formatQuota(requestedVms, requestedVcpus, requestedMemoryMb, requestedDiskGb)
                        + "\n理由：" + why,
                    AppNotice.TYPE_TEAM_APPROVAL, "REQUESTED", "QUOTA", saved.getId(), applicant.getId());
            }
        }
        return saved;
    }

    @Transactional
    public TeamVmQuotaRequest approveRequest(Long teamId, Long requestId, String note, SysUser reviewer) {
        return approveRequest(teamId, requestId, note, reviewer, null);
    }

    @Transactional
    public TeamVmQuotaRequest approveRequest(Long teamId, Long requestId, String note, SysUser reviewer, Runnable policyCheck) {
        requireTeamEdition();
        Team team = teamService.lockActiveTeam(teamId);
        if (policyCheck != null) policyCheck.run();
        SysUser currentReviewer = requireEnabledUser(reviewer.getId(), "你的账号状态已变化，不能审批");
        requireAdmin(teamId, currentReviewer.getId(), "只有团队管理员可以审批虚拟机额度申请");

        TeamVmQuotaRequest req = requireRequestInTeam(teamId, requestId);
        if (Objects.equals(req.getApplicantId(), currentReviewer.getId())) {
            throw new BizException(403, "不能审批自己发起的额度申请，需要另一名管理员处理");
        }
        Instant now = Instant.now();
        if (!TeamVmQuotaRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了");
        }
        if (req.getExpiresAt() != null && !req.getExpiresAt().isAfter(now)) {
            req.setStatus(TeamVmQuotaRequest.STATUS_EXPIRED);
            requestRepo.save(req);
            throw new BizException(400, "这条申请已超过有效期，需要申请人重新提交");
        }

        SysUser applicant = requireEnabledUser(req.getApplicantId(), "申请人的账号已不可用，无法批准");
        TeamRole applicantRole = teamService.getUserRoleInTeam(teamId, applicant.getId()).orElse(null);
        if (applicantRole != TeamRole.ADMIN && applicantRole != TeamRole.OPERATOR) {
            throw new BizException(400, "申请人已不是团队运维成员或管理员，无法批准");
        }

        TeamVmQuota quota = quotaRepo.findByTeamIdAndUserId(teamId, applicant.getId()).orElseGet(() -> {
            TeamVmQuota q = new TeamVmQuota();
            q.setTeamId(teamId);
            q.setUserId(applicant.getId());
            return q;
        });
        quota.setMaxVms(req.getRequestedVms());
        quota.setMaxVcpus(req.getRequestedVcpus());
        quota.setMaxMemoryMb(req.getRequestedMemoryMb());
        quota.setMaxDiskGb(req.getRequestedDiskGb());
        quota.setUpdatedBy(currentReviewer.getUsername());
        quotaRepo.save(quota);

        req.setStatus(TeamVmQuotaRequest.STATUS_APPROVED);
        req.setReviewerId(currentReviewer.getId());
        req.setReviewerName(currentReviewer.getUsername());
        req.setReviewedAt(now);
        req.setReviewNote(truncate(note, MAX_REASON_LEN));
        TeamVmQuotaRequest saved = requestRepo.save(req);

        notices.pushTeamText(applicant.getId(), teamId, "虚拟机额度申请已批准",
            currentReviewer.getUsername() + " 已批准你在团队「" + team.getName() + "」的虚拟机额度申请，最新额度："
                + formatQuota(req.getRequestedVms(), req.getRequestedVcpus(), req.getRequestedMemoryMb(), req.getRequestedDiskGb())
                + (saved.getReviewNote() != null ? "\n审批意见：" + saved.getReviewNote() : ""),
            AppNotice.TYPE_TEAM_APPROVAL, "APPROVED", "QUOTA", req.getId(), req.getReviewerId());
        return saved;
    }

    @Transactional
    public TeamVmQuotaRequest rejectRequest(Long teamId, Long requestId, String note, SysUser reviewer) {
        requireTeamEdition();
        Team team = teamService.lockActiveTeam(teamId);
        SysUser currentReviewer = requireEnabledUser(reviewer.getId(), "你的账号状态已变化，不能审批");
        requireAdmin(teamId, currentReviewer.getId(), "只有团队管理员可以拒绝虚拟机额度申请");

        TeamVmQuotaRequest req = requireRequestInTeam(teamId, requestId);
        if (Objects.equals(req.getApplicantId(), currentReviewer.getId())) {
            throw new BizException(403, "不能审批自己发起的申请，可以点击撤回");
        }
        Instant now = Instant.now();
        if (!TeamVmQuotaRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了");
        }
        if (req.getExpiresAt() != null && !req.getExpiresAt().isAfter(now)) {
            req.setStatus(TeamVmQuotaRequest.STATUS_EXPIRED);
            requestRepo.save(req);
            throw new BizException(400, "这条申请已超过有效期");
        }

        req.setStatus(TeamVmQuotaRequest.STATUS_REJECTED);
        req.setReviewerId(currentReviewer.getId());
        req.setReviewerName(currentReviewer.getUsername());
        req.setReviewedAt(now);
        req.setReviewNote(truncate(note, MAX_REASON_LEN));
        TeamVmQuotaRequest saved = requestRepo.save(req);

        if (teamService.isTeamMember(teamId, req.getApplicantId())) {
            notices.pushTeamText(req.getApplicantId(), teamId, "虚拟机额度申请已拒绝",
                currentReviewer.getUsername() + " 拒绝了你在团队「" + team.getName() + "」的虚拟机额度申请"
                    + (saved.getReviewNote() != null ? "：" + saved.getReviewNote() : "。"),
                AppNotice.TYPE_TEAM_APPROVAL, "REJECTED", "QUOTA", req.getId(), req.getReviewerId());
        }
        return saved;
    }

    @Transactional
    public TeamVmQuotaRequest cancelRequest(Long teamId, Long requestId, SysUser actor) {
        requireTeamEdition();
        teamService.lockActiveTeam(teamId);
        TeamVmQuotaRequest req = requireRequestInTeam(teamId, requestId);
        if (!Objects.equals(req.getApplicantId(), actor.getId())) {
            throw new BizException(403, "只有申请人自己可以撤回申请");
        }
        if (!TeamVmQuotaRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了，不能撤回");
        }
        req.setStatus(TeamVmQuotaRequest.STATUS_CANCELED);
        return requestRepo.save(req);
    }

    // ==================== VmService 硬校验与台账同步钩子 ====================

    /** 每次读取宿主机虚拟机列表后，同步该宿主机在团队内的台账规格与存量记录。 */
    @Transactional
    public void syncHostOverview(Host host, List<VmModels.VmItem> liveItems) {
        if (!isTeamGovernanceActive(host) || liveItems == null) return;
        Long teamId = host.getTeamId();
        cleanupStaleReservations();

        Map<String, TeamVmAllocation> existingByName = allocRepo.findByHostId(host.getId()).stream()
            .collect(Collectors.toMap(TeamVmAllocation::getVmName, a -> a, (a, b) -> a));

        Set<String> liveNames = new HashSet<>();
        for (VmModels.VmItem item : liveItems) {
            if (item == null || item.name() == null || item.name().isBlank()) continue;
            liveNames.add(item.name());
            // 枚举确认了名字，但 dominfo 失败时不能用默认规格覆盖台账。
            if (item.vcpus() <= 0 || item.memoryKb() <= 0) continue;
            TeamVmAllocation row = existingByName.get(item.name());
            if (row == null) {
                row = new TeamVmAllocation();
                row.setTeamId(teamId);
                row.setHostId(host.getId());
                row.setVmName(item.name());
                row.setDiskGb(0);
            }
            row.setTeamId(teamId);
            row.setVmUuid(item.uuid() != null && !item.uuid().isBlank() ? item.uuid() : row.getVmUuid());
            row.setVcpus(item.vcpus());
            row.setMemoryMb(Math.max(128, (int) Math.round(item.memoryKb() / 1024.0)));
            row.setState(TeamVmAllocation.STATE_ACTIVE);
            allocRepo.save(row);
        }

        if (liveNames.isEmpty()) {
            allocRepo.deleteAllActiveOnHost(host.getId());
        } else {
            allocRepo.deleteMissingOnHost(host.getId(), liveNames);
        }
    }

    /** 创建虚拟机前：锁团队、校验成员额度并预占台账（不跨 SSH 持有事务）。 */
    @Transactional
    public CreateReservation reserveForCreate(Host host, String vmName, int vcpus, int memoryMb, int diskGb,
                                              Long requestedOwnerUserId, String operatorUsername) {
        if (!isTeamGovernanceActive(host)) return null;
        Long teamId = host.getTeamId();
        teamService.lockActiveTeam(teamId);
        cleanupStaleReservations();

        SysUser operator = requireOperatorByUsername(operatorUsername);
        TeamRole operatorRole = requireActiveRole(teamId, operator.getId());
        if (operatorRole == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能创建虚拟机");
        }

        SysUser owner;
        TeamRole ownerRole = null;
        if (operatorRole == TeamRole.OPERATOR) {
            if (requestedOwnerUserId != null && !Objects.equals(requestedOwnerUserId, operator.getId())) {
                throw new BizException(403, "只有团队管理员可以将新建虚拟机分配给其他成员");
            }
            owner = operator;
            ownerRole = TeamRole.OPERATOR;
        } else {
            if (requestedOwnerUserId == null) {
                owner = operator;
                ownerRole = TeamRole.ADMIN;
            } else if (requestedOwnerUserId == 0L) {
                owner = null;
            } else {
                ownerRole = teamService.getUserRoleInTeam(teamId, requestedOwnerUserId)
                    .orElseThrow(() -> new BizException(400, "所选归属成员不属于当前团队"));
                if (ownerRole == TeamRole.READONLY) {
                    throw new BizException(400, "不能将虚拟机分配给只读成员");
                }
                owner = requireEnabledUser(requestedOwnerUserId, "所选归属成员账号不可用");
            }
        }

        if (owner != null) {
            enforceQuotaDelta(teamId, owner.getId(), ownerRole, 1, vcpus, memoryMb, diskGb);
        }

        Optional<TeamVmAllocation> existingOpt = allocRepo.findByHostIdAndVmName(host.getId(), vmName);
        if (existingOpt.isPresent() && TeamVmAllocation.STATE_RESERVING.equals(existingOpt.get().getState())) {
            throw new BizException(409, "同名虚拟机正在创建中，请稍后重试");
        }

        TeamVmAllocation row = existingOpt.orElseGet(TeamVmAllocation::new);
        boolean hadPrevious = existingOpt.isPresent();
        Long prevTeamId = hadPrevious ? row.getTeamId() : null;
        Long prevOwnerId = hadPrevious ? row.getOwnerUserId() : null;
        String prevOwnerName = hadPrevious ? row.getOwnerUsername() : null;
        int prevVcpus = hadPrevious ? nz(row.getVcpus()) : 1;
        int prevMem = hadPrevious ? nz(row.getMemoryMb()) : 512;
        int prevDisk = hadPrevious ? nz(row.getDiskGb()) : 0;
        String prevUuid = hadPrevious ? row.getVmUuid() : null;
        String prevAssignedBy = hadPrevious ? row.getAssignedBy() : null;
        Instant prevAssignedAt = hadPrevious ? row.getAssignedAt() : null;

        row.setTeamId(teamId);
        row.setHostId(host.getId());
        row.setVmName(vmName);
        row.setOwnerUserId(owner != null ? owner.getId() : null);
        row.setOwnerUsername(owner != null ? owner.getUsername() : null);
        row.setVcpus(vcpus);
        row.setMemoryMb(memoryMb);
        row.setDiskGb(diskGb);
        row.setState(TeamVmAllocation.STATE_RESERVING);
        row.setAssignedBy(operator.getUsername());
        row.setAssignedAt(Instant.now());
        row = allocRepo.save(row);

        return new CreateReservation(
            row.getId(), hadPrevious, prevTeamId, prevOwnerId, prevOwnerName,
            prevVcpus, prevMem, prevDisk, prevUuid, prevAssignedBy, prevAssignedAt
        );
    }

    @Transactional
    public void confirmCreate(CreateReservation reservation) {
        if (reservation == null) return;
        allocRepo.findById(reservation.allocationId()).ifPresent(row -> {
            row.setState(TeamVmAllocation.STATE_ACTIVE);
            allocRepo.save(row);
        });
    }

    @Transactional
    public void releaseReservation(CreateReservation reservation) {
        if (reservation == null) return;
        allocRepo.findById(reservation.allocationId()).ifPresent(row -> {
            if (reservation.hadPrevious()) {
                row.setTeamId(reservation.previousTeamId());
                row.setOwnerUserId(reservation.previousOwnerId());
                row.setOwnerUsername(reservation.previousOwnerName());
                row.setVcpus(reservation.previousVcpus());
                row.setMemoryMb(reservation.previousMemoryMb());
                row.setDiskGb(reservation.previousDiskGb());
                row.setVmUuid(reservation.previousUuid());
                row.setAssignedBy(reservation.previousAssignedBy());
                row.setAssignedAt(reservation.previousAssignedAt());
                row.setState(TeamVmAllocation.STATE_ACTIVE);
                allocRepo.save(row);
            } else {
                allocRepo.delete(row);
            }
        });
    }

    /** 调整 CPU / 内存前：校验归属权限与增量额度并先记录目标值，SSH 失败时回滚。 */
    @Transactional
    public SpecChange beginConfigUpdate(Host host, String vmName, int newVcpus, int newMemoryMb,
                                        String operatorUsername) {
        if (!isTeamGovernanceActive(host)) return null;
        Long teamId = host.getTeamId();
        teamService.lockActiveTeam(teamId);
        cleanupStaleReservations();

        SysUser operator = requireOperatorByUsername(operatorUsername);
        TeamRole operatorRole = requireActiveRole(teamId, operator.getId());
        TeamVmAllocation row = requireOperableAllocation(host, vmName, operator, operatorRole, true);

        boolean createdNew = row.getId() == null;
        int oldVcpus = createdNew ? 0 : nz(row.getVcpus());
        int oldMem = createdNew ? 0 : nz(row.getMemoryMb());
        int oldDisk = createdNew ? 0 : nz(row.getDiskGb());

        int addVcpus = Math.max(0, newVcpus - oldVcpus);
        int addMem = Math.max(0, newMemoryMb - oldMem);
        if ((addVcpus > 0 || addMem > 0) && row.getOwnerUserId() != null) {
            TeamRole ownerRole = teamService.getUserRoleInTeam(teamId, row.getOwnerUserId()).orElse(TeamRole.OPERATOR);
            enforceQuotaDelta(teamId, row.getOwnerUserId(), ownerRole, 0, addVcpus, addMem, 0);
        }

        row.setVcpus(newVcpus);
        row.setMemoryMb(newMemoryMb);
        row.setState(TeamVmAllocation.STATE_ACTIVE);
        row = allocRepo.save(row);
        return new SpecChange(row.getId(), createdNew, oldVcpus, oldMem, oldDisk);
    }

    /** 磁盘扩容前：校验归属权限与磁盘增量额度并先记录目标值，SSH 失败时回滚。 */
    @Transactional
    public SpecChange beginDiskResize(Host host, String vmName, int targetDiskGb, String operatorUsername) {
        if (!isTeamGovernanceActive(host)) return null;
        Long teamId = host.getTeamId();
        teamService.lockActiveTeam(teamId);
        cleanupStaleReservations();

        SysUser operator = requireOperatorByUsername(operatorUsername);
        TeamRole operatorRole = requireActiveRole(teamId, operator.getId());
        TeamVmAllocation row = requireOperableAllocation(host, vmName, operator, operatorRole, true);

        boolean createdNew = row.getId() == null;
        int oldVcpus = createdNew ? nz(row.getVcpus()) : nz(row.getVcpus());
        int oldMem = createdNew ? nz(row.getMemoryMb()) : nz(row.getMemoryMb());
        int oldDisk = createdNew ? 0 : nz(row.getDiskGb());

        int nextDisk = Math.max(oldDisk, targetDiskGb);
        int addDisk = nextDisk - oldDisk;
        if (addDisk > 0 && row.getOwnerUserId() != null) {
            TeamRole ownerRole = teamService.getUserRoleInTeam(teamId, row.getOwnerUserId()).orElse(TeamRole.OPERATOR);
            enforceQuotaDelta(teamId, row.getOwnerUserId(), ownerRole, 0, 0, 0, addDisk);
        }

        row.setDiskGb(nextDisk);
        row.setState(TeamVmAllocation.STATE_ACTIVE);
        row = allocRepo.save(row);
        return new SpecChange(row.getId(), createdNew, oldVcpus, oldMem, oldDisk);
    }

    @Transactional
    public void rollbackChange(SpecChange change) {
        if (change == null) return;
        allocRepo.findById(change.allocationId()).ifPresent(row -> {
            if (change.createdNew()) {
                allocRepo.delete(row);
            } else {
                row.setVcpus(change.previousVcpus());
                row.setMemoryMb(change.previousMemoryMb());
                row.setDiskGb(change.previousDiskGb());
                allocRepo.save(row);
            }
        });
    }

    /** 校验成员是否有权对团队宿主机上的指定虚拟机执行变更/控制台/快照/启停/删除/改名。 */
    @Transactional(readOnly = true)
    public void assertCanOperateVm(Host host, String vmName, String operatorUsername) {
        if (!isTeamGovernanceActive(host)) return;
        Long teamId = host.getTeamId();
        SysUser operator = requireOperatorByUsername(operatorUsername);
        TeamRole role = requireActiveRole(teamId, operator.getId());
        if (role == TeamRole.ADMIN) return;
        if (role == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能操作虚拟机");
        }
        TeamVmAllocation alloc = allocRepo.findByHostIdAndVmName(host.getId(), vmName).orElse(null);
        if (alloc == null || alloc.getOwnerUserId() == null) {
            throw new BizException(403, "这台虚拟机尚未分配给你，请联系团队管理员分配后再操作");
        }
        if (!Objects.equals(alloc.getOwnerUserId(), operator.getId())) {
            String owner = alloc.getOwnerUsername() != null ? alloc.getOwnerUsername() : "其他成员";
            throw new BizException(403, "这台虚拟机归属「" + owner + "」，仅归属成员或团队管理员可操作");
        }
    }

    @Transactional
    public void onVmRemoved(Host host, String vmName) {
        if (!isTeamGovernanceActive(host)) return;
        allocRepo.findByHostIdAndVmName(host.getId(), vmName).ifPresent(allocRepo::delete);
    }

    @Transactional
    public void onVmRenamed(Host host, String oldName, String newName) {
        if (!isTeamGovernanceActive(host)) return;
        allocRepo.findByHostIdAndVmName(host.getId(), oldName).ifPresent(row -> {
            row.setVmName(newName);
            allocRepo.save(row);
        });
    }

    // ==================== 内部校验辅助 ====================

    private TeamVmAllocation requireOperableAllocation(Host host, String vmName, SysUser operator,
                                                       TeamRole role, boolean allowCreateForAdmin) {
        if (role == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能修改虚拟机");
        }
        TeamVmAllocation alloc = allocRepo.findByHostIdAndVmName(host.getId(), vmName).orElse(null);
        if (role == TeamRole.OPERATOR) {
            if (alloc == null || alloc.getOwnerUserId() == null) {
                throw new BizException(403, "这台虚拟机尚未分配给你，请联系团队管理员分配后再操作");
            }
            if (!Objects.equals(alloc.getOwnerUserId(), operator.getId())) {
                String owner = alloc.getOwnerUsername() != null ? alloc.getOwnerUsername() : "其他成员";
                throw new BizException(403, "这台虚拟机归属「" + owner + "」，仅归属成员或团队管理员可操作");
            }
            return alloc;
        }
        if (alloc == null && allowCreateForAdmin) {
            TeamVmAllocation fresh = new TeamVmAllocation();
            fresh.setTeamId(host.getTeamId());
            fresh.setHostId(host.getId());
            fresh.setVmName(vmName);
            fresh.setVcpus(1);
            fresh.setMemoryMb(512);
            fresh.setDiskGb(0);
            fresh.setState(TeamVmAllocation.STATE_ACTIVE);
            return fresh;
        }
        return alloc;
    }

    private void enforceQuotaDelta(Long teamId, Long userId, TeamRole role,
                                   int addVms, int addVcpus, int addMemoryMb, int addDiskGb) {
        TeamVmQuota quota = quotaRepo.findByTeamIdAndUserId(teamId, userId).orElse(null);
        if (quota == null) {
            if (role == TeamRole.ADMIN) {
                return; // 团队管理员未显式设限时默认不限额
            }
            throw new BizException(400, "当前团队尚未为您分配虚拟机额度，请先发起虚拟机额度申请或联系团队管理员配置");
        }

        Usage used = usageOfMember(teamId, userId);
        List<String> exceeded = new ArrayList<>();
        if (addVms > 0 && used.vms() + addVms > nz(quota.getMaxVms())) {
            exceeded.add("台数 " + (used.vms() + addVms) + "/" + nz(quota.getMaxVms()) + " 台");
        }
        if (addVcpus > 0 && used.vcpus() + addVcpus > nz(quota.getMaxVcpus())) {
            exceeded.add("vCPU " + (used.vcpus() + addVcpus) + "/" + nz(quota.getMaxVcpus()) + " 核");
        }
        if (addMemoryMb > 0 && used.memoryMb() + addMemoryMb > nz(quota.getMaxMemoryMb())) {
            exceeded.add("内存 " + formatMem(used.memoryMb() + addMemoryMb) + "/" + formatMem(nz(quota.getMaxMemoryMb())));
        }
        if (addDiskGb > 0 && used.diskGb() + addDiskGb > nz(quota.getMaxDiskGb())) {
            exceeded.add("磁盘 " + (used.diskGb() + addDiskGb) + "/" + nz(quota.getMaxDiskGb()) + " GiB");
        }
        if (!exceeded.isEmpty()) {
            throw new BizException(400, "超出已分配虚拟机额度（" + String.join("、", exceeded)
                + "），请调低规格或发起虚拟机额度申请");
        }
    }

    private Usage usageOfMember(Long teamId, Long userId) {
        Set<Long> activeHostIds = hostRepo.findByTeamIdInOrderByIdDesc(List.of(teamId)).stream()
            .map(Host::getId)
            .collect(Collectors.toSet());
        if (activeHostIds.isEmpty()) return new Usage(0, 0, 0, 0);
        int vms = 0, vcpus = 0, memMb = 0, diskGb = 0;
        for (TeamVmAllocation a : allocRepo.findByTeamIdAndOwnerUserId(teamId, userId)) {
            if (!activeHostIds.contains(a.getHostId())) continue;
            vms++;
            vcpus += nz(a.getVcpus());
            memMb += nz(a.getMemoryMb());
            diskGb += nz(a.getDiskGb());
        }
        return new Usage(vms, vcpus, memMb, diskGb);
    }

    private Map<Long, Usage> aggregateUsage(List<TeamVmAllocation> allocations) {
        Map<Long, int[]> sums = new HashMap<>();
        for (TeamVmAllocation a : allocations) {
            if (a.getOwnerUserId() == null) continue;
            int[] acc = sums.computeIfAbsent(a.getOwnerUserId(), k -> new int[4]);
            acc[0] += 1;
            acc[1] += nz(a.getVcpus());
            acc[2] += nz(a.getMemoryMb());
            acc[3] += nz(a.getDiskGb());
        }
        Map<Long, Usage> out = new HashMap<>();
        sums.forEach((uid, acc) -> out.put(uid, new Usage(acc[0], acc[1], acc[2], acc[3])));
        return out;
    }

    private MemberQuotaView toMemberQuotaView(TeamMember m, SysUser user, TeamVmQuota q, Usage used) {
        boolean configured = q != null;
        boolean unlimited = !configured && m.getRole() == TeamRole.ADMIN;
        return new MemberQuotaView(
            m.getUserId(),
            user != null ? user.getUsername() : ("用户 #" + m.getUserId()),
            user != null ? user.getNickname() : null,
            m.getRole().name(),
            configured,
            unlimited,
            configured ? nz(q.getMaxVms()) : 0,
            configured ? nz(q.getMaxVcpus()) : 0,
            configured ? nz(q.getMaxMemoryMb()) : 0,
            configured ? nz(q.getMaxDiskGb()) : 0,
            used.vms(), used.vcpus(), used.memoryMb(), used.diskGb(),
            configured ? q.getUpdatedBy() : null,
            configured ? iso(q.getUpdatedAt()) : null
        );
    }

    private void cleanupStaleReservations() {
        allocRepo.deleteExpiredReservations(Instant.now().minus(RESERVATION_TTL));
    }

    private TeamRole requireActiveRole(Long teamId, Long userId) {
        return teamService.getUserRoleInTeam(teamId, userId)
            .orElseThrow(() -> new BizException(403, "你不是这个团队的成员"));
    }

    private void requireAdmin(Long teamId, Long userId, String message) {
        if (requireActiveRole(teamId, userId) != TeamRole.ADMIN) {
            throw new BizException(403, message);
        }
    }

    private SysUser requireOperatorByUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new BizException(403, "找不到操作者账号");
        }
        SysUser user = userRepo.findByUsername(username)
            .orElseThrow(() -> new BizException(403, "找不到操作者账号"));
        if (!Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(403, "操作者账号已停用");
        }
        return user;
    }

    private SysUser requireEnabledUser(Long userId, String message) {
        SysUser user = userRepo.findById(userId).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(400, message);
        }
        return user;
    }

    private TeamVmQuotaRequest requireRequestInTeam(Long teamId, Long requestId) {
        TeamVmQuotaRequest req = requestRepo.findById(requestId)
            .orElseThrow(() -> new BizException(404, "虚拟机额度申请不存在"));
        if (!Objects.equals(req.getTeamId(), teamId)) {
            throw new BizException(404, "虚拟机额度申请不存在");
        }
        return req;
    }

    private static void validateQuotaBounds(int vms, int vcpus, int memMb, int diskGb, boolean positiveRequired) {
        int minVms = positiveRequired ? 1 : 0;
        int minVcpus = positiveRequired ? 1 : 0;
        int minMem = positiveRequired ? 128 : 0;
        int minDisk = positiveRequired ? 1 : 0;
        if (vms < minVms || vms > MAX_VMS_BOUND) {
            throw new BizException(400, "虚拟机台数额度须在 " + minVms + "~" + MAX_VMS_BOUND + " 之间");
        }
        if (vcpus < minVcpus || vcpus > MAX_VCPUS_BOUND) {
            throw new BizException(400, "vCPU 额度须在 " + minVcpus + "~" + MAX_VCPUS_BOUND + " 核之间");
        }
        if (memMb < minMem || memMb > MAX_MEMORY_MB_BOUND) {
            throw new BizException(400, "内存额度须在 " + minMem + "~" + MAX_MEMORY_MB_BOUND + " MiB 之间");
        }
        if (diskGb < minDisk || diskGb > MAX_DISK_GB_BOUND) {
            throw new BizException(400, "磁盘额度须在 " + minDisk + "~" + MAX_DISK_GB_BOUND + " GiB 之间");
        }
    }

    private static int roleRank(String role) {
        return switch (role == null ? "" : role) {
            case "ADMIN" -> 0;
            case "OPERATOR" -> 1;
            default -> 2;
        };
    }

    private static String formatQuota(int vms, int vcpus, int memMb, int diskGb) {
        return vms + " 台 / " + vcpus + " vCPU / " + formatMem(memMb) + " 内存 / " + diskGb + " GiB 磁盘";
    }

    private static String formatMem(int memMb) {
        if (memMb >= 1024 && memMb % 1024 == 0) return (memMb / 1024) + " GiB";
        if (memMb >= 1024) return String.format(java.util.Locale.ROOT, "%.1f GiB", memMb / 1024.0);
        return memMb + " MiB";
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String iso(Instant i) {
        return i == null ? null : i.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        String trimmed = s.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
