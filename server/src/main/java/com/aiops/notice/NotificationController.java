package com.aiops.notice;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.Team;
import com.aiops.team.TeamRepository;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 通知中心接口（企业版）。
 *
 * <p>复用站内通知表 {@code notification}（实体 {@link AppNotice}），为前端通知中心
 * 提供统一的列表 / 已读 / 删除 / 未读数接口。团队广播的通知仍按「每个成员一行」
 * 落库，因此查询只需要过滤当前用户。
 */
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NoticeService service;
    private final UserRepositories.UserRepo userRepo;
    private final TeamRepository teamRepo;
    private final AuthInterceptor auth;

    public NotificationController(NoticeService service,
                                  UserRepositories.UserRepo userRepo,
                                  TeamRepository teamRepo,
                                  AuthInterceptor auth) {
        this.service = service;
        this.userRepo = userRepo;
        this.teamRepo = teamRepo;
        this.auth = auth;
    }

    /** 为通知 WebSocket 签发一次性票据。 */
    @PostMapping("/ticket")
    public ApiResponse<Map<String, String>> ticket(HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        String ticket = auth.issue(user.getUsername(), null, System.currentTimeMillis(),
                AuthInterceptor.TicketPurpose.NOTIFICATION);
        return ApiResponse.ok(Map.of("ticket", ticket));
    }

    @GetMapping("/my")
    public ApiResponse<List<NotificationView>> my(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Boolean read,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        Integer readFlag = read == null ? null : (read ? 1 : 0);
        List<AppNotice> notices = service.listForUser(user.getId(), readFlag, limit == null ? 50 : limit);
        String wantedType = type == null || type.isBlank() ? null : type.trim().toUpperCase();
        return ApiResponse.ok(views(notices, wantedType));
    }

    public record NotificationPage(List<NotificationView> items, Long nextBeforeId, long unreadCount,
                                   long matchedUnreadCount, Long throughId) {}

    public ApiResponse<NotificationPage> page(Long beforeId, HttpServletRequest request) {
        return page(beforeId, null, request);
    }

    @PostMapping("/read-matching")
    public ApiResponse<Map<String,Integer>> readMatching(@RequestParam long throughId, @RequestBody InboxFilter filter,
                                                         HttpServletRequest request) {
        return ApiResponse.ok(Map.of("count", service.readMatching(currentUser(request).getId(), filter, throughId)));
    }

    @GetMapping("/page")
    public ApiResponse<NotificationPage> page(@RequestParam(required = false) Long beforeId,
            @org.springframework.web.bind.annotation.ModelAttribute InboxFilter filter, HttpServletRequest request) {
        SysUser user = currentUser(request);
        List<AppNotice> rows = filter == null ? service.page(user.getId(), beforeId, 51) : service.filtered(user.getId(),filter,beforeId);
        boolean more = rows.size() > 50;
        List<AppNotice> items = more ? rows.subList(0, 50) : rows;
        long unread = service.unread(user.getId());
        long matched = filter == null || filter.includesAllUnread()
                ? unread : service.matched(user.getId(), filter, Long.MAX_VALUE);
        return ApiResponse.ok(new NotificationPage(views(items, null), more ? items.getLast().getId() : null,
                unread, matched,
                items.isEmpty() ? null : items.getFirst().getId()));
    }

    private List<NotificationView> views(List<AppNotice> notices, String wantedType) {
        Map<Long, String> teamNames = teamNames(notices);
        Map<Long,String> actors = new HashMap<>();
        var ids = notices.stream().map(AppNotice::getActorUserId).filter(java.util.Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) userRepo.findAllById(ids).forEach(u -> actors.put(u.getId(), u.getUsername()));
        List<NotificationView> views = new ArrayList<>();
        for (AppNotice n : notices) {
            String uiType = uiType(n.getType());
            if (wantedType != null && !wantedType.equals(uiType)) {
                continue;
            }
            String scope = n.getScope();
            if (scope == null || scope.isBlank()) {
                scope = n.getTeamId() == null ? "PERSONAL" : "TEAM";
            }
            views.add(new NotificationView(
                    n.getId(),
                    uiType,
                    n.getTitle(),
                    contentForNotification(n),
                    AppNotice.TYPE_ANNOUNCEMENT.equals(n.getType()),
                    n.getTeamId(),
                    n.getTeamId() == null ? null : teamNames.get(n.getTeamId()),
                    scope,
                    n.getRead() != null && n.getRead() != 0,
                    n.getCreatedAt(), handoffId(n), n.getType(), n.getEventCode(), n.getRefType(), n.getRefId(),
                    actors.get(n.getActorUserId()), AppNotice.TYPE_ANNOUNCEMENT.equals(n.getType()) && n.getAnnouncementId()!=null
            ));
        }
        return views;
    }

    @PostMapping("/mark-read")
    public ApiResponse<Void> markRead(@RequestBody MarkReadRequest body, HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        service.markReadBatch(user.getId(), body == null ? null : body.notificationIds());
        return ApiResponse.ok(null);
    }

    @PostMapping("/mark-all-read")
    public ApiResponse<Void> markAllRead(HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        service.markAllRead(user.getId());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        service.deleteForUser(user.getId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Object>> unreadCount(HttpServletRequest httpReq) {
        SysUser user = currentUser(httpReq);
        return ApiResponse.ok(Map.of("count", service.unread(user.getId())));
    }

    private SysUser currentUser(HttpServletRequest req) {
        SysUser user = AuthInterceptor.currentUser(req, userRepo);
        if (user == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return user;
    }

    private Map<Long, String> teamNames(List<AppNotice> notices) {
        List<Long> ids = notices.stream()
                .map(AppNotice::getTeamId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        for (Team team : teamRepo.findAllById(ids)) {
            names.put(team.getId(), team.getName());
        }
        return names;
    }

    /** 把历史通知类型映射成通知中心使用的四类。 */
    private static String uiType(String type) {
        if (type == null) {
            return "SYSTEM";
        }
        return switch (type) {
            case "TEAM", "INVITE", "ALERT", "SYSTEM" -> type;
            case "TEAM_HANDOFF" -> "HANDOFF";
            case "TEAM_APPROVAL", "TEAM_WORK", "TEAM_ANNOUNCEMENT" -> "TEAM";
            case "ALERT_PERSONAL", "ALERT_GOVERNANCE" -> "ALERT";
            default -> "SYSTEM";
        };
    }

    /** 系统通知入库时转义；通知中心客户端按纯文本展示，解码一次。公告保留 HTML。 */
    private static String contentForNotification(AppNotice notice) {
        String content = notice.getContent();
        if (content == null) return "";
        return AppNotice.TYPE_ANNOUNCEMENT.equals(notice.getType())
            ? content : org.springframework.web.util.HtmlUtils.htmlUnescape(content);
    }

    private static Long handoffId(AppNotice notice) {
        if (!"TEAM_HANDOFF".equals(notice.getType())) return null;
        if (notice.getRefId()!=null) return notice.getRefId();
        try { return Long.valueOf(notice.getContent()); }
        catch (NumberFormatException e) { return null; }
    }

    public record MarkReadRequest(List<Long> notificationIds) {
    }

    public record NotificationView(
            Long id,
            String type,
            String title,
            String content,
            boolean contentIsHtml,
            Long teamId,
            String teamName,
            String scope,
            boolean read,
            Instant createdAt,
            Long handoffId, String sourceType, String eventCode, String refType, Long refId, String actorName, boolean canRevoke
    ) {
    }
}
