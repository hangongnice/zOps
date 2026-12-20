package com.aiops.config;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.notice.AppNotice;
import com.aiops.notice.NoticeService;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 团队版「全自动完全放行」权限的申请、平台管理员审批与收回逻辑。 */
@Service
public class FullAutoAccessService {

    private final TaskRepositories.FullAutoAccessRequestRepo repo;
    private final UserRepositories.UserRepo userRepo;
    private final SystemConfigService config;
    private final IdentityPolicy identity;
    private final AuditQueryService audit;
    private final NoticeService notices;

    @Autowired
    public FullAutoAccessService(TaskRepositories.FullAutoAccessRequestRepo repo,
                                 UserRepositories.UserRepo userRepo,
                                 SystemConfigService config,
                                 IdentityPolicy identity,
                                 AuditQueryService audit,
                                 @Autowired(required = false) NoticeService notices) {
        this.repo = repo;
        this.userRepo = userRepo;
        this.config = config;
        this.identity = identity;
        this.audit = audit;
        this.notices = notices;
    }

    @Transactional(readOnly = true)
    public boolean hasActiveGrant(Long userId) {
        if (userId == null) return false;
        Instant now = Instant.now();
        return repo.findByUserIdAndStatus(userId, FullAutoAccessRequest.STATUS_APPROVED).stream()
            .anyMatch(r -> r.isActiveAt(now));
    }

    @Transactional(readOnly = true)
    public Optional<FullAutoAccessRequest> activeGrant(Long userId) {
        if (userId == null) return Optional.empty();
        Instant now = Instant.now();
        return repo.findByUserIdOrderByCreatedAtDesc(userId).stream()
            .filter(r -> r.isActiveAt(now))
            .findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<FullAutoAccessRequest> pendingRequest(Long userId) {
        if (userId == null) return Optional.empty();
        return repo.findByUserIdAndStatus(userId, FullAutoAccessRequest.STATUS_PENDING).stream()
            .findFirst();
    }

    @Transactional(readOnly = true)
    public List<FullAutoAccessRequest> listMine(Long userId) {
        return userId == null ? List.of() : repo.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public List<FullAutoAccessRequest> listAll(String status) {
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status.trim())) {
            return repo.findAllByOrderByCreatedAtDesc();
        }
        return repo.findByStatusOrderByCreatedAtDesc(status.trim().toUpperCase(java.util.Locale.ROOT));
    }

    @Transactional(readOnly = true)
    public long pendingCount() {
        return repo.countByStatus(FullAutoAccessRequest.STATUS_PENDING);
    }

    /** 供 /api/settings/my 与 /api/full-auto-access/my 使用的当前用户状态摘要。 */
    @Transactional(readOnly = true)
    public Map<String, Object> summaryFor(SysUser user) {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean personal = config.personalMode();
        boolean teamEnabled = config.teamFullAutoEnabled();
        boolean isAdmin = identity.isPlatformAdmin(user);
        PermissionMode max = PermissionMode.fromWire(user.getMaxPermissionMode());
        Optional<FullAutoAccessRequest> active = personal ? Optional.empty() : activeGrant(user.getId());
        Optional<FullAutoAccessRequest> pending = personal ? Optional.empty() : pendingRequest(user.getId());

        boolean globalFullAuto = !personal && teamEnabled
            && config.globalPermissionMode() == PermissionMode.FULL_AUTO
            && (max == null || max.strength() >= PermissionMode.AUTO.strength());
        boolean allowed;
        if (personal) {
            allowed = max == null || max.strength() >= PermissionMode.AUTO.strength();
        } else {
            allowed = teamEnabled && (isAdmin || globalFullAuto || (max == PermissionMode.FULL_AUTO && active.isPresent()));
        }

        m.put("personalMode", personal);
        m.put("teamEnabled", teamEnabled);
        m.put("allowed", allowed);
        m.put("requiresApproval", !personal && !isAdmin && !globalFullAuto);
        m.put("activeGrant", active.map(this::toView).orElse(null));
        m.put("pendingRequest", pending.map(this::toView).orElse(null));
        return m;
    }

