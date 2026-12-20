package com.aiops.team.work;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/teams/{teamId}/work")
public class TeamWorkController {
    private final TeamWorkService work;
    private final KnowledgeReviewService knowledge;
    private final UserRepo users;

    public TeamWorkController(TeamWorkService work, KnowledgeReviewService knowledge, UserRepo users) {
        this.work=work; this.knowledge=knowledge; this.users=users;
    }

    private SysUser user(HttpServletRequest req) {
        var u = AuthInterceptor.currentUser(req,users);
        if (u==null) throw new BizException(401,"请重新登录");
        return u;
    }

    @GetMapping
    public ApiResponse<TeamWorkService.Board> board(@PathVariable Long teamId,HttpServletRequest req) {
        return ApiResponse.ok(work.board(teamId,user(req)));
    }

    @PostMapping("/changes")
    public ApiResponse<TeamWorkService.Card> open(@PathVariable Long teamId,
            @RequestBody TeamWorkService.Open input,HttpServletRequest req) {
        return ApiResponse.ok(work.open(teamId,input,user(req)));
    }

    @GetMapping("/changes/{id}")
    public ApiResponse<TeamWorkService.Detail> detail(@PathVariable Long teamId,@PathVariable Long id,HttpServletRequest req) {
        return ApiResponse.ok(work.detail(teamId,id,user(req)));
    }

    @PostMapping("/changes/{id}/actions")
    public ApiResponse<TeamWorkService.Card> update(@PathVariable Long teamId,@PathVariable Long id,
            @RequestBody TeamWorkService.Action action,HttpServletRequest req) {
        return ApiResponse.ok(work.update(teamId,id,action,user(req)));
    }

    @GetMapping("/proposals")
    public ApiResponse<List<KnowledgeReviewService.Proposal>> proposals(@PathVariable Long teamId,HttpServletRequest req) {
        return ApiResponse.ok(knowledge.list(teamId,user(req)));
    }

    @PostMapping("/proposals")
    public ApiResponse<KnowledgeReviewService.Proposal> submit(@PathVariable Long teamId,
            @RequestBody KnowledgeReviewService.Draft draft,HttpServletRequest req) {
        return ApiResponse.ok(knowledge.submit(teamId,draft,user(req)));
    }

    @PostMapping("/proposals/{id}/decision")
    public ApiResponse<KnowledgeReviewService.Proposal> decide(@PathVariable Long teamId,@PathVariable Long id,
            @RequestBody KnowledgeReviewService.Decision action,HttpServletRequest req) {
        return ApiResponse.ok(knowledge.decide(teamId,id,action,user(req)));
    }
}
