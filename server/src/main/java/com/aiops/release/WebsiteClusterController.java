package com.aiops.release;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/releases")
public class WebsiteClusterController {
    private final WebsiteClusterService sites;
    private final WebsiteClusterWorker worker;
    private final UserRepositories.UserRepo users;
    private final WebsiteClusterDirectory directory;

    WebsiteClusterController(WebsiteClusterService sites,WebsiteClusterWorker worker,UserRepositories.UserRepo users,WebsiteClusterDirectory directory) {
        this.sites=sites;this.worker=worker;this.users=users;this.directory=directory;
    }
    private SysUser user(HttpServletRequest req) {
        var u=AuthInterceptor.currentUser(req,users);
        if(u==null)throw new BizException(401,"请重新登录");
        return u;
    }
    record Withdraw(String requestId,String expectedRequestId){}
    record Review(String expectedRequestId,boolean approve,String note){}
    record Current(String expectedRequestId){}

    @GetMapping("/website-clusters")
    public ApiResponse<WebsiteClusterDirectory.Directory> directory(HttpServletRequest req) {
        return ApiResponse.ok(directory.list(user(req)));
    }

    @GetMapping("/projects/{projectId}/website-clusters")
    public ApiResponse<List<WebsiteClusterService.Site>> list(@PathVariable String projectId,@RequestParam long hostId,HttpServletRequest req) {
        return ApiResponse.ok(sites.list(projectId,hostId,user(req)));
    }
    @PostMapping("/projects/{projectId}/website-clusters")
    public ApiResponse<WebsiteClusterService.Site> deploy(@PathVariable String projectId,@RequestBody WebsiteClusterService.Deploy body,HttpServletRequest req) {
        return ApiResponse.ok(sites.deploy(projectId,body,user(req)));
    }
    @PostMapping("/website-clusters/{id}/withdraw")
    public ApiResponse<WebsiteClusterService.Site> withdraw(@PathVariable String id,@RequestBody Withdraw body,HttpServletRequest req) {
        return ApiResponse.ok(sites.withdraw(id,body.requestId(),body.expectedRequestId(),user(req)));
    }
    @PostMapping("/website-clusters/{id}/review")
    public ApiResponse<WebsiteClusterService.Site> review(@PathVariable String id,@RequestBody Review body,HttpServletRequest req) {
        return ApiResponse.ok(sites.review(id,body.expectedRequestId(),user(req),body.approve(),body.note()));
    }
    @PostMapping("/website-clusters/{id}/reconcile")
    public ApiResponse<WebsiteClusterService.Site> reconcile(@PathVariable String id,@RequestBody Current body,HttpServletRequest req) {
        return ApiResponse.ok(worker.reconcile(id,body.expectedRequestId(),user(req)));
    }
}
