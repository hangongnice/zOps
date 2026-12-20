package com.aiops.ops;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DownloadCacheServiceTest {

    @TempDir
    Path dir;

    @Test
    void prepare_downloads_to_cache_then_range_file_is_ready() throws Exception {
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        when(ssh.downloadFileToFile(eq(host), eq("pwd"), eq("/data/a.log"), any(Path.class)))
            .thenAnswer(inv -> {
                Path target = inv.getArgument(3);
                Files.writeString(target, "hello", StandardCharsets.UTF_8);
                return 5L;
            });

        DownloadCacheService svc = new DownloadCacheService(ssh, dir.toString());
        DownloadCacheService.Entry e = svc.prepare(7L, host, "pwd", "/data/a.log");

        for (int i = 0; i < 100 && !DownloadCacheService.READY.equals(e.status); i++) {
            Thread.sleep(20);
        }
        assertEquals(DownloadCacheService.READY, e.status);
        assertEquals("hello", Files.readString(svc.file(7L, e.downloadId)));
    }

    @Test
    void failed_download_is_reported() throws Exception {
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        when(ssh.downloadFileToFile(eq(host), eq("pwd"), eq("/data/missing"), any(Path.class)))
            .thenThrow(new IllegalStateException("文件不存在"));

        DownloadCacheService svc = new DownloadCacheService(ssh, dir.toString());
        DownloadCacheService.Entry e = svc.prepare(7L, host, "pwd", "/data/missing");

        for (int i = 0; i < 100 && DownloadCacheService.PREPARING.equals(e.status); i++) {
            Thread.sleep(20);
        }
        assertEquals(DownloadCacheService.FAILED, e.status);
        assertEquals("文件不存在", e.error);
    }

    @Test
    void unknown_download_id_is_404() {
        DownloadCacheService svc = new DownloadCacheService(mock(SshExecutor.class), dir.toString());

        BizException e = assertThrows(BizException.class, () -> svc.status(1L, "nope"));
        assertEquals(404, e.getCode());
    }

    /**
     * 回归背景：缓存条目原本只按 downloadId 索引，不记录发起人 ——
     * 拿到别人 ID 的任何登录账号都能整份拉走文件，权限被收回后旧 ID 仍然有效。
     */
    @ParameterizedTest
    @ValueSource(longs = {1L, 8L, 128L, 4294967303L})
    void download_owned_by_another_account_is_403(long other) throws Exception {
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        when(ssh.downloadFileToFile(eq(host), eq("pwd"), eq("/data/a.log"), any(Path.class)))
            .thenAnswer(inv -> {
                Path target = inv.getArgument(3);
                Files.writeString(target, "hello", StandardCharsets.UTF_8);
                return 5L;
            });

        DownloadCacheService svc = new DownloadCacheService(ssh, dir.toString());
        DownloadCacheService.Entry e = svc.prepare(7L, host, "pwd", "/data/a.log");
        for (int i = 0; i < 100 && !DownloadCacheService.READY.equals(e.status); i++) {
            Thread.sleep(20);
        }

        // 本人可取
        assertEquals("hello", Files.readString(svc.file(7L, e.downloadId)));

        // 另一个账号拿着同一个 ID：状态查询和取文件都必须拒绝
        BizException statusErr = assertThrows(BizException.class,
            () -> svc.status(other, e.downloadId));
        assertEquals(403, statusErr.getCode());
        BizException fileErr = assertThrows(BizException.class,
            () -> svc.file(other, e.downloadId));
        assertEquals(403, fileErr.getCode());
    }
}
