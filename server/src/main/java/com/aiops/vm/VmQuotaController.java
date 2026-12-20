package com.aiops.vm;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 团队虚拟机分配与额度审批接口（团队版）。
 */
@RestController
@RequestMapping("/api/teams/{teamId}/vm-governance")
public class VmQuotaController {

    private final VmQuotaService service;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.team.TeamApprovalAiService aiService;

    public VmQuotaController(VmQuotaService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping("/overview")
    public ApiResponse<VmQuotaService.GovernanceOverview> overview(@PathVariable Long teamId,
                                                                   @RequestParam(required = false) Long hostId,
                                                                   HttpServletRequest http) {
        return ApiResponse.ok(service.overview(teamId, hostId, requireUser(http)));
    }

    @PutMapping("/quotas/{userId}")
    public ApiResponse<VmQuotaService.MemberQuotaView> setQuota(@PathVariable Long teamId,
                                                                @PathVariable Long userId,
                                                                @Valid @RequestBody QuotaForm body,
                                                                HttpServletRequest http) {
        return ApiResponse.ok(service.setMemberQuota(teamId, userId,
            body.maxVms(), body.maxVcpus(), body.maxMemoryMb(), body.maxDiskGb(),
            requireUser(http)));
    }

    @DeleteMapping("/quotas/{userId}")
    public ApiResponse<Void> clearAdminQuota(@PathVariable Long teamId,
                                             @PathVariable Long userId,
                                             HttpServletRequest http) {
        service.clearAdminQuota(teamId, userId, requireUser(http));
        return ApiResponse.ok(null);
    }

    @PutMapping("/allocations")
    public ApiResponse<VmQuotaService.AllocationView> assignVm(@PathVariable Long teamId,
                                                               @Valid @RequestBody AssignVmForm body,
                                                               HttpServletRequest http) {
        return ApiResponse.ok(service.assignVm(teamId, body.hostId(), body.vmName(), body.ownerUserId(),
            body.vcpus(), body.memoryMb(), body.diskGb(), requireUser(http)));
    }

    @GetMapping("/requests")
    public ApiResponse<List<Map<String, Object>>> listRequests(@PathVariable Long teamId,
                                                               HttpServletRequest http) {
        List<TeamVmQuotaRequest> items = service.listRequests(teamId, requireUser(http));
        Map<Long, com.aiops.team.TeamApprovalAiReview> latestReviews = aiService == null || items.isEmpty()
            ? Map.of()
            : aiService.latestReviewsByTarget(teamId, com.aiops.team.TeamApprovalAiReview.TARGET_VM_QUOTA,
                items.stream().map(TeamVmQuotaRequest::getId).toList());
        return ApiResponse.ok(items.stream()
            .map(r -> {
                Map<String, Object> v = requestView(r);
                v.put("aiReview", com.aiops.team.TeamApprovalAiService.reviewView(latestReviews.get(r.getId())));
                return v;
            })
            .toList());
    }

    @GetMapping("/requests/pending-count")
    public ApiResponse<Map<String, Object>> pendingCount(@PathVariable Long teamId,
                                                         HttpServletRequest http) {
        return ApiResponse.ok(Map.of("count", service.pendingRequestCount(teamId, requireUser(http))));
    }

    @PostMapping("/requests")
    public ApiResponse<Map<String, Object>> submitRequest(@PathVariable Long teamId,
                                                          @Valid @RequestBody QuotaRequestForm body,
                                                          HttpServletRequest http) {
        TeamVmQuotaRequest saved = service.submitRequest(teamId,
            body.requestedVms(), body.requestedVcpus(), body.requestedMemoryMb(), body.requestedDiskGb(),
            body.reason(), requireUser(http));
        return ApiResponse.ok(requestView(saved));
    }

    @PostMapping("/requests/{id}/approve")
    public ApiResponse<Map<String, Object>> approveRequest(@PathVariable Long teamId,
                                                           @PathVariable Long id,
                                                           @RequestBody(required = false) ReviewForm body,
                                                           HttpServletRequest http) {
        TeamVmQuotaRequest saved = service.approveRequest(teamId, id,
            body == null ? null : body.note(), requireUser(http));
        return ApiResponse.ok(requestView(saved));
    }

    @PostMapping("/requests/{id}/reject")
    public ApiResponse<Map<String, Object>> rejectRequest(@PathVariable Long teamId,
                                                          @PathVariable Long id,
                                                          @RequestBody(required = false) ReviewForm body,
                                                          HttpServletRequest http) {
        TeamVmQuotaRequest saved = service.rejectRequest(teamId, id,
            body == null ? null : body.note(), requireUser(http));
        return ApiResponse.ok(requestView(saved));
    }

    @PostMapping("/requests/{id}/cancel")
    public ApiResponse<Map<String, Object>> cancelRequest(@PathVariable Long teamId,
                                                          @PathVariable Long id,
                                                          HttpServletRequest http) {
        TeamVmQuotaRequest saved = service.cancelRequest(teamId, id, requireUser(http));
        return ApiResponse.ok(requestView(saved));
    }

    static Map<String, Object> requestView(TeamVmQuotaRequest r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("teamId", r.getTeamId());
        m.put("applicantId", r.getApplicantId());
        m.put("applicant", r.getApplicantName());
        m.put("applicantInitial", initial(r.getApplicantName()));
        m.put("currentVms", r.getCurrentVms());
        m.put("currentVcpus", r.getCurrentVcpus());
        m.put("currentMemoryMb", r.getCurrentMemoryMb());
        m.put("currentDiskGb", r.getCurrentDiskGb());
        m.put("requestedVms", r.getRequestedVms());
        m.put("requestedVcpus", r.getRequestedVcpus());
        m.put("requestedMemoryMb", r.getRequestedMemoryMb());
        m.put("requestedDiskGb", r.getRequestedDiskGb());
        m.put("reason", r.getReason());
        m.put("status", r.getStatus());
        m.put("reviewer", r.getReviewerName());
        m.put("reviewedAt", iso(r.getReviewedAt()));
        m.put("reviewNote", r.getReviewNote());
        m.put("expiresAt", iso(r.getExpiresAt()));
        m.put("createdAt", iso(r.getCreatedAt()));
        return m;
    }

    private static String iso(java.time.Instant i) {
        return i == null ? null : i.toString();
    }

    private static String initial(String name) {
        if (name == null || name.isBlank()) return "?";
        return name.substring(0, 1).toUpperCase();
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public record QuotaForm(
        @NotNull Integer maxVms,
        @NotNull Integer maxVcpus,
        @NotNull Integer maxMemoryMb,
        @NotNull Integer maxDiskGb
    ) {}

    public record AssignVmForm(
        @NotNull Long hostId,
        @NotBlank String vmName,
        Long ownerUserId,
        Integer vcpus,
        Integer memoryMb,
        Integer diskGb
    ) {}

    public record QuotaRequestForm(
        @NotNull Integer requestedVms,
        @NotNull Integer requestedVcpus,
        @NotNull Integer requestedMemoryMb,
        @NotNull Integer requestedDiskGb,
        @NotBlank @Size(max = 500) String reason
    ) {}

    public record ReviewForm(@Size(max = 500) String note) {}
}
