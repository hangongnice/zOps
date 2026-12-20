package com.aiops.notice;

import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class NoticeReliabilityIntegrationTest {
    @Autowired NoticeService service;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.NoticeRepo notices;

    private SysUser user(String username) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setNickname(username);
        user.setPassword("test-password-hash");
        user.setStatus(1);
        user.setRole(SysUser.ROLE_USER);
        return users.saveAndFlush(user);
    }

    @Test
    void sameTitleBroadcastsAreRevokedByBatchNotTitle() {
        SysUser owner = user("notice_review_owner");
        service.broadcast("same title", "first");
        service.broadcast("same title", "second");
        List<AppNotice> rows = service.page(owner.getId(), null, 10);
        assertEquals(2, rows.size());
        assertNotEquals(rows.get(0).getAnnouncementId(), rows.get(1).getAnnouncementId());
        service.revokeBroadcast(rows.get(0).getId(), owner.getId());
        notices.flush();
        List<AppNotice> remaining = service.page(owner.getId(), null, 10);
        assertEquals(1, remaining.size());
        assertEquals("first", remaining.get(0).getContent());
    }

    @Test
    void pagingAndReadBoundaryPreserveNewerUnreadMessages() {
        SysUser owner = user("notice_review_paging");
        for (int i = 0; i < 52; i++) service.push(owner.getId(), "notice " + i, "", "SYSTEM");
        List<AppNotice> first = service.page(owner.getId(), null, 50);
        assertEquals(50, first.size());
        assertEquals(2, service.page(owner.getId(), first.get(49).getId(), 50).size());
        assertEquals(52, service.unread(owner.getId()));
        long boundary = first.get(0).getId();
        service.push(owner.getId(), "arrived later", "", "SYSTEM");
        assertEquals(52, service.markReadThrough(owner.getId(), boundary));
        notices.flush();
        assertEquals(1, service.unread(owner.getId()));
    }
}