    @Transactional
    public FullAutoAccessRequest submit(SysUser applicant, String reason, Integer requestedHours) {
        if (config.personalMode()) {
            throw new BizException(400, "个人版无需审批，可直接在执行策略中开启");
        }
        if (!config.teamFullAutoEnabled()) {
            throw new BizException(403, "团队版默认关闭全自动完全放行，请联系平台管理员先在「用户权限」中开启总开关");
        }
        if (identity.isPlatformAdmin(applicant)) {
            throw new BizException(400, "平台管理员已具备使用权限，无需提交申请");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.isEmpty()) {
            throw new BizException(400, "请填写申请理由与使用场景");
        }
        if (cleanReason.length() > 500) {
            throw new BizException(400, "申请理由不能超过 500 字");
        }
        if (requestedHours != null && (requestedHours < 0 || requestedHours > 8760)) {
            throw new BizException(400, "期望时长需在 0–8760 小时之间（0 表示长期）");
        }
        PermissionMode max = PermissionMode.fromWire(applicant.getMaxPermissionMode());
        if (max == PermissionMode.FULL_AUTO && hasActiveGrant(applicant.getId())) {
            throw new BizException(409, "你的账号已获批全自动完全放行权限，无需重复申请");
        }
        if (pendingRequest(applicant.getId()).isPresent()) {
            throw new BizException(409, "你已有待审批的申请，请等待平台管理员处理");
        }

        FullAutoAccessRequest req = new FullAutoAccessRequest();
        req.setUserId(applicant.getId());
        req.setUsername(applicant.getUsername());
        req.setReason(cleanReason);
        req.setRequestedHours(requestedHours == null || requestedHours == 0 ? null : requestedHours);
        req.setStatus(FullAutoAccessRequest.STATUS_PENDING);
        FullAutoAccessRequest saved = repo.save(req);

        recordAudit(applicant.getUsername(),
            "[全自动放行申请] 提交申请 #" + saved.getId() + "：" + cleanReason, true);
        if (notices != null) {
            notices.pushTextToAdmins(
                "新的「全自动完全放行」权限申请",
                "申请人：" + applicant.getUsername()
                    + "\n期望时长：" + formatHours(saved.getRequestedHours())
                    + "\n申请理由：" + cleanReason
                    + "\n请前往「用户权限」页审批。",
                AppNotice.TYPE_ANNOUNCEMENT);
        }
        return saved;
    }

