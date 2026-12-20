package com.aiops.team;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.common.CronSupport;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 团队高危操作审批接口。
 *
 * <p>路径挂在团队下面（{@code /api/teams/{teamId}/approvals}）而不是全局的
 * {@code /api/approvals}：审批天然属于某个团队，把团队写进路径，
 * 「我有没有权限看这条」就不需要额外的推断。
 */
@RestController
@RequestMapping("/api/teams/{teamId}/approvals")
public class TeamApprovalController {

    @Autowired
    private com.aiops.team.work.WorkLedger work;
    private final TeamApprovalService service;
    private final UserRepositories.UserRepo userRepo;
    @Autowired(required = false)
    private TeamApprovalAiService aiService;

    public TeamApprovalController(TeamApprovalService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public void setAiService(TeamApprovalAiService aiService) {
        this.aiService = aiService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@PathVariable Long teamId,
                                                       HttpServletRequest http) {
        SysUser u = requireUser(http);
        List<TeamApproval> items = service.list(teamId, u);
        Map<Long, TeamApprovalAiReview> latestReviews = aiService == null || items.isEmpty()
            ? Map.of()
            : aiService.latestReviewsByTarget(teamId, TeamApprovalAiReview.TARGET_COMMAND,
                items.stream().map(TeamApproval::getId).toList());
        var rows = items.stream().map(a -> view(a, latestReviews.get(a.getId()))).toList();
        if (work != null) work.decorate(rows);
        return ApiResponse.ok(rows);
    }

    @GetMapping("/pending-count")
    public ApiResponse<Map<String, Object>> pendingCount(@PathVariable Long teamId,
                                                         HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(Map.of("count", service.pendingCount(teamId, u)));
    }

    /** 管理员主动刷新过期状态（打开审批页时调一次，比定时任务更直接）。 */
    @PostMapping("/expire-overdue")
    public ApiResponse<Map<String, Object>> expireOverdue(@PathVariable Long teamId,
                                                          HttpServletRequest http) {
        SysUser u = requireUser(http);
        // 复用可见性校验：不是成员会在这里被拒
        service.list(teamId, u);
        return ApiResponse.ok(Map.of("expired", service.expireOverdue(teamId)));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> submit(@PathVariable Long teamId,
                                                   @Valid @RequestBody SubmitRequest req,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        TeamApproval a = req.changeId() == null
            ? service.submit(teamId, req.hostId(), req.command(), req.reason(), u)
            : service.submit(teamId, req.hostId(), req.command(), req.reason(), u, req.changeId());
        var result = view(a);
        if (work != null) work.decorate(List.of(result));
        return ApiResponse.ok(result);
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(@PathVariable Long teamId,
                                                    @PathVariable Long id,
                                                    @RequestBody(required = false) ReviewRequest req,
                                                    HttpServletRequest http) {
        SysUser u = requireUser(http);
        service.assertTeam(id, teamId);
        TeamApproval a = service.approve(id, req == null ? null : req.note(), u);
        var result = view(a);
        if (work != null) work.decorate(List.of(result));
        return ApiResponse.ok(result);
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(@PathVariable Long teamId,
                                                   @PathVariable Long id,
                                                   @RequestBody(required = false) ReviewRequest req,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        service.assertTeam(id, teamId);
        TeamApproval a = service.reject(id, req == null ? null : req.note(), u);
        var result = view(a);
        if (work != null) work.decorate(List.of(result));
        return ApiResponse.ok(result);
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable Long teamId,
                                                   @PathVariable Long id,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        service.assertTeam(id, teamId);
        TeamApproval a = service.cancel(id, u);
        var result = view(a);
        if (work != null) work.decorate(List.of(result));
        return ApiResponse.ok(result);
    }

    // ==================== AI 联动审批与自动化定时审批 ====================

    @GetMapping("/ai-policy")
    public ApiResponse<Map<String, Object>> getAiPolicy(@PathVariable Long teamId,
                                                        HttpServletRequest http) {
        SysUser u = requireUser(http);
        var service = requireAi();
        var policy = service.getPolicy(teamId, u);
        var view = policyView(policy);
        view.put("legacyOnlyMatches", service.countLegacyOnlyMatches(policy, u));
        return ApiResponse.ok(view);
    }

    @PostMapping("/ai-policy")
    public ApiResponse<Map<String, Object>> saveAiPolicy(@PathVariable Long teamId,
                                                         @RequestBody AiPolicyRequest req,
                                                         HttpServletRequest http) {
        SysUser u = requireUser(http);
        TeamApprovalAiPolicy saved = requireAi().savePolicy(teamId, new TeamApprovalAiService.PolicyUpdate(
            req.enabled(),
            req.evaluationMode(),
            req.actionMode(),
            req.scheduleCron(),
            req.activeHours(),
            req.maxAutoRisk(),
            req.policyPrompt(),
            req.allowPatterns(),
            req.blockPatterns(),
            req.allowedHostIds(),
            req.autoApproveVmQuota(),
            req.vmQuotaRules(),
            req.notifyOnAutoApprove(),
            req.notifyOnEscalate()
        ), u);
        return ApiResponse.ok(policyView(saved));
    }

    @GetMapping("/ai-reviews")
    public ApiResponse<List<Map<String, Object>>> listAiReviews(
        @PathVariable Long teamId,
        @RequestParam(defaultValue = "30") int limit,
        HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(requireAi().listReviews(teamId, u, limit).stream()
            .map(TeamApprovalController::reviewView)
            .toList());
    }

    @PostMapping("/ai-run")
    public ApiResponse<Map<String, Object>> runAiNow(@PathVariable Long teamId,
                                                     HttpServletRequest http) {
        SysUser u = requireUser(http);
        TeamApprovalAiService.BatchRunOutcome out = requireAi().runBatchNow(teamId, u);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scanned", out.scanned());
        m.put("autoApproved", out.autoApproved());
        m.put("escalated", out.escalated());
        m.put("advisory", out.advisory());
        m.put("skipped", out.skipped());
        m.put("summary", out.summary());
        m.put("ranAt", iso(out.ranAt()));
        m.put("reviews", out.reviews().stream().map(TeamApprovalController::reviewView).toList());
        return ApiResponse.ok(m);
    }

    @PostMapping("/{id}/ai-review")
    public ApiResponse<Map<String, Object>> aiReviewCommand(@PathVariable Long teamId,
                                                            @PathVariable Long id,
                                                            @RequestBody(required = false) AiTriggerRequest req,
                                                            HttpServletRequest http) {
        SysUser u = requireUser(http);
        boolean autoApprove = req != null && Boolean.TRUE.equals(req.autoApprove());
        TeamApprovalAiService.CommandReviewOutcome out = requireAi().reviewCommand(teamId, id, autoApprove, u);
        Map<String, Object> m = new LinkedHashMap<>();
        var row = view(out.approval(), out.review());
        if (work != null) work.decorate(List.of(row));
        m.put("approval",row);
        m.put("review", reviewView(out.review()));
        return ApiResponse.ok(m);
    }

    @PostMapping("/vm-quota/{requestId}/ai-review")
    public ApiResponse<Map<String, Object>> aiReviewVmQuota(@PathVariable Long teamId,
                                                            @PathVariable Long requestId,
                                                            @RequestBody(required = false) AiTriggerRequest req,
                                                            HttpServletRequest http) {
        SysUser u = requireUser(http);
        boolean autoApprove = req != null && Boolean.TRUE.equals(req.autoApprove());
        TeamApprovalAiService.VmQuotaReviewOutcome out = requireAi().reviewVmQuota(teamId, requestId, autoApprove, u);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", out.request().getId());
        m.put("status", out.request().getStatus());
        m.put("reviewer", out.request().getReviewerName());
        m.put("reviewedAt", iso(out.request().getReviewedAt()));
        m.put("reviewNote", out.request().getReviewNote());
        m.put("review", reviewView(out.review()));
        return ApiResponse.ok(m);
    }

    private TeamApprovalAiService requireAi() {
        if (aiService == null) {
            throw new BizException(503, "审批 AI 联动服务不可用");
        }
        return aiService;
    }

    /** 把实体摊平成前端要的形状；时间统一 ISO，前端自己按本地时区显示。 */
    static Map<String, Object> view(TeamApproval a) {
        return view(a, null);
    }

    static Map<String, Object> view(TeamApproval a, TeamApprovalAiReview aiReview) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("teamId", a.getTeamId());
        m.put("applicantId", a.getApplicantId());
        m.put("applicant", a.getApplicantName());
        m.put("applicantInitial", initial(a.getApplicantName()));
        m.put("hostId", a.getHostId());
        m.put("hostName", a.getHostName());
        m.put("command", a.getCommand());
        m.put("reason", a.getReason());
        m.put("risk", a.getRisk());
        m.put("riskReason", a.getRiskReason());
        m.put("status", a.getStatus());
        m.put("reviewer", a.getReviewerName());
        m.put("reviewedAt", iso(a.getReviewedAt()));
        m.put("reviewNote", a.getReviewNote());
        m.put("executedAt", iso(a.getExecutedAt()));
        m.put("exitCode", a.getExitCode());
        m.put("execOutput", a.getExecOutput());
        m.put("execError", a.getExecError());
        m.put("expiresAt", iso(a.getExpiresAt()));
        m.put("createdAt", iso(a.getCreatedAt()));
        m.put("aiReview", aiReview == null ? null : reviewView(aiReview));
        return m;
    }

    static Map<String, Object> policyView(TeamApprovalAiPolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("teamId", p.getTeamId());
        m.put("enabled", p.isEnabled());
        m.put("evaluationMode", p.getEvaluationMode());
        m.put("actionMode", p.getActionMode());
        m.put("scheduleCron", p.getScheduleCron());
        m.put("activeHours", p.getActiveHours());
        m.put("maxAutoRisk", p.getMaxAutoRisk());
        m.put("policyPrompt", p.getPolicyPrompt() == null ? "" : p.getPolicyPrompt());
        m.put("allowPatterns", p.getAllowPatterns() == null ? "" : p.getAllowPatterns());
        m.put("blockPatterns", p.getBlockPatterns() == null ? "" : p.getBlockPatterns());
        m.put("allowedHostIds", List.copyOf(TeamApprovalAiService.parseHostIds(p.getAllowedHostIds())));
        m.put("autoApproveVmQuota", p.isAutoApproveVmQuota());
        m.put("vmQuotaRules", p.getVmQuotaRules() == null ? "" : p.getVmQuotaRules());
        m.put("notifyOnAutoApprove", p.isNotifyOnAutoApprove());
        m.put("notifyOnEscalate", p.isNotifyOnEscalate());
        m.put("delegateAdminId", p.getDelegateAdminId());
        m.put("delegateAdminName", p.getDelegateAdminName());
        m.put("lastRunAt", iso(p.getLastRunAt()));
        m.put("lastRunSummary", p.getLastRunSummary());
        m.put("nextRunAt", p.isEnabled()
            ? iso(CronSupport.nextOccurrence(p.getScheduleCron(), ZonedDateTime.now()))
            : null);
        m.put("totalAutoApproved", p.getTotalAutoApproved() == null ? 0 : p.getTotalAutoApproved());
        m.put("totalEscalated", p.getTotalEscalated() == null ? 0 : p.getTotalEscalated());
        m.put("updatedAt", iso(p.getUpdatedAt()));
        return m;
    }

    static Map<String, Object> reviewView(TeamApprovalAiReview r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("teamId", r.getTeamId());
        m.put("targetType", r.getTargetType());
        m.put("targetId", r.getTargetId());
        m.put("triggerMode", r.getTriggerMode());
        m.put("decision", r.getDecision());
        m.put("actionTaken", r.getActionTaken());
        m.put("aiRisk", r.getAiRisk());
        m.put("matchedRule", r.getMatchedRule());
        m.put("reason", r.getReason());
        m.put("suggestion", r.getSuggestion());
        m.put("operatorName", r.getOperatorName());
        m.put("createdAt", iso(r.getCreatedAt()));
        return m;
    }

    private static String iso(java.time.Instant i) {
        return i == null ? null : i.toString();
    }

    private static String initial(String name) {
        if (name == null || name.isBlank()) {
            return "?";
        }
        return name.substring(0, 1).toUpperCase();
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public record SubmitRequest(
            @NotNull(message = "请选择目标主机")
            Long hostId,
            Long changeId,
            @NotBlank(message = "命令不能为空")
            @Size(max = 2000, message = "命令最长 2000 字符")
            String command,
            @NotBlank(message = "请填写申请理由")
            @Size(max = 500, message = "申请理由最长 500 字")
            String reason
    ) {
        @Override public String toString() { return "SubmitRequest"; }
    }

    public record ReviewRequest(
            @Size(max = 500, message = "审批意见最长 500 字")
            String note
    ) {
        @Override public String toString() { return "ReviewRequest"; }
    }

    public record AiTriggerRequest(Boolean autoApprove) {}

    public record AiPolicyRequest(
            Boolean enabled,
            String evaluationMode,
            String actionMode,
            String scheduleCron,
            String activeHours,
            String maxAutoRisk,
            String policyPrompt,
            String allowPatterns,
            String blockPatterns,
            List<Long> allowedHostIds,
            Boolean autoApproveVmQuota,
            String vmQuotaRules,
            Boolean notifyOnAutoApprove,
            Boolean notifyOnEscalate
    ) {
        @Override public String toString() { return "AiPolicyRequest"; }
    }
}
