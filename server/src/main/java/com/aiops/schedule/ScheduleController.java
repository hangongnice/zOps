package com.aiops.schedule;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.common.CronSupport;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 定时任务管理。 */
@RestController
@RequestMapping("/api/schedules")
public class ScheduleController {

    private final ScheduleService service;
    private final UserRepositories.UserRepo userRepo;
    private final com.aiops.user.IdentityPolicy identity;

    public ScheduleController(ScheduleService service, UserRepositories.UserRepo userRepo, com.aiops.user.IdentityPolicy identity) {
        this.service = service;
        this.userRepo = userRepo;
        this.identity = identity;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(service.list(u.getUsername(), identity.isPlatformAdmin(u))
            .stream().map(this::view).toList());
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody ScheduledTask req,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(view(service.create(req, u.getUsername())));
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id,
                                                   @RequestBody ScheduledTask req,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(view(service.update(id, req, u.getUsername())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest http) {
        SysUser u = requireUser(http);
        service.delete(id, u.getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/run")
    public ApiResponse<Map<String, Object>> run(@PathVariable Long id, HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(service.runNow(id, u.getUsername()));
    }

    @GetMapping("/runs")
    public ApiResponse<List<ScheduleService.TaskRunView>> recentRuns(HttpServletRequest http) {
        SysUser viewer = requireUser(http);
        return ApiResponse.ok(service.recentHistory(viewer.getUsername(), identity.isPlatformAdmin(viewer)));
    }

    @GetMapping("/{id}/runs")
    public ApiResponse<List<ScheduleRun>> runs(@PathVariable Long id, HttpServletRequest http) {
        SysUser viewer = requireUser(http);
        return ApiResponse.ok(service.history(id, viewer.getUsername(), identity.isPlatformAdmin(viewer)));
    }

    /** 导入任务包。同名任务跳过并回报，不覆盖已有任务。 */
    @PostMapping("/import")
    public ApiResponse<ScheduleService.ImportResult> importTasks(
        @RequestBody List<ScheduledTask> body, HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(service.importAll(body, u.getUsername()));
    }

    private Map<String, Object> view(ScheduledTask t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("groupName", t.getGroupName());
        m.put("cronExpr", t.getCronExpr());
        m.put("nextPlannedAt", Integer.valueOf(1).equals(t.getEnabled())
            ? CronSupport.nextOccurrence(t.getCronExpr(), java.time.ZonedDateTime.now()) : null);
        m.put("hostId", t.getHostId());
        m.put("command", t.getCommand());
        m.put("enabled", t.getEnabled());
        m.put("createdBy", t.getCreatedBy());
        m.put("lastRunAt", t.getLastRunAt());
        m.put("lastSuccess", t.getLastSuccess());
        m.put("lastResult", t.getLastResult());
        return m;
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
