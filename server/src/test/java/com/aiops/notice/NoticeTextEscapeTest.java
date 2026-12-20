package com.aiops.notice;

import com.aiops.common.HtmlEscape;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.Team;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 通知正文的转义。
 *
 * <p>回归背景：通知正文在页面上是 {@code v-html} 渲染的，而系统自动生成的通知里
 * 会拼接普通用户提交的文本（部署权限申请的「申请用途」）。
 * 未转义时，攻击者可以在用途里写脚本，管理员打开消息中心即被接管。
 */
@ExtendWith(MockitoExtension.class)
class NoticeTextEscapeTest {

    @Mock NoticeRepositories.NoticeRepo repo;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock TeamService teams;

    private NoticeService service;

    @BeforeEach
    void setUp() {
        service = new NoticeService(repo, userRepo);
        ReflectionTestUtils.setField(service, "teams", teams);
    }

    private AppNotice captureSaved() {
        ArgumentCaptor<AppNotice> captor = ArgumentCaptor.forClass(AppNotice.class);
        org.mockito.Mockito.verify(repo).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void htmlEscapeNeutralizesTagsAndAttributes() {
        assertEquals("&lt;img src=x onerror=alert(1)&gt;",
            HtmlEscape.text("<img src=x onerror=alert(1)>"));
        assertEquals("&lt;script&gt;alert(1)&lt;/script&gt;",
            HtmlEscape.text("<script>alert(1)</script>"));
        assertEquals("a &amp;&amp; b", HtmlEscape.text("a && b"));
        assertEquals("&quot;quoted&quot;", HtmlEscape.text("\"quoted\""));
    }

    @Test
    void htmlEscapePassesNullThrough() {
        assertEquals(null, HtmlEscape.text(null));
    }

    @Test
    void pushTextEscapesUserSuppliedContent() {
        when(repo.save(any(AppNotice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(teams.getUserTeams(1L)).thenReturn(List.of(new Team()));

        service.pushText(1L, "新的部署权限申请",
            "用户「bob」申请部署权限：<img src=x onerror=alert(1)>。请到「部署权限」页处理。",
            AppNotice.TYPE_DEPLOY_GRANT);

        AppNotice saved = captureSaved();
        assertTrue(saved.getContent().contains("&lt;img"), "尖括号必须被转义：" + saved.getContent());
        assertTrue(!saved.getContent().contains("<img"), "不允许出现可执行标签：" + saved.getContent());
    }

    @Test
    void pushTextToAdminsEscapesEveryRecipient() {
        SysUser admin = new SysUser();
        admin.setId(9L);
        admin.setUsername("root");
        admin.setRole(SysUser.ROLE_ADMIN);
        when(userRepo.findAllByOrderByIdAsc()).thenReturn(List.of(admin));
        when(repo.save(any(AppNotice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(teams.getUserTeams(9L)).thenReturn(List.of(new Team()));

        service.pushTextToAdmins("标题", "<svg onload=alert(1)>", AppNotice.TYPE_DEPLOY_GRANT);

        AppNotice saved = captureSaved();
        assertTrue(!saved.getContent().contains("<svg"), "不允许出现可执行标签：" + saved.getContent());
    }
}
