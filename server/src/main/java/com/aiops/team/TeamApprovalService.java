package com.aiops.team;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.agent.TaskMode;
import com.aiops.common.BizException;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.notice.AppNotice;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 团队高危操作审批：申请、审批、执行。
 *
 * <p>核心约束（和「部署授权」是两件事，别混）：
 * <ul>
 *   <li>只有团队成员能对团队主机提申请；READONLY 不能提，也不能审批。</li>
 *   <li>审批人必须是同一团队的另一名管理员 —— 不能自己批自己，这是「双人审批」的全部意义。</li>
 *   <li>批准那一刻由平台真实执行命令，并把结果写进审批记录与命令审计；
 *       审批通过但执行失败时记录里保留失败原因，不谎报成功。</li>
 *   <li>申请自带有效期（默认 24 小时），过期后不能再批准。</li>
 * </ul>
 *
 * <p>为什么执行走 {@link SshExecutor} 而不是手工拼 iptables 之类：
 * 命令是申请人写的原文，审批人看到的就是要执行的，不能再二次解释。
 */
@Service
public class TeamApprovalService {
    private static final Logger log = LoggerFactory.getLogger(TeamApprovalService.class);

    /** 申请默认有效期：超过这个时间还没人处理就作废，避免「三天后突然执行一条旧命令」。 */
    static final Duration DEFAULT_TTL = Duration.ofHours(24);
    /** 申请理由与审批意见的长度上限，和数据库列一致。 */
    private static final int MAX_REASON = 500;

    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.team.work.WorkLedger work;
    private final TeamApprovalRepository repo;
    private final TeamMemberRepository memberRepo;
    private final TeamService teamService;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final NoticeService notices;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DistributedLeaseService leases;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.aiops.gateway.GatewayHomePush> homePush;

    public TeamApprovalService(TeamApprovalRepository repo, TeamMemberRepository memberRepo,
                               TeamService teamService, HostService hostService,
                               SshExecutor ssh, CommandGuard guard, AuditQueryService audit,
                               NoticeService notices, UserRepositories.UserRepo userRepo) {
        this.repo = repo;
        this.memberRepo = memberRepo;
        this.teamService = teamService;
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.notices = notices;
        this.userRepo = userRepo;
    }

    // ==================== 查询 ====================

