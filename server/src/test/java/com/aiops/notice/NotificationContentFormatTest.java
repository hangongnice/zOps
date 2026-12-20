package com.aiops.notice;

import com.aiops.common.HtmlEscape;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.TeamRepository;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationContentFormatTest {
    @Test void systemAndTeamAreDecodedOnceWhileAnnouncementsStayRichText() {
        var service = mock(NoticeService.class);
        var user = new SysUser(); user.setId(3L);
        var request = new MockHttpServletRequest(); request.setAttribute(AuthInterceptor.ATTR_USER, user);
        String raw = "主机 <node> & \"name\" 'x' &lt;原文&gt;";
        AppNotice system = notice("ALERT_PERSONAL", HtmlEscape.text(raw));
        AppNotice team = notice("TEAM", HtmlEscape.text(raw));
        AppNotice announcement = notice("ANNOUNCEMENT", "<p>公告 <strong>加粗</strong> &amp; <a href=\"https://example.com\">链接</a></p>");
        when(service.listForUser(3L, null, 50)).thenReturn(List.of(system, team, announcement));
        var controller = new NotificationController(service, mock(UserRepositories.UserRepo.class),
            mock(TeamRepository.class), mock(AuthInterceptor.class));
        var rows = controller.my(null, null, null, request).getData();
        assertEquals(raw, rows.get(0).content()); assertFalse(rows.get(0).contentIsHtml());
        assertEquals(raw, rows.get(1).content()); assertFalse(rows.get(1).contentIsHtml());
        assertEquals(announcement.getContent(), rows.get(2).content()); assertTrue(rows.get(2).contentIsHtml());
        // 旧客户端只读取既有 content/type 字段，新增布尔字段不改变这些键。
        var json = new tools.jackson.databind.ObjectMapper().valueToTree(rows.get(0));
        assertEquals(raw, json.get("content").asString());
        assertEquals("ALERT", json.get("type").asString());
        assertFalse(json.get("contentIsHtml").asBoolean());
    }
    @Test void cursorPageReturnsGlobalUnreadAndUsesLastVisibleId() {
        var service = mock(NoticeService.class);
        var user = new SysUser(); user.setId(3L);
        var request = new MockHttpServletRequest(); request.setAttribute(AuthInterceptor.ATTR_USER, user);
        var controller = new NotificationController(service, mock(UserRepositories.UserRepo.class),
                mock(TeamRepository.class), mock(AuthInterceptor.class));
        var rows = new java.util.ArrayList<AppNotice>();
        for (long id = 51; id > 0; id--) {
            var row = notice("SYSTEM", "内容");
            row.setId(id);
            row.setRead(id == 1 ? 0 : 1);
            rows.add(row);
        }
        when(service.page(3L, null, 51)).thenReturn(rows);
        when(service.page(3L, 2L, 51)).thenReturn(List.of(rows.getLast()));
        when(service.unread(3L)).thenReturn(1L);
        var first = controller.page(null, request).getData();
        assertEquals(50, first.items().size());
        assertEquals(1, first.unreadCount());
        assertTrue(first.items().stream().allMatch(NotificationController.NotificationView::read));
        assertEquals(2L, first.nextBeforeId());
        var last = controller.page(first.nextBeforeId(), request).getData();
        assertNull(last.nextBeforeId());
        assertEquals(1L, last.items().getFirst().id());
        assertFalse(last.items().getFirst().read());
    }

    @Test void pageReusesUnreadCountOnlyForEquivalentFilters() {
        var user = new SysUser(); user.setId(3L);
        var request = new MockHttpServletRequest(); request.setAttribute(AuthInterceptor.ATTR_USER, user);
        for (var filter : new InboxFilter[]{null, new InboxFilter(null,null,null,null,null),
                new InboxFilter(null,null,null,true," "), new InboxFilter(7L,null,null,false,null),
                new InboxFilter(null,"personal",null,true,null), new InboxFilter(null,null,"work",null,null),
                new InboxFilter(null,null,null,null,"abc")}) {
            var service = mock(NoticeService.class);
            var controller = new NotificationController(service, mock(UserRepositories.UserRepo.class),
                    mock(TeamRepository.class), mock(AuthInterceptor.class));
            when(service.unread(3L)).thenReturn(9L);
            when(service.matched(3L, filter, Long.MAX_VALUE)).thenReturn(2L);
            var page = controller.page(null, filter, request).getData();
            boolean narrowed = filter != null && (filter.teamId() != null || filter.scope() != null ||
                filter.category() != null || "abc".equals(filter.q()));
            assertEquals(9L, page.unreadCount());
            assertEquals(narrowed ? 2L : 9L, page.matchedUnreadCount());
            verify(service, times(1)).unread(3L);
            verify(service, times(narrowed ? 1 : 0)).matched(3L, filter, Long.MAX_VALUE);
        }
    }

    private AppNotice notice(String type, String content) {
        var n = new AppNotice(); n.setType(type); n.setTitle("title"); n.setContent(content); return n;
    }
}
