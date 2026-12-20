package com.aiops.k8s;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/k8s/clusters")
public class KubeWorkloadDraftController {
    private final KubeWorkloadDrafts drafts;
    private final UserRepositories.UserRepo users;

    public KubeWorkloadDraftController(KubeWorkloadDrafts drafts, UserRepositories.UserRepo users) {
        this.drafts = drafts;
        this.users = users;
    }

    @PostMapping("/{id}/workload-draft")
    public ApiResponse<?> draft(
            @PathVariable long id,
            @RequestBody KubeWorkloadDrafts.Request input,
            HttpServletRequest request) {
        var actor = AuthInterceptor.currentUser(request, users);
        if (actor == null) throw new BizException(401, "请先登录");
        return ApiResponse.ok(drafts.generate(id, input, actor));
    }
}
