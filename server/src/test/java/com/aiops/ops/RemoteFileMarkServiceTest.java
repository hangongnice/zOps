package com.aiops.ops;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 文件备注与收藏夹的规则回归。
 *
 * <p>重点：空备注即删除、备注按主机共享、收藏按账号隔离，
 * 以及「路径必须先归一化再判长度/黑名单」这几条。
 */
@ExtendWith(MockitoExtension.class)
class RemoteFileMarkServiceTest {

    @Mock FileRemarkRepo remarkRepo;
    @Mock FileFavoriteRepo favoriteRepo;

    private RemoteFileMarkService service;

    @BeforeEach
    void setUp() {
        service = new RemoteFileMarkService(remarkRepo, favoriteRepo);
    }

    @ParameterizedTest
    @ValueSource(strings = {"   ", "", "\t", " \n "})
    @DisplayName("空备注即删除，且路径先归一化")
    void blankRemarkDeletes(String blank) {
        assertEquals("/tmp/app.log", service.saveRemark(1L, "//tmp//app.log", blank, "alice"));
        verify(remarkRepo).deleteByHostIdAndPath(1L, "/tmp/app.log");
        verify(remarkRepo, never()).save(any());
    }

    @Test
    @DisplayName("新备注写入路径、内容与修改人")
    void newRemarkSaved() {
        when(remarkRepo.findByHostIdAndPath(1L, "/etc/nginx/nginx.conf"))
            .thenReturn(Optional.empty());
        ArgumentCaptor<FileRemark> saved = ArgumentCaptor.forClass(FileRemark.class);

        service.saveRemark(1L, "/etc/nginx/nginx.conf", " 主配置 ", "alice");

        verify(remarkRepo).save(saved.capture());
        assertEquals(1L, saved.getValue().getHostId());
        assertEquals("/etc/nginx/nginx.conf", saved.getValue().getPath());
        assertEquals("主配置", saved.getValue().getRemark());
        assertEquals("alice", saved.getValue().getUpdatedBy());
    }

    @Test
    @DisplayName("已有备注原地更新，不新增第二条")
    void existingRemarkUpdated() {
        FileRemark row = new FileRemark();
        row.setHostId(1L);
        row.setPath("/data");
        row.setRemark("旧说明");
        row.setUpdatedBy("bob");
        when(remarkRepo.findByHostIdAndPath(1L, "/data")).thenReturn(Optional.of(row));

        service.saveRemark(1L, "/data", "新说明", "alice");

        assertEquals("新说明", row.getRemark());
        assertEquals("alice", row.getUpdatedBy());
        verify(remarkRepo).save(row);
    }

    @Test
    @DisplayName("备注拒绝 /proc /sys /dev /run 与相对路径")
    void remarkRejectsPseudoFilesystems() {
        assertThrows(BizException.class, () -> service.saveRemark(1L, "/proc/1/status", "x", "a"));
        assertThrows(BizException.class, () -> service.saveRemark(1L, "/sys//class/net", "x", "a"));
        assertThrows(BizException.class, () -> service.saveRemark(1L, "/dev/sda", "x", "a"));
        assertThrows(BizException.class, () -> service.saveRemark(1L, "/run/nginx.pid", "x", "a"));
        assertThrows(BizException.class, () -> service.saveRemark(1L, "relative/path", "x", "a"));
        verifyNoInteractions(remarkRepo);
    }

    @Test
    @DisplayName("备注内容与路径都有长度上限")
    void remarkLengthLimits() {
        assertThrows(BizException.class,
            () -> service.saveRemark(1L, "/tmp/a", "字".repeat(256), "a"));
        assertThrows(BizException.class,
            () -> service.saveRemark(1L, "/" + "a".repeat(1024), "说明", "a"));
        verifyNoInteractions(remarkRepo);
    }

    @Test
    @DisplayName("备注列表按路径拼成 Map")
    void remarksAsMap() {
        FileRemark a = new FileRemark();
        a.setHostId(1L);
        a.setPath("/data/a");
        a.setRemark("甲");
        FileRemark b = new FileRemark();
        b.setHostId(1L);
        b.setPath("/data/b");
        b.setRemark("乙");
        when(remarkRepo.findByHostIdOrderByPathAsc(1L)).thenReturn(List.of(a, b));

        Map<String, String> out = service.remarks(1L);

        assertEquals(2, out.size());
        assertEquals("甲", out.get("/data/a"));
        assertEquals("乙", out.get("/data/b"));
    }

    @Test
    @DisplayName("收藏不填名字时用路径最后一段；根目录用 /")
    void favoriteNameFallback() {
        when(favoriteRepo.findByUsernameAndHostIdAndPath("alice", 1L, "/var/log/nginx"))
            .thenReturn(Optional.empty());
        when(favoriteRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FileFavorite f = service.addFavorite("alice", 1L, "/var//log/nginx", null);

        assertEquals("alice", f.getUsername());
        assertEquals(1L, f.getHostId());
        assertEquals("/var/log/nginx", f.getPath());
        assertEquals("nginx", f.getName());

        when(favoriteRepo.findByUsernameAndHostIdAndPath("alice", 1L, "/"))
            .thenReturn(Optional.empty());
        assertEquals("/", service.addFavorite("alice", 1L, "/", "").getName());
    }

    @Test
    @DisplayName("重复收藏同一路径返回已有记录，不写第二条")
    void duplicateFavoriteReturnsExisting() {
        FileFavorite existing = new FileFavorite();
        existing.setUsername("alice");
        existing.setHostId(1L);
        existing.setPath("/data");
        existing.setName("数据盘");
        when(favoriteRepo.findByUsernameAndHostIdAndPath("alice", 1L, "/data"))
            .thenReturn(Optional.of(existing));

        assertSame(existing, service.addFavorite("alice", 1L, "/data", "随便写"));

        verify(favoriteRepo, never()).save(any());
    }

    @Test
    @DisplayName("收藏允许 /proc（只是书签），但仍然拒绝相对路径")
    void favoriteAllowsPseudoPathAsBookmark() {
        when(favoriteRepo.findByUsernameAndHostIdAndPath("alice", 1L, "/proc"))
            .thenReturn(Optional.empty());
        when(favoriteRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("/proc", service.addFavorite("alice", 1L, "/proc", "进程").getPath());
        assertThrows(BizException.class,
            () -> service.addFavorite("alice", 1L, "proc", "进程"));
    }

    @Test
    @DisplayName("不能删除别人的收藏，统一按不存在处理")
    void cannotRemoveOthersFavorite() {
        FileFavorite other = new FileFavorite();
        other.setUsername("bob");
        when(favoriteRepo.findById(9L)).thenReturn(Optional.of(other));

        BizException e = assertThrows(BizException.class,
            () -> service.removeFavorite(9L, "alice"));
        assertEquals(404, e.getCode());
        verify(favoriteRepo, never()).delete(any());
    }

    @Test
    @DisplayName("删除自己的收藏；不存在时报 404")
    void removeOwnFavorite() {
        FileFavorite own = new FileFavorite();
        own.setUsername("alice");
        when(favoriteRepo.findById(7L)).thenReturn(Optional.of(own));

        service.removeFavorite(7L, "alice");
        verify(favoriteRepo).delete(own);

        when(favoriteRepo.findById(8L)).thenReturn(Optional.empty());
        BizException e = assertThrows(BizException.class,
            () -> service.removeFavorite(8L, "alice"));
        assertEquals(404, e.getCode());
    }
}
