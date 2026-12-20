package com.aiops.memory;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 记忆库：个人版私有；团队版按组共享，只有本组组长可查看和管理。 */
@RestController
@RequestMapping("/api/memory")
public class MemoryController {

    private final FaultMemoryService faults;
    private final UserMemoryService userMemory;
    private final UserRepositories.UserRepo userRepo;
    private final MemoryScopeService scopes;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryHistoryService history;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.host.HostService hosts;

    public MemoryController(FaultMemoryService faults, UserMemoryService userMemory,
                            UserRepositories.UserRepo userRepo, MemoryScopeService scopes) {
        this.faults = faults;
        this.userMemory = userMemory;
        this.userRepo = userRepo;
        this.scopes = scopes;
    }

    @org.springframework.beans.factory.annotation.Autowired private SessionMemoryReviews reviews;

    @GetMapping("/reviews")
    public ApiResponse<List<SessionMemoryReviews.View>> reviews(HttpServletRequest req) {
        return ApiResponse.ok(reviews.recent(requireUser(req).getUsername(),scope(req)));
    }

    @PostMapping("/reviews/{id}/retry")
    public ApiResponse<Void> retry(@org.springframework.web.bind.annotation.PathVariable long id, HttpServletRequest req) {
        reviews.retry(requireUser(req).getUsername(),scope(req),id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/access")
    public ApiResponse<MemoryScopeService.Access> access(HttpServletRequest req) {
        return ApiResponse.ok(scopes.access(requireUser(req), teamId(req)));
    }

    public record FaultToggleRequest(Boolean enabled) {}

    public static class MyMemoryRequest {
        private String content;
        private String category;
        private Integer enabled;
        private Long hostId;
        private boolean changeHost;
        public Long getHostId() { return hostId; }
        public void setHostId(Long value) { hostId = value; changeHost = true; }

        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public String getCategory() { return category; }
        public void setCategory(String category) { this.category = category; }
        public Integer getEnabled() { return enabled; }
        public void setEnabled(Integer enabled) { this.enabled = enabled; }
    }

    @GetMapping("/faults")
    public ApiResponse<List<FaultMemoryService.FaultView>> faults(HttpServletRequest req) {
        return ApiResponse.ok(faults.listForScope(scope(req)));
    }

    public record Environment(Long hostId, String name, String os) {}

    @GetMapping("/environment")
    public ApiResponse<List<Environment>> environment(HttpServletRequest req) {
        var user = requireUser(req);
        return ApiResponse.ok(environment(user.getUsername(), scopes.requireManagement(user, teamId(req))));
    }

    private List<Environment> environment(String username, MemoryScopeService.Scope scope) {
        return hosts.listVisible(username).stream()
            .filter(host -> !scope.shared() || java.util.Objects.equals(host.getTeamId(), scope.teamId()))
            .map(host -> new Environment(host.getId(), host.getName(), host.getOsDesc())).toList();
    }

    public record RecallRequest(String question, Long hostId) {}

    @PostMapping("/recall-preview")
    public ApiResponse<List<FaultMemoryService.RecallPreview>> recallPreview(
            @RequestBody RecallRequest body, HttpServletRequest req) {
        var user = requireUser(req);
        var scope = scopes.requireManagement(user, teamId(req));
        if (body.hostId() != null && environment(user.getUsername(), scope).stream()
                .noneMatch(host -> body.hostId().equals(host.hostId())))
            throw new BizException(403, "当前记忆库无法访问这台主机");
        return ApiResponse.ok(faults.preview(body.question(), scope, body.hostId()));
    }

    @GetMapping("/activity")
    public ApiResponse<List<MemoryHistoryService.View>> activity(HttpServletRequest req) {
        return ApiResponse.ok(history.list(scope(req), null));
    }

    @GetMapping("/faults/{id}/history")
    public ApiResponse<List<MemoryHistoryService.View>> history(@PathVariable Long id, HttpServletRequest req) {
        var scope = scope(req);
        faults.inScope(id, scope);
        return ApiResponse.ok(history.list(scope, id));
    }

    public record VerifyRequest(String note) {}

    public record ManualFaultRequest(
            String symptom,
            String rootCause,
            String fixCommand,
            String verifyCommand
    ) {
        @Override public String toString() { return "ManualFaultRequest"; }
    }

    @PostMapping("/faults")
    public ApiResponse<FaultMemory> createManual(@RequestBody ManualFaultRequest body,
                                                  HttpServletRequest req) {
        return ApiResponse.ok(faults.addManualForScope(scope(req), body.symptom(),
            body.rootCause(), body.fixCommand(), body.verifyCommand()));
    }

    @PutMapping("/faults/{id}")
    public ApiResponse<FaultMemory> updateManual(@PathVariable Long id,
                                                  @RequestBody ManualFaultRequest body,
                                                  HttpServletRequest req) {
        return ApiResponse.ok(faults.updateForScope(id, scope(req), body.symptom(),
            body.rootCause(), body.fixCommand(), body.verifyCommand()));
    }

    @PostMapping("/faults/{id}/verify")
    public ApiResponse<Void> verify(@PathVariable Long id, @RequestBody VerifyRequest body, HttpServletRequest req) {
        faults.verifyForScope(id, scope(req), body.note());
        return ApiResponse.ok(null);
    }

    @PostMapping("/faults/{id}/enabled")
    public ApiResponse<Void> toggleFault(@PathVariable Long id,
                                         @RequestBody FaultToggleRequest req,
                                         HttpServletRequest httpReq) {
        faults.setEnabledForScope(id, Boolean.TRUE.equals(req.enabled()), scope(httpReq));
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/faults/{id}")
    public ApiResponse<Void> deleteFault(@PathVariable Long id, HttpServletRequest httpReq) {
        faults.deleteForScope(id, scope(httpReq));
        return ApiResponse.ok(null);
    }

    @GetMapping("/my")
    public ApiResponse<Map<String, Object>> my(HttpServletRequest httpReq) {
        var scope = scope(httpReq);
        var rows = userMemory.listForScope(scope);
        if (rows.stream().anyMatch(m -> m.getHostId() != null)) {
            var visible = environment(requireUser(httpReq).getUsername(), scope).stream().map(Environment::hostId).collect(java.util.stream.Collectors.toSet());
            rows = rows.stream().filter(m -> m.getHostId() == null || visible.contains(m.getHostId())).toList();
        }
        return ApiResponse.ok(Map.of("items", rows));
    }

    @PostMapping("/my")
    public ApiResponse<UserMemory> addMy(@RequestBody MyMemoryRequest req,
                                         HttpServletRequest httpReq) {
        var scope = scope(httpReq);
        checkHost(httpReq, scope, req.hostId);
        return ApiResponse.ok(userMemory.addForScope(scope, req.getContent(), req.getCategory(), null, req.hostId));
    }

    @PutMapping("/my/{id}")
    public ApiResponse<UserMemory> updateMy(@PathVariable Long id,
                                            @RequestBody MyMemoryRequest req,
                                            HttpServletRequest httpReq) {
        var scope = scope(httpReq);
        checkHost(httpReq, scope, userMemory.requireInScope(id, scope).getHostId());
        if (req.changeHost) checkHost(httpReq, scope, req.hostId);
        return ApiResponse.ok(userMemory.updateForScope(id, scope, req.getContent(), req.getCategory(), req.enabled, req.changeHost, req.hostId));
    }

    @DeleteMapping("/my/{id}")
    public ApiResponse<Void> deleteMy(@PathVariable Long id, HttpServletRequest httpReq) {
        var scope = scope(httpReq);
        checkHost(httpReq, scope, userMemory.requireInScope(id, scope).getHostId());
        userMemory.deleteForScope(id, scope);
        return ApiResponse.ok(null);
    }

    private MemoryScopeService.Scope scope(HttpServletRequest req) {
        return scopes.requireManagement(requireUser(req), teamId(req));
    }

    private void checkHost(HttpServletRequest req, MemoryScopeService.Scope scope, Long id) {
        if (id != null && environment(requireUser(req).getUsername(), scope).stream().noneMatch(h -> id.equals(h.hostId())))
            throw new BizException(403, "当前记忆库无法访问这台主机");
    }

    private Long teamId(HttpServletRequest req) {
        String raw = req.getParameter("teamId");
        if (raw == null || raw.isBlank()) return null;
        try {
            long id = Long.parseLong(raw);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) { }
        throw new BizException(400, "运维组编号无效");
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

}
