package com.aiops.inspect;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 巡检策略与执行记录的对外接口。 */
@RestController
@RequestMapping("/api/inspections")
public class InspectionController {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private static final Logger log = LoggerFactory.getLogger(InspectionController.class);

    private final InspectionService service;
    private final InspectionEngine engine;
    private final UserRepositories.UserRepo userRepo;
    private final TaskExecutor executor;

    public InspectionController(InspectionService service, InspectionEngine engine,
                                UserRepositories.UserRepo userRepo,
                                @Qualifier("orchestratorExecutor") TaskExecutor executor) {
        this.service = service;
        this.engine = engine;
        this.userRepo = userRepo;
        this.executor = executor;
    }

    @GetMapping("/policies")
    public ApiResponse<List<InspectionPolicy>> policies(HttpServletRequest req) {
        String user = user(req);
        return ApiResponse.ok(service.list(user, isAdmin(req)));
    }

    @PostMapping("/policies")
    public ApiResponse<InspectionPolicy> create(@RequestBody InspectionPolicy body,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String requestKey,
                                                HttpServletRequest req) {
        String operator = user(req);
        try {
            return ApiResponse.ok(service.create(body, operator, requestKey));
        } catch (DataIntegrityViolationException e) {
            // 唯一索引发生竞争时，创建事务已经回滚，另起只读事务取胜出的结果。
            InspectionPolicy existing = service.matchingCreation(body, operator, requestKey);
            if (existing != null) return ApiResponse.ok(existing);
            throw e;
        }
    }

    @PutMapping("/policies/{id}")
    public ApiResponse<InspectionPolicy> update(@PathVariable Long id,
                                                @RequestBody InspectionPolicy body,
                                                HttpServletRequest req) {
        return ApiResponse.ok(service.update(id, body, user(req)));
    }

    @DeleteMapping("/policies/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        service.delete(id, user(req));
        return ApiResponse.ok(null);
    }

    @PostMapping("/policies/{id}/run")
    public ApiResponse<Map<String, Object>> runNow(@PathVariable Long id,
                                                   HttpServletRequest req) {
        String user = user(req);
        InspectionPolicy p = service.requireExecutable(id, user);
        // 一轮巡检要跑完整 AI 诊断（实测约 30 秒），同步返回必然撞上前端 15 秒超时；
        // 丢进编排池立即返回，结果去「巡检看板」看。
        long acceptedAt = System.currentTimeMillis();
        long afterRunId;
        if (!engine.reserve(p.getId())) throw new BizException(409, "该策略已经在执行，请等待完成");
        try {
            // 数据库时间可能只精确到秒，持有策略租约后记录上一轮的最后一条 ID。
            afterRunId = engine.lastRunId(p.getId());
            executor.execute(() -> {
                try { engine.runReservedPolicy(p); }
                catch (RuntimeException e) { log.warn("手动巡检失败 policy={}：{}", p.getId(), e.getMessage()); }
            });
        } catch (RuntimeException e) {
            engine.release(p.getId());
            throw new BizException(429, "巡检服务繁忙，请稍后重试");
        }
        return ApiResponse.ok(Map.of("ok", true, "acceptedAt", acceptedAt, "afterRunId", afterRunId,
            "hostIds", InspectionService.parseHostIds(p.getHostIds())));
    }

    @GetMapping("/latest")
    public ApiResponse<List<InspectionRun>> latest(HttpServletRequest req) {
        String username = user(req);
        return ApiResponse.ok(engine.latestRuns(username, isAdmin(req)));
    }

    @GetMapping("/runs")
    public ApiResponse<List<InspectionRun>> runs(@RequestParam(required = false) Long hostId,
                                                 @RequestParam(required = false) Long policyId,
                                                 HttpServletRequest req) {
        String username = user(req);
        return ApiResponse.ok(engine.recentRuns(hostId, policyId, username, isAdmin(req)));
    }

    private static String user(HttpServletRequest req) {
        return (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
    }

    private boolean isAdmin(HttpServletRequest req) {
        com.aiops.user.SysUser u = AuthInterceptor.currentUser(req, userRepo);
        return effectiveAdmin(u);
    }
}