    @Transactional
    public FullAutoAccessRequest cancel(Long id, SysUser applicant) {
        FullAutoAccessRequest req = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "申请记录不存在"));
        if (!applicant.getId().equals(req.getUserId())) {
            throw new BizException(403, "只能撤回自己的申请");
        }
        if (!FullAutoAccessRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(409, "该申请已处理，无法撤回");
        }
        req.setStatus(FullAutoAccessRequest.STATUS_CANCELED);
        FullAutoAccessRequest saved = repo.save(req);
        recordAudit(applicant.getUsername(), "[全自动放行申请] 撤回申请 #" + id, true);
        return saved;
    }

    @Transactional
    public FullAutoAccessRequest approve(Long id, SysUser admin, Integer hours, String note) {
        if (config.personalMode()) {
            throw new BizException(400, "个人版无需审批");
        }
        if (!config.teamFullAutoEnabled()) {
            throw new BizException(403, "请先开启团队版「全自动完全放行」总开关再审批");
        }
        FullAutoAccessRequest req = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "申请记录不存在"));
        if (!FullAutoAccessRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(409, "该申请已处理，不能重复审批");
        }
        if (hours != null && (hours < 0 || hours > 8760)) {
            throw new BizException(400, "授权时长需在 0–8760 小时之间（0 表示长期）");
        }
        SysUser applicant = userRepo.findById(req.getUserId())
            .orElseThrow(() -> new BizException(404, "申请人账号不存在"));

        Instant now = Instant.now();
        // 收回该成员旧的有效授权，确保始终只有一条当前授权
        for (FullAutoAccessRequest prev : repo.findByUserIdAndStatus(req.getUserId(), FullAutoAccessRequest.STATUS_APPROVED)) {
            prev.setStatus(FullAutoAccessRequest.STATUS_REVOKED);
            prev.setReviewNote("被新审批 #" + id + " 替代");
            repo.save(prev);
        }

        Integer effectiveHours = hours != null ? hours : req.getRequestedHours();
        Instant expiresAt = (effectiveHours == null || effectiveHours <= 0)
            ? null : now.plus(effectiveHours, ChronoUnit.HOURS);

        req.setStatus(FullAutoAccessRequest.STATUS_APPROVED);
        req.setReviewerId(admin.getId());
        req.setReviewerName(admin.getUsername());
        req.setReviewNote(trimNote(note));
        req.setReviewedAt(now);
        req.setExpiresAt(expiresAt);
        FullAutoAccessRequest saved = repo.save(req);

        applicant.setMaxPermissionMode(PermissionMode.FULL_AUTO.wire());
        userRepo.save(applicant);

        recordAudit(admin.getUsername(),
            "[全自动放行审批] 批准 #" + id + "（用户 " + applicant.getUsername() + "，有效期："
                + formatHours(effectiveHours) + "）", true);
        if (notices != null) {
            notices.pushText(applicant.getId(),
                "「全自动完全放行」权限已审批通过",
                "审批人：" + admin.getUsername()
                    + "\n有效期：" + formatHours(effectiveHours)
                    + (saved.getReviewNote() != null ? "\n审批意见：" + saved.getReviewNote() : "")
                    + "\n提示：使用该模式执行变更前，目标主机必须先开启「文件版本」自动保护。",
                AppNotice.TYPE_ANNOUNCEMENT);
        }
        return saved;
    }

    @Transactional
    public FullAutoAccessRequest reject(Long id, SysUser admin, String note) {
        FullAutoAccessRequest req = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "申请记录不存在"));
        if (!FullAutoAccessRequest.STATUS_PENDING.equals(req.getStatus())) {
            throw new BizException(409, "该申请已处理，不能重复拒绝");
        }
        req.setStatus(FullAutoAccessRequest.STATUS_REJECTED);
        req.setReviewerId(admin.getId());
        req.setReviewerName(admin.getUsername());
        req.setReviewNote(trimNote(note));
        req.setReviewedAt(Instant.now());
        FullAutoAccessRequest saved = repo.save(req);

        recordAudit(admin.getUsername(),
            "[全自动放行审批] 拒绝 #" + id + "（用户 " + req.getUsername() + "）", false);
        if (notices != null) {
            notices.pushText(req.getUserId(),
                "「全自动完全放行」权限申请未通过",
                "审批人：" + admin.getUsername()
                    + (saved.getReviewNote() != null ? "\n原因：" + saved.getReviewNote() : ""),
                AppNotice.TYPE_ANNOUNCEMENT);
        }
        return saved;
    }

    @Transactional
    public FullAutoAccessRequest revoke(Long id, SysUser admin, String note) {
        FullAutoAccessRequest req = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "授权记录不存在"));
        if (!FullAutoAccessRequest.STATUS_APPROVED.equals(req.getStatus())) {
            throw new BizException(409, "只能收回处于已批准状态的授权");
        }
        req.setStatus(FullAutoAccessRequest.STATUS_REVOKED);
        req.setReviewerId(admin.getId());
        req.setReviewerName(admin.getUsername());
        if (note != null && !note.isBlank()) {
            req.setReviewNote(trimNote(note));
        }
        req.setReviewedAt(Instant.now());
        FullAutoAccessRequest saved = repo.save(req);

        if (!hasActiveGrant(req.getUserId())) {
            downgradeUserFromFullAuto(req.getUserId());
        }

        recordAudit(admin.getUsername(),
            "[全自动放行审批] 收回授权 #" + id + "（用户 " + req.getUsername() + "）", true);
        if (notices != null) {
            notices.pushText(req.getUserId(),
                "「全自动完全放行」权限已收回",
                "操作人：" + admin.getUsername()
                    + (note != null && !note.isBlank() ? "\n说明：" + note.trim() : "")
                    + "\n你的账号执行策略上限已恢复为「自动 + AI 自审」。",
                AppNotice.TYPE_ANNOUNCEMENT);
        }
        return saved;
    }

    /** 管理员在用户列表直接把某账号上限调到 fullAuto 时补齐有效审批记录，保持单一事实源。 */
    @Transactional
    public void ensureDirectGrant(SysUser target, String operatorName) {
        if (target == null || target.getId() == null || config.personalMode()) return;
        if (hasActiveGrant(target.getId())) return;
        Instant now = Instant.now();
        // 同时将此人待审申请标记为已批准，避免审批列表残留
        for (FullAutoAccessRequest pending : repo.findByUserIdAndStatus(target.getId(), FullAutoAccessRequest.STATUS_PENDING)) {
            pending.setStatus(FullAutoAccessRequest.STATUS_APPROVED);
            pending.setReviewerName(operatorName);
            pending.setReviewNote("管理员直接调整上限开通");
            pending.setReviewedAt(now);
            repo.save(pending);
            return;
        }
        FullAutoAccessRequest req = new FullAutoAccessRequest();
        req.setUserId(target.getId());
        req.setUsername(target.getUsername());
        req.setReason("平台管理员在「用户权限」直接开通");
        req.setStatus(FullAutoAccessRequest.STATUS_APPROVED);
        req.setReviewerName(operatorName);
        req.setReviewNote("管理员直接开通");
        req.setReviewedAt(now);
        repo.save(req);
    }

    /** 管理员调低某账号审批上限时，同步收回其全部有效放行授权。 */
    @Transactional
    public void revokeAllForUser(Long userId, String operatorName, String note) {
        if (userId == null) return;
        List<FullAutoAccessRequest> active = repo.findByUserIdAndStatus(userId, FullAutoAccessRequest.STATUS_APPROVED);
        Instant now = Instant.now();
        for (FullAutoAccessRequest r : active) {
            r.setStatus(FullAutoAccessRequest.STATUS_REVOKED);
            r.setReviewerName(operatorName);
            r.setReviewNote(trimNote(note));
            r.setReviewedAt(now);
            repo.save(r);
        }
        resetSavedModeIfFullAuto(userId);
    }

    private void downgradeUserFromFullAuto(Long userId) {
        userRepo.findById(userId).ifPresent(u -> {
            if (PermissionMode.FULL_AUTO.wire().equalsIgnoreCase(u.getMaxPermissionMode())) {
                u.setMaxPermissionMode(PermissionMode.AUTO.wire());
                userRepo.save(u);
            }
        });
        resetSavedModeIfFullAuto(userId);
    }

    private void resetSavedModeIfFullAuto(Long userId) {
        String key = SystemConfigService.userApprovalModeKey(userId);
        if (PermissionMode.FULL_AUTO.wire().equalsIgnoreCase(config.get(key).trim())) {
            config.set(key, PermissionMode.AUTO.wire());
        }
    }

    public Map<String, Object> toView(FullAutoAccessRequest r) {
        Map<String, Object> m = new LinkedHashMap<>();
        Instant now = Instant.now();
        m.put("id", r.getId());
        m.put("userId", r.getUserId());
        m.put("username", r.getUsername());
        m.put("reason", r.getReason());
        m.put("requestedHours", r.getRequestedHours());
        m.put("status", r.getStatus());
        m.put("active", r.isActiveAt(now));
        m.put("expired", FullAutoAccessRequest.STATUS_APPROVED.equals(r.getStatus())
            && r.getExpiresAt() != null && !r.getExpiresAt().isAfter(now));
        m.put("reviewerId", r.getReviewerId());
        m.put("reviewerName", r.getReviewerName());
        m.put("reviewNote", r.getReviewNote());
        m.put("reviewedAt", r.getReviewedAt());
        m.put("expiresAt", r.getExpiresAt());
        m.put("createdAt", r.getCreatedAt());
        return m;
    }

    private static String trimNote(String note) {
        if (note == null || note.isBlank()) return null;
        String s = note.trim();
        return s.length() > 500 ? s.substring(0, 500) : s;
    }

    private static String formatHours(Integer hours) {
        if (hours == null || hours <= 0) return "长期（直到管理员收回）";
        if (hours % 24 == 0) return (hours / 24) + " 天";
        return hours + " 小时";
    }

    private void recordAudit(String operator, String action, boolean allowed) {
        if (audit == null) return;
        try {
            audit.record(null, operator, action, CommandAudit.SOURCE_SYSTEM,
                allowed, null, null, null, null, 0);
        } catch (RuntimeException ignored) {
            // 审计记录失败不影响已提交的审批结果
        }
    }
}
