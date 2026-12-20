package com.aiops.memory;

import com.aiops.common.BizException;
import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserMemoryServiceTest {

    private static final Long USER = 7L;
    private static final Long OTHER = 9L;

    @Test
    void update_rejectsOtherUsersItem() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory m = new UserMemory();
        m.setId(1L);
        m.setUserId(OTHER);
        when(repo.findById(1L)).thenReturn(Optional.of(m));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        BizException e = assertThrows(BizException.class,
            () -> svc.update(1L, USER, "改内容", null, null));
        assertEquals(403, e.getCode());
    }

    @Test
    void add_trimsAndCapsLength() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(any(), any()))
            .thenReturn(List.of());

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        UserMemory m = svc.add(USER, "x".repeat(300), "STYLE", null);

        assertEquals(200, m.getContent().length());
        assertEquals("STYLE", m.getCategory());
    }

    @Test
    void add_rejectsBlankContent() {
        UserMemoryService svc = new UserMemoryService(
            mock(MemoryRepositories.UserMemoryRepo.class), mock(UserRepositories.UserRepo.class));
        assertThrows(BizException.class, () -> svc.add(USER, "   ", null, null));
    }

    @Test
    void mergeExtracted_skipsNearDuplicates() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory existing = new UserMemory();
        existing.setUserId(USER);
        existing.setContent("主要管理电商系统，核心服务是 nginx + mysql");
        when(repo.findByUserIdOrderByUpdatedAtDesc(USER)).thenReturn(new java.util.ArrayList<>(List.of(existing)));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(any(), any()))
            .thenReturn(new java.util.ArrayList<>(List.of(existing)));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        int added = svc.mergeExtracted(USER, 1L, List.of(
            "主要管理电商系统，核心服务是 nginx + mysql",
            "回答偏好简短",
            "回答偏好简短"));

        assertEquals(1, added);
    }

    @Test
    void extractedStyleIsGlobalAndEnvironmentStaysOnItsHost() {
        var repo = mock(MemoryRepositories.UserMemoryRepo.class);
        var svc = new UserMemoryService(repo,mock(UserRepositories.UserRepo.class));
        assertEquals(2,svc.mergeExtracted(USER,8L,List.of("STYLE|回答先给结论","ENV|系统为 Debian"),9L));
        org.mockito.Mockito.verify(repo).save(org.mockito.ArgumentMatchers.argThat((UserMemory m) -> m.getHostId()==null && "STYLE".equals(m.getCategory()) && "回答先给结论".equals(m.getContent())));
        org.mockito.Mockito.verify(repo).save(org.mockito.ArgumentMatchers.argThat((UserMemory m) -> Long.valueOf(9).equals(m.getHostId()) && "ENV".equals(m.getCategory())));
    }

    @Test
    void renderForPrompt_includesOnlyEnabledItems() {
        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        com.aiops.user.SysUser u = new com.aiops.user.SysUser();
        u.setId(USER);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(u));

        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory m = new UserMemory();
        m.setContent("回答偏好先结论后命令");
        when(repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(USER, 1))
            .thenReturn(List.of(m));

        String text = new UserMemoryService(repo, userRepo).renderForPrompt("alice");
        assertTrue(text.contains("用户偏好"));
        assertTrue(text.contains("回答偏好先结论后命令"));
    }

    @Test
    void scopedPreferencesSeparateHostFactsAndKeepLegacyGlobalRows() {
        var repo = mock(MemoryRepositories.UserMemoryRepo.class);
        var svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        var scope = new MemoryScopeService.Scope(USER, null);
        var a = new UserMemory(); a.setHostId(7L); a.setContent("主机甲 Debian");
        var b = new UserMemory(); b.setHostId(8L); b.setContent("主机乙 Ubuntu");
        var global = new UserMemory(); global.setContent("通用习惯");
        when(repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(USER,1)).thenReturn(List.of(global,b,a));
        assertEquals(List.of(a,global), svc.searchForScope(scope,"",20,7L));
        assertEquals(List.of(global), svc.searchForScope(scope,"",20,null));
        assertTrue(svc.searchForScope(scope,"Ubuntu",20,7L).isEmpty());
    }

    @Test
    void renderForPrompt_returnsEmptyForUnknownUser() {
        UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
        when(userRepo.findByUsername("ghost")).thenReturn(Optional.empty());
        assertEquals("", new UserMemoryService(
            mock(MemoryRepositories.UserMemoryRepo.class), userRepo).renderForPrompt("ghost"));
    }

    @Test
    void saveManual_updatesSimilarExistingInsteadOfAdding() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory existing = new UserMemory();
        existing.setUserId(USER);
        existing.setContent("主要管理 Debian 13 与 Docker");
        existing.setEnabled(1);
        when(repo.findByUserIdOrderByUpdatedAtDesc(USER))
            .thenReturn(new ArrayList<>(List.of(existing)));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        String msg = svc.saveManual(USER, "主要管理 Debian 13 与 Docker", "ENV");

        assertTrue(msg.contains("已经存在"), "相同内容应识别为已有记忆：" + msg);
        verify(repo, never()).save(any());
    }

    @Test
    void saveManual_mergesSemanticallySimilarEntry() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory existing = new UserMemory();
        existing.setUserId(USER);
        existing.setContent("表达偏好是先给结论，再展开细节");
        existing.setEnabled(1);
        when(repo.findByUserIdOrderByUpdatedAtDesc(USER))
            .thenReturn(new ArrayList<>(List.of(existing)));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        String msg = svc.saveManual(USER, "回答先给结论，再给细节。", "STYLE");

        assertTrue(msg.contains("已更新已有记忆"), "同义改写应合并而不是新增：" + msg);
        assertEquals("回答先给结论，再给细节。", existing.getContent());
    }

    @Test
    void saveManual_addsNewEntryWithCategory() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        when(repo.findByUserIdOrderByUpdatedAtDesc(USER))
            .thenReturn(new ArrayList<>());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        String msg = svc.saveManual(USER, "回答偏好先结论后细节", "STYLE");

        assertTrue(msg.contains("已记住"), msg);
        verify(repo).save(any(UserMemory.class));
    }

    @Test
    void search_matchesAnyKeyword() {
        MemoryRepositories.UserMemoryRepo repo = mock(MemoryRepositories.UserMemoryRepo.class);
        UserMemory a = new UserMemory();
        a.setContent("关注磁盘告警");
        UserMemory b = new UserMemory();
        b.setContent("关注内存压力");
        when(repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(USER, 1))
            .thenReturn(List.of(a, b));

        UserMemoryService svc = new UserMemoryService(repo, mock(UserRepositories.UserRepo.class));
        assertEquals(2, svc.search(USER, "磁盘 内存", 10).size());
        assertEquals(1, svc.search(USER, "磁盘", 10).size());
    }
}
