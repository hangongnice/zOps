package com.aiops.release;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/releases")
public class ReleaseController {
    private final ReleaseService releases;
    private final ReleaseWorker worker;
    private final UserRepositories.UserRepo users;
    private final ReleaseAiService ai;

    public ReleaseController(ReleaseService releases, ReleaseWorker worker, UserRepositories.UserRepo users,ReleaseAiService ai) {
        this.releases=releases;
        this.worker=worker;
        this.users=users;
        this.ai=ai;
    }
    private SysUser user(HttpServletRequest req) {
        var u=AuthInterceptor.currentUser(req,users);
        if (u==null) throw new BizException(401,"请重新登录");
        return u;
    }
    record NewProject(long hostId,String name,String kind) {}
    record NewRun(String targetId,String packageId,Long scheduledMs,boolean recovery,String requestId) {}
    record ReviewDecision(boolean approve,String note) {}
    record DraftRequest(long hostId,String projectId,String instruction) {}
    @PostMapping("/ai/draft")
    public ApiResponse<ReleaseAiService.Draft> draft(@RequestBody DraftRequest body,HttpServletRequest req) {
        return ApiResponse.ok(ai.draft(user(req),body.hostId(),body.projectId(),body.instruction()));
    }
    @GetMapping("/targets/{id}/difference")
    public ApiResponse<String> diff(@PathVariable String id,@RequestParam String packageId,HttpServletRequest req) {
        return ApiResponse.ok(ai.difference(user(req),id,packageId));
    }

    @PostMapping("/runs/{id}/review")
    public ApiResponse<Void> review(@PathVariable String id,@RequestBody ReviewDecision body,HttpServletRequest req) {
        releases.review(user(req),id,body.approve(),body.note());
        return ApiResponse.ok(null);
    }

    @GetMapping
    public ApiResponse<ReleaseService.Overview> overview(@RequestParam long hostId,HttpServletRequest req) {
        return ApiResponse.ok(releases.overview(hostId,user(req)));
    }
    @PostMapping("/projects")
    public ApiResponse<String> project(@RequestBody NewProject body,HttpServletRequest req) {
        return ApiResponse.ok(releases.create(user(req),body.hostId(),body.name(),body.kind()));
    }
    @PostMapping("/projects/{id}/targets")
    public ApiResponse<String> target(@PathVariable String id,@RequestBody ReleaseService.TargetForm body,HttpServletRequest req) {
        return ApiResponse.ok(releases.addTarget(user(req),id,body));
    }
    @PostMapping("/runs")
    public ApiResponse<String> schedule(@RequestBody NewRun body,HttpServletRequest req) {
        return ApiResponse.ok(releases.schedule(user(req),body.targetId(),body.packageId(),body.scheduledMs(),body.recovery(),body.requestId()));
    }
    @PostMapping("/packages/{id}/archive")
    public ApiResponse<Void> archive(@PathVariable String id,@RequestParam long hostId,HttpServletRequest req) {
        releases.archive(user(req),hostId,id);
        return ApiResponse.ok(null);
    }
    @PostMapping("/runs/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable String id,HttpServletRequest req) {
        releases.cancel(user(req),id);
        return ApiResponse.ok(null);
    }
    @PostMapping("/runs/{id}/reconcile")
    public ApiResponse<Void> reconcile(@PathVariable String id,HttpServletRequest req) {
        worker.reconcile(user(req),id);
        return ApiResponse.ok(null);
    }
}
