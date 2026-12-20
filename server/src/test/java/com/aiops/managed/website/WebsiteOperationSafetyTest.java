package com.aiops.managed.website;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WebsiteOperationSafetyTest {
    private static final String PROBE = String.join("\n",
        "@@NGINX_BIN", "/usr/sbin/nginx", "@@NGINX_VER", "nginx/1.24",
        "@@NGINX_CTR", "", "@@NGINX_CTR_RUN", "", "@@NGINX_CTR_VER", "",
        "@@NGINX_CTR_MOUNTS", "", "@@NGINX_ACTIVE", "active", "@@CONF_DIR", "yes", "@@FILES",
        "@@FILE /etc/nginx/conf.d/aiops-blog.conf", "server {", " listen 80;",
        " server_name example.com;", " root /var/www/blog;", "}", "@@WEBSITE_PROBE_COMPLETE", "");

    private static WebsiteModels.Form form(String name) {
        return new WebsiteModels.Form(name, "example.com", "static", "/var/www/" + name, "", 80);
    }

    private static ManagedExecutor executor() {
        ManagedExecutor exec = mock(ManagedExecutor.class);
        Host host = new Host(); host.setId(7L); host.setName("fixture");
        when(exec.require(anyLong(), anyString())).thenReturn(host);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn(PROBE);
        return exec;
    }

    @Test
    void unknownRemoteOutcomeNeverClaimsRollbackForAnyWebsiteOperation() {
        for (String action : new String[]{"create", "update", "delete", "disable", "certificate"}) {
            ManagedExecutor exec = executor();
            WebsiteRepo repo = mock(WebsiteRepo.class);
            WebsiteService service = new WebsiteService(exec, repo);
            when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenThrow(new BizException(500, "模拟连接中断"));
            BizException error = assertThrows(BizException.class, () -> {
                switch (action) {
                    case "create" -> service.create(7L, "alice", form("shop"));
                    case "update" -> service.update(7L, "alice", "blog", form("blog"));
                    case "delete" -> service.delete(7L, "alice", "blog");
                    case "disable" -> service.setEnabled(7L, "alice", "blog", false);
                    case "certificate" -> service.certificate(7L, "alice", "blog");
                    default -> throw new IllegalArgumentException(action);
                }
            }, action);
            assertTrue(error.getMessage().contains("未确认"), action + ": " + error.getMessage());
            assertFalse(error.getMessage().contains("已自动回滚"), action);
            assertFalse(error.getMessage().contains("已恢复原文件"), action);
            assertFalse(error.getMessage().contains("已改回原状态"), action);
            assertFalse(error.getMessage().contains("原配置未改变"), action);
            verify(exec, times(1)).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
        }
    }

    @Test
    void stagingWriteErrorLeavesOldConfigurationAndMetadataUntouched(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String bash = java.io.File.separatorChar == '\\'
            ? System.getenv("ProgramFiles") + "/Git/bin/bash.exe" : "/bin/bash";
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isExecutable(java.nio.file.Path.of(bash)));
        var exec = executor();
        var repo = mock(WebsiteRepo.class);
        java.nio.file.Files.createDirectory(dir.resolve("conf"));
        var old = dir.resolve("conf/aiops-blog.conf");
        java.nio.file.Files.writeString(old, "old configuration");
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenAnswer(call -> {
            String body = call.getArgument(4, String.class).replace("/etc/nginx/conf.d", "conf")
                .replace("/var/www/blog", "html").replace("/tmp/aiops-nginx-pre.err", "err");
            var script = dir.resolve("run.sh");
            java.nio.file.Files.writeString(script, "nginx() { return 0; }; flock() { return 0; }; base64() { return 1; };\n" + body);
            var proc = new ProcessBuilder(bash, "run.sh").directory(dir.toFile()).redirectErrorStream(true).start();
            String output = new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertNotEquals(0, proc.waitFor());
            assertFalse(output.contains("@@OK"));
            throw new BizException(502, "fixture staging write failure");
        });
        assertThrows(BizException.class, () -> new WebsiteService(exec, repo).update(7L, "alice", "blog", form("blog")));
        assertEquals("old configuration", java.nio.file.Files.readString(old));
        verify(repo, never()).save(any());
        verify(exec).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void deniedWriteKeepsThePermissionError() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenThrow(new BizException(403, "没有写入权限"));
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).create(7L, "alice", form("shop")));
        assertEquals(403, error.getCode());
        assertTrue(error.getMessage().contains("没有写入权限"));
    }

    @Test
    void creationReportsRemoteSuccessWhenMetadataSaveFails() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn("@@OK");
        when(repo.findByHostIdAndName(7L, "shop")).thenReturn(Optional.empty());
        when(repo.save(any(Website.class))).thenThrow(new DataAccessResourceFailureException("synthetic"));
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).create(7L, "alice", form("shop")));
        assertTrue(error.getMessage().contains("已在目标主机创建"));
        assertTrue(error.getMessage().contains("记录"));
        verify(exec, times(1)).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void creationReportsRemoteSuccessWhenRefreshFails() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE).thenThrow(new BizException(502, "模拟读取失败"));
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn("@@OK");
        when(repo.findByHostIdAndName(7L, "shop")).thenReturn(Optional.empty());
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).create(7L, "alice", form("shop")));
        assertTrue(error.getMessage().contains("已在目标主机创建"));
        assertTrue(error.getMessage().contains("刷新"));
        verify(exec, times(1)).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void emptyRefreshOutputDoesNotLookLikeAnEmptySiteList() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE).thenReturn("");
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn("@@OK");
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).create(7L, "alice", form("shop")));
        assertTrue(error.getMessage().contains("已在目标主机创建"));
        assertTrue(error.getMessage().contains("刷新"));
        verify(exec, times(1)).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void incompleteProbeDoesNotAllowAWrite() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE.substring(0, PROBE.indexOf("@@FILE ")));
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).create(7L, "alice", form("shop")));
        assertEquals(502, error.getCode());
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void deletionReportsRemoteSuccessWhenMetadataDeleteFails() {
        ManagedExecutor exec = executor();
        WebsiteRepo repo = mock(WebsiteRepo.class);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenReturn("@@OK");
        when(repo.findByHostIdAndName(7L, "blog")).thenThrow(new DataAccessResourceFailureException("synthetic"));
        BizException error = assertThrows(BizException.class,
            () -> new WebsiteService(exec, repo).delete(7L, "alice", "blog"));
        assertTrue(error.getMessage().contains("已在目标主机删除"));
        assertTrue(error.getMessage().contains("记录"));
    }
}
