package com.aiops.hostlog;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 被管主机系统日志的只读接口。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/host-logs")
public class HostLogController {

    private final HostLogService service;
    private final UserRepositories.UserRepo userRepo;

    public HostLogController(HostLogService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public record LogView(String type, int lines, String text) {
    }

    /**
     * 结构化视图：表格用的「时间 / 优先级 / 服务 / 消息」四列。
     *
     * <p>与 {@code tail} 读同一份日志，只是把文本拆成行 —— 页面上要能按级别、
     * 按服务筛，纯文本做不到。解析完全在服务端，前端不再写一遍正则。
     */
    public record StructuredView(String type, int count, List<Map<String, Object>> items,
                                 List<String> services) {
    }

    /** 解析结果也给一份结构化版本，供日志审计页的主机日志表格使用。 */
    @GetMapping("/parsed")
    public ApiResponse<StructuredView> parsed(@PathVariable Long hostId,
                                              @RequestParam(defaultValue = "syslog") String type,
                                              @RequestParam(defaultValue = "200") int lines,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) String priority,
                                              @RequestParam(required = false) String serviceName,
                                              HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        int n = HostLogService.normalizedLines(lines);
        // 多读一些再筛：按服务筛完可能只剩几条，先截断就没什么好筛的了
        String text = service.tail(hostId, type, n, u.getUsername());
        List<HostLogParser.Line> parsed =
            HostLogParser.parse(text, java.time.LocalDate.now().getYear());

        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase();
        String lv = priority == null || priority.isBlank() ? null : priority.trim();
        String svc = serviceName == null || serviceName.isBlank() ? null : serviceName.trim();

        List<Map<String, Object>> items = new ArrayList<>();
        for (HostLogParser.Line l : parsed) {
            if (lv != null && !lv.equals(l.priority())) {
                continue;
            }
            if (svc != null && !svc.equals(l.service())) {
                continue;
            }
            if (kw != null) {
                String all = (l.message() + " " + l.service()).toLowerCase();
                if (!all.contains(kw)) {
                    continue;
                }
            }
            items.add(HostLogParser.toMap(l));
        }
        return ApiResponse.ok(new StructuredView(type, items.size(), items,
            HostLogParser.services(parsed)));
    }

    /**
     * @param type  syslog / auth / ssh
     * @param lines 行数，服务端夹到 50–1000
     */
    @GetMapping
    public ApiResponse<LogView> tail(@PathVariable Long hostId,
                                     @RequestParam(defaultValue = "syslog") String type,
                                     @RequestParam(defaultValue = "200") int lines,
                                     HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        int n = HostLogService.normalizedLines(lines);
        String text = service.tail(hostId, type, n, u.getUsername());
        return ApiResponse.ok(new LogView(type, n, text));
    }
}