    /**
     * 当前用户能看到的审批列表。
     *
     * <p>管理员看到整个团队（待我审批 + 已处理），运维只看自己的申请，
     * 只读成员能看全部记录但不能操作 —— 和侧栏菜单的角色差异保持一致。
     */
    @Transactional(readOnly = true)
    public List<TeamApproval> list(Long teamId, SysUser viewer) {
        TeamRole role = teamService.getUserRoleInTeam(teamId, viewer.getId())
            .or(() -> teamService.getArchivedRole(teamId, viewer.getId()))
            .orElseThrow(() -> new BizException(403, "你无权查看这个团队的审批记录"));
        if (role == TeamRole.ADMIN || role == TeamRole.READONLY) {
            return repo.findByTeamIdOrderByCreatedAtDesc(teamId);
        }
        // 运维：自己提的申请 + 团队里已处理的记录（能看见结论，方便对账）
        List<TeamApproval> mine = repo.findByApplicantIdOrderByCreatedAtDesc(viewer.getId());
        return mine.stream().filter(a -> a.getTeamId().equals(teamId)).toList();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public long pendingCount(Long teamId, SysUser viewer) {
        TeamRole role = requireMember(teamId, viewer.getId());
        if (role != TeamRole.ADMIN) {
            return 0;
        }
        expireOverdue(teamId);
        return repo.countByTeamIdAndStatus(teamId, TeamApproval.STATUS_PENDING);
    }

    // ==================== 申请 ====================

    @Transactional
    public TeamApproval submit(Long teamId, Long hostId, String command, String reason,
                               SysUser applicant) {
        return submit(teamId, hostId, command, reason, applicant, null);
    }

    @Transactional
    public TeamApproval submit(Long teamId, Long hostId, String command, String reason,
                               SysUser applicant, Long changeId) {
        teamService.lockActiveTeam(teamId);
        TeamRole role = requireMember(teamId, applicant.getId());
        if (role == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能发起操作申请");
        }
        String cmd = command == null ? "" : command.trim();
        if (cmd.isEmpty()) {
            throw new BizException(400, "命令不能为空");
        }
        if (cmd.length() > 2000) {
            throw new BizException(400, "命令最长 2000 字符");
        }
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw new BizException(400, "请填写申请理由，审批人需要知道为什么要执行这条命令");
        }
        if (why.length() > MAX_REASON) {
            throw new BizException(400, "申请理由最长 " + MAX_REASON + " 字");
        }

        Host host = hostService.require(hostId);
        // 主机必须属于这个团队：否则等于借团队的审批通道去改别的团队的机器
        if (host.getTeamId() == null || !host.getTeamId().equals(teamId)) {
            throw new BizException(400, "这台主机不属于该团队，不能在团队里申请执行");
        }
        hostService.assertCanUse(host, applicant.getUsername());

        // 风险和审批人看到的一致：直接用护栏的判定，不自己另立一套标准
        CommandGuard.GuardDecision decision = guard.check(cmd, CommandAudit.SOURCE_MANUAL, TaskMode.DEPLOY);
        if (decision.hardBlocked()) {
            throw new BizException(400, "这条命令被硬性禁止，审批也不能执行：" + decision.getReason());
        }

        TeamApproval a = new TeamApproval();
        a.setTeamId(teamId);
        a.setApplicantId(applicant.getId());
        a.setApplicantName(applicant.getUsername());
        a.setHostId(host.getId());
        a.setHostName(host.getName());
        a.setCommand(cmd);
        a.setReason(why);
        a.setRisk(riskOf(decision));
        a.setRiskReason(truncate(decision.getReason(), 255));
        a.setStatus(TeamApproval.STATUS_PENDING);
        a.setExpiresAt(Instant.now().plus(DEFAULT_TTL));
        TeamApproval saved = repo.save(a);
        if (work != null) work.onSubmission(saved, changeId, applicant, role == TeamRole.ADMIN);

        // 通知同团队的其他管理员：待审批角标靠这条通知亮起来
        for (TeamMember m : memberRepo.findByTeamId(teamId)) {
            if (m.getRole() == TeamRole.ADMIN && !m.getUserId().equals(applicant.getId())) {
                notices.pushTeamText(m.getUserId(), teamId, "新的高危操作申请 #T" + saved.getId(),
                    applicant.getUsername() + " 申请在「" + host.getName() + "」上执行：\n" + cmd
                        + "\n理由：" + why, AppNotice.TYPE_TEAM_APPROVAL, "REQUESTED", "COMMAND", saved.getId(), applicant.getId());
                if (homePush != null) {
                    homePush.ifAvailable(p -> p.pushTeamApproval(m.getUserId(), saved));
                }
            }
        }
        return saved;
    }

    // ==================== 审批 ====================

