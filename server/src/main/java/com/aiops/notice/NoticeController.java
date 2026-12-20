package com.aiops.notice;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 站内通知：审批结果与管理员公告。 */
@RestController
@RequestMapping("/api/notices")
public class NoticeController {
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


    private final NoticeService service;
    private final UserRepositories.UserRepo userRepo;

    public NoticeController(NoticeService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(HttpServletRequest http) {
        SysUser u = requireUser(http);
        return ApiResponse.ok(service.list(u.getId()).stream().map(this::view).toList());
    }

    @GetMapping("/page")
    public ApiResponse<Map<String, Object>> page(@RequestParam(required = false) Long beforeId,
                                                  HttpServletRequest http) {
        SysUser u = requireUser(http);
        List<AppNotice> rows = service.page(u.getId(), beforeId, 51);
        boolean more = rows.size() > 50;
        List<AppNotice> visible = more ? rows.subList(0, 50) : rows;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", visible.stream().map(this::view).toList());
        data.put("hasMore", more);
        data.put("nextBeforeId", visible.isEmpty() ? null : visible.get(visible.size() - 1).getId());
        data.put("unreadCount", service.unread(u.getId()));
        return ApiResponse.ok(data);
    }

    @GetMapping("/unread")
    public ApiResponse<Map<String, Object>> unread(HttpServletRequest http) {
        SysUser u = requireUser(http);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", service.unread(u.getId()));
        return ApiResponse.ok(m);
    }

    @PostMapping("/{id}/read")
    public ApiResponse<Void> read(@PathVariable Long id, HttpServletRequest http) {
        SysUser u = requireUser(http);
        service.markRead(id, u.getId());
        return ApiResponse.ok(null);
    }

    @PostMapping("/read-all")
    public ApiResponse<Map<String, Object>> readAll(@RequestParam(required = false) Long throughId,
                                                     HttpServletRequest http) {
        SysUser u = requireUser(http);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("count", throughId == null ? service.markAllRead(u.getId()) : service.markReadThrough(u.getId(), throughId));
        return ApiResponse.ok(m);
    }

    /** 管理员广播公告给所有账号。 */
    @PostMapping("/broadcast")
    public ApiResponse<Map<String, Object>> broadcast(@RequestBody BroadcastPayload req,
                                                      HttpServletRequest http) {
        SysUser u = requireUser(http);
        if (!effectiveAdmin(u)) {
            throw new BizException(403, "只有管理员可以发布公告");
        }
        int count = service.broadcast(req.title(), req.content());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sent", count);
        return ApiResponse.ok(m);
    }

    /** 管理员撤回公告：按本人的通知 ID 定位唯一公告批次。 */
    @DeleteMapping("/announcement/{id}")
    public ApiResponse<Map<String, Object>> revoke(@PathVariable Long id,
                                                   HttpServletRequest http) {
        SysUser u = requireUser(http);
        if (!effectiveAdmin(u)) {
            throw new BizException(403, "只有管理员可以撤回公告");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("deleted", service.revokeBroadcast(id, u.getId()));
        return ApiResponse.ok(m);
    }

    private Map<String, Object> view(AppNotice n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.getId());
        m.put("title", n.getTitle());
        m.put("content", n.getContent());
        m.put("type", n.getType());
        m.put("canRevoke", n.getAnnouncementId() != null);
        m.put("read", n.getRead() != null && n.getRead() == 1);
        m.put("createdAt", n.getCreatedAt());
        return m;
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public record BroadcastPayload(String title, String content) {
        @Override public String toString() { return "BroadcastPayload"; }
    }
}