    /**
     * 批准并立即执行。
     *
     * <p>执行失败的记录保留在库里：审批人点下去之后发生了什么，必须能查。
     *
     * <p>刻意用 {@code NOT_SUPPORTED}：执行含 SSH 网络等待，不能挂在长事务里，
     * 也不能让外层事务的旧实体在提交时把 CAS 占用结果覆写掉。
     * 「占用」由 {@code claimPending} 的条件更新独立提交，之后任何失败都不会
     * 让这条申请回到 PENDING 被第二个人再执行一遍。
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TeamApproval approve(Long id, String note, SysUser reviewer) {
        return approve(id, note, reviewer, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TeamApproval approve(Long id, String note, SysUser reviewer, Long policyRevision) {
        TeamApproval a = require(id);
        TeamRole role = requireMember(a.getTeamId(), reviewer.getId());
        if (role != TeamRole.ADMIN) {
            throw new BizException(403, "只有团队管理员可以审批");
        }
        if (a.getApplicantId().equals(reviewer.getId())) {
            throw new BizException(403, "不能审批自己发起的申请，需要另一名管理员处理");
        }
        Instant now = Instant.now();
        if (!TeamApproval.STATUS_PENDING.equals(a.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了");
        }
        if (a.getExpiresAt() != null && !a.getExpiresAt().isAfter(now)) {
            // 过期也用条件更新落终态：拿旧 PENDING 实体 save 会把并发批下来的占用覆盖掉
            if (repo.changePending(id, TeamApproval.STATUS_EXPIRED, now) != 1) {
                throw new BizException(409, "这条申请已被其他管理员处理，请刷新后重试");
            }
            throw new BizException(400, "这条申请已超过有效期，需要申请人重新提交");
        }

        // 审批页可能开了很久：身份、账号状态、团队关系、主机归属都要按当前数据重新核一遍
        SysUser currentReviewer = userRepo.findById(reviewer.getId()).orElse(null);
        if (currentReviewer == null || currentReviewer.getStatus() == null
            || currentReviewer.getStatus() != 1) {
            throw new BizException(403, "你的账号状态已变化，不能审批");
        }
        SysUser applicant = userRepo.findById(a.getApplicantId()).orElse(null);
        if (applicant == null || applicant.getStatus() == null || applicant.getStatus() != 1) {
            throw new BizException(400, "申请人的账号已不可用，这条申请不能执行");
        }
        TeamRole reviewerNow = requireMember(a.getTeamId(), currentReviewer.getId());
        if (reviewerNow != TeamRole.ADMIN) {
            throw new BizException(403, "你已经不是这个团队的管理员，不能审批");
        }
        TeamRole applicantNow = teamService.getUserRoleInTeam(a.getTeamId(), applicant.getId())
            .orElse(null);
        if (applicantNow != TeamRole.ADMIN && applicantNow != TeamRole.OPERATOR) {
            throw new BizException(400, "申请人已不是团队运维成员或管理员，这条申请不能执行");
        }

        Host host = hostService.require(a.getHostId());
        if (host.getTeamId() == null || !host.getTeamId().equals(a.getTeamId())) {
            throw new BizException(400, "这台主机已不属于该团队，这条申请不能执行");
        }
        hostService.assertCanUse(host, applicant.getUsername());
        hostService.assertCanUse(host, currentReviewer.getUsername());

        // 提交时挡过硬禁止，但数据可能变：执行前再挡一次，否则等于绕过护栏
        CommandGuard.GuardDecision decision = guard.check(a.getCommand(), CommandAudit.SOURCE_MANUAL, TaskMode.DEPLOY);
        if (decision.hardBlocked()) {
            throw new BizException(400, "这条命令被硬性禁止，审批也不能执行：" + decision.getReason());
        }

        if (policyRevision != null) {
            var current = applicantNow == TeamRole.OPERATOR
                    ? CommandGuard.checkTeamOperatorTakeover(a.getCommand(), decision) : decision;
            if (current.hardBlocked() || current.requiresExplicitApproval()
                    || !Objects.equals(a.getRisk(), riskOf(current))) {
                throw new BizException(409, "当前命令风险或授权需要人工复核，未自动执行");
            }
        }
        if (leases == null) return executeApproved(a, currentReviewer, note, policyRevision, host, null);
        var lease = leases.reserveWork("approval:" + id)
            .orElseThrow(() -> new BizException(409, "这条申请正在处理，请刷新后重试"));
        try {
            return leases.runWhileOwned(lease, () -> executeApproved(a, currentReviewer, note, policyRevision, host, lease));
        } finally { leases.releaseWork(lease); }
    }

    private TeamApproval executeApproved(TeamApproval a, SysUser currentReviewer, String note, Long policyRevision,
                                         Host host, LeaseHandle lease) {
        Long id = a.getId();
        // 占用时重新取时间，避免审批复核过程中申请已过期。
        Instant claimAt = Instant.now();
        int claimed = policyRevision == null
            ? repo.claimPending(id, currentReviewer.getId(), currentReviewer.getUsername(), truncate(note, MAX_REASON), claimAt)
            : repo.claimPendingAtRevision(id, currentReviewer.getId(), currentReviewer.getUsername(), truncate(note, MAX_REASON), claimAt, policyRevision);
        if (claimed != 1) {
            if (policyRevision != null) throw new BizException(409, "审批策略或申请状态已变化，请重新评估");
            throw new BizException(409, "这条申请已被其他管理员处理，请刷新后重试");
        }
        // 占用已独立提交：从这里开始即使进程崩掉，申请也不会回到 PENDING
        a.setStatus(TeamApproval.STATUS_EXECUTING);
        a.setReviewerId(currentReviewer.getId());
        a.setReviewerName(currentReviewer.getUsername());
        a.setReviewedAt(claimAt);
        a.setReviewNote(truncate(note, MAX_REASON));

        String operator = currentReviewer.getUsername();
        int timeout;
        String password;
        try {
            timeout = ssh.defaultExecTimeoutSeconds();
            password = hostService.decryptPassword(host);
        } catch (RuntimeException e) {
            // 已经占用成功：不能停在 EXECUTING 让人一直以为还在跑，也不能当成可重试的失败
            a.setStatus(TeamApproval.STATUS_APPROVED);
            a.setExecError(truncate(AuditQueryService.sanitize(
                "准备失败，未发送命令：" + e.getMessage()), 500));
            return finish(a, host, operator, false, null, lease);
        }

        if (password == null) {
            // 已知没执行（口令解密失败）：审批动作本身已完成，记 APPROVED + 失败原因
            a.setStatus(TeamApproval.STATUS_APPROVED);
            a.setExecError("未发送命令：" + HostService.CREDENTIAL_BROKEN_HINT);
            a.setExecutedAt(Instant.now());
            return finish(a, host, operator, false, null, lease);
        }

        SshExecResult r = null;
        RuntimeException failure = null;
        if (lease != null) leases.requireWorkLease(lease);
        try {
            r = ssh.exec(host, password, a.getCommand(), timeout);
        } catch (RuntimeException e) {
            failure = e;
        }

        Integer exitCode = r == null ? null : r.exitCode();
        a.setExecutedAt(Instant.now());
        a.setExitCode(exitCode);
        // 输出可能带口令/密钥：入库前统一脱敏并截断（和命令审计同一套处理）
        String output = r == null ? null : mergeOutput(r.stdout(), r.stderr());
        a.setExecOutput(AuditQueryService.sanitize(output));

        if (failure != null || r == null || r.timedOut() || exitCode == null
            || (exitCode != null && exitCode < 0)) {
            // 命令到底跑没跑完说不清：记 UNKNOWN，不能当可重试失败退回 PENDING
            String err = failure != null
                ? "执行异常，结果未知：" + failure.getMessage()
                : r == null ? "连接主机失败，执行结果未知"
                : r.timedOut() ? "执行超时，结果未知"
                : exitCode == null ? "没有获得退出码，结果未知：" + (r.errorMessage() == null ? "连接中断" : r.errorMessage())
                : "连接中断，执行结果未知（退出码 " + exitCode + "）";
            a.setStatus(TeamApproval.STATUS_UNKNOWN);
            a.setExecError(truncate(AuditQueryService.sanitize(err), 500));
            return finish(a, host, operator, false, r, lease);
        }

        boolean ok = r.isSuccess();
        a.setStatus(TeamApproval.STATUS_APPROVED);
        if (!ok) {
            a.setExecError(truncate(AuditQueryService.sanitize(
                r.errorMessage() != null && !r.errorMessage().isBlank()
                    ? r.errorMessage() : "退出码 " + exitCode), 500));
        }
        return finish(a, host, operator, ok, r, lease);
    }

    /**
     * 终态先落库，再补审计与通知。
     *
     * <p>审计、通知都可能失败，但命令已经真实执行过：这两件事失败只能记 warn，
     * 不能反过来改变执行结果，也不能让调用方以为可以重试。
     */
    private TeamApproval finish(TeamApproval a, Host host, String operator, boolean ok,
                                SshExecResult r, LeaseHandle lease) {
        if (lease == null) repo.saveAndFlush(a);
        else leases.writeWhileOwned(lease, () -> repo.saveAndFlush(a));

        try {
            var entry = audit.recordWithTeam(host.getId(), a.getTeamId(), operator, "[审批 #" + a.getId() + " 申请人 #" + a.getApplicantId() + "] " + a.getCommand(), CommandAudit.SOURCE_MANUAL,
                ok, ok ? null : a.getExecError(),
                r == null ? null : r.exitCode(),
                r == null ? null : r.stdout(), r == null ? null : r.stderr(),
                r == null ? 0 : r.durationMs());
            if (work != null) work.onAudit(a, entry);
        } catch (RuntimeException e) {
            log.warn("审批 {} 写命令审计失败：{}", a.getId(), e.toString());
        }

        try {
            notifyResult(a, ok);
        } catch (RuntimeException e) {
            log.warn("审批 {} 发送结果通知失败：{}", a.getId(), e.toString());
        }
        return a;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TeamApproval reject(Long id, String note, SysUser reviewer) {
        TeamApproval a = require(id);
        TeamRole role = requireMember(a.getTeamId(), reviewer.getId());
        if (role != TeamRole.ADMIN) {
            throw new BizException(403, "只有团队管理员可以审批");
        }
        if (a.getApplicantId().equals(reviewer.getId())) {
            throw new BizException(403, "不能审批自己发起的申请，需要另一名管理员处理");
        }
        if (!TeamApproval.STATUS_PENDING.equals(a.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了");
        }
        // 和批准抢同一条记录：只有条件更新成功才算「我拒绝了」，不能无条件 save 覆盖
        Instant now = Instant.now();
        if (a.getExpiresAt() != null && !a.getExpiresAt().isAfter(now)) {
            repo.changePending(id, TeamApproval.STATUS_EXPIRED, now);
            throw new BizException(409, "申请已过期，请刷新列表");
        }
        if (repo.rejectPending(id, reviewer.getId(), reviewer.getUsername(), truncate(note, MAX_REASON), now) != 1) {
            throw new BizException(409, "这条申请已被其他管理员处理，请刷新后重试");
        }
        a = require(id);

        try {
            notices.pushTeamText(a.getApplicantId(), a.getTeamId(), "操作申请被拒绝",
                "「" + a.getHostName() + "」上的命令未获批准，没有执行：\n" + a.getCommand()
                    + (note != null && !note.isBlank() ? "\n原因：" + note : ""),
                AppNotice.TYPE_TEAM_APPROVAL, "REJECTED", "COMMAND", a.getId(), a.getReviewerId());
        } catch (RuntimeException e) {
            log.warn("审批 {} 发送拒绝通知失败：{}", a.getId(), e.toString());
        }
        return a;
    }

    /** 申请人撤回自己还没被处理的申请。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public TeamApproval cancel(Long id, SysUser applicant) {
        TeamApproval a = require(id);
        requireMember(a.getTeamId(), applicant.getId());
        if (!a.getApplicantId().equals(applicant.getId())) {
            throw new BizException(403, "只能撤回自己发起的申请");
        }
        if (!TeamApproval.STATUS_PENDING.equals(a.getStatus())) {
            throw new BizException(400, "这条申请已经处理过了，不能撤回");
        }
        if (repo.changePending(id, TeamApproval.STATUS_CANCELED, Instant.now()) != 1) {
            throw new BizException(409, "这条申请正在被审批，不能撤回了，请刷新后查看结果");
        }
        a.setStatus(TeamApproval.STATUS_CANCELED);
        repo.save(a);
        return a;
    }

    /**
     * 把已经超过有效期、仍停在 PENDING 的申请标成 EXPIRED。
     *
     * <p>没有定时任务：审批是低频操作，在读取列表和审批前顺手扫一遍就够，
     * 也省掉一个需要调度的后台线程。按团队扫，不会因为别人团队的历史数据拖慢本团队。
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public int expireOverdue(Long teamId) {
        return repo.expireOverdue(teamId, Instant.now());
    }

    /**
     * 启动时把上次进程中断（或结果落库失败）留下的 EXECUTING 恢复成 UNKNOWN。
     *
     * <p>这些记录的命令到底跑完没有无法确认，所以只标「待核实」让人去对审计和主机状态，
     * 永远不自动重试 —— 等价于再执行一遍，可能把一条已经生效的命令再执行一次。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedExecutions() {
        if (leases != null) { recoverClusterExecutions(); return; }
        int n = repo.recoverInterruptedExecutions(Instant.now());
        if (n > 0) {
            log.warn("有 {} 条审批记录上次执行被中断，已标为 UNKNOWN 待人工核实（不会自动重试）", n);
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void recoverClusterExecutions() {
        if (leases != null) for (Long id : repo.executingIds())
            leases.recoverIfAbandoned("approval:" + id, () -> repo.recoverExecution(id, Instant.now()));
    }

    // ==================== 内部 ====================

    private TeamApproval require(Long id) {
        return repo.findById(id)
            .orElseThrow(() -> new BizException(404, "审批记录不存在"));
    }

    /** 路径中的团队必须与审批记录固定归属一致。 */
    public void assertTeam(Long id, Long teamId) {
        if (!require(id).getTeamId().equals(teamId)) {
            throw new BizException(404, "该团队下不存在此审批记录");
        }
    }

    private TeamRole requireMember(Long teamId, Long userId) {
        return teamService.getUserRoleInTeam(teamId, userId)
            .orElseThrow(() -> new BizException(403, "你不是这个团队的成员"));
    }

    /** 护栏等级 → 审批页面上的三档风险。硬禁止在提交时就被挡掉了，这里只处理剩下三档。 */
    static String riskOf(CommandGuard.GuardDecision d) {
        return switch (d.getLevel()) {
            case DANGEROUS -> TeamApproval.RISK_HIGH;
            case NORMAL_WRITE -> TeamApproval.RISK_MEDIUM;
            default -> TeamApproval.RISK_LOW;
        };
    }

    private void notifyResult(TeamApproval a, boolean ok) {
        if (TeamApproval.STATUS_UNKNOWN.equals(a.getStatus())) {
            // 结果未知不能说成「执行失败」，否则会让人以为命令肯定没生效而放心重跑
            notices.pushTeamText(a.getApplicantId(), a.getTeamId(), "执行结果待核实",
                "「" + a.getHostName() + "」上的命令已由 " + a.getReviewerName()
                    + " 批准，但执行结果无法确认：\n" + a.getCommand()
                    + "\n请先核对命令审计和主机当前状态，再决定下一步；系统不会自动重试。"
                    + (a.getExecError() == null ? "" : "\n原因：" + a.getExecError()),
                AppNotice.TYPE_TEAM_APPROVAL, "UNKNOWN", "COMMAND", a.getId(), a.getReviewerId());
            log.warn("审批 {} 执行结果待核实：{}", a.getId(), a.getExecError());
            return;
        }
        String tail = ok ? "\n执行成功。" : "\n执行失败：" + (a.getExecError() == null ? "未知原因" : a.getExecError());
        notices.pushTeamText(a.getApplicantId(), a.getTeamId(),
            ok ? "操作申请已批准并执行" : "操作申请已批准，但执行失败",
            "「" + a.getHostName() + "」上的命令已由 " + a.getReviewerName() + " 批准：\n"
                + a.getCommand() + tail,
            AppNotice.TYPE_TEAM_APPROVAL, "RESULT", "COMMAND", a.getId(), a.getReviewerId());
        if (!ok) {
            log.warn("审批 {} 执行失败：{}", a.getId(), a.getExecError());
        }
    }

    private static String mergeOutput(String stdout, String stderr) {
        String out = stdout == null ? "" : stdout;
        String err = stderr == null ? "" : stderr;
        if (err.isBlank()) {
            return out;
        }
        return out.isBlank() ? err : out + "\n[stderr]\n" + err;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
