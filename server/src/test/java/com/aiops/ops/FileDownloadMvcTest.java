package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.GlobalExceptionHandler;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真实MVC消息转换链路；认证与远端缓存为隔离夹具，不连接SSH或生产数据库。 */
@WebMvcTest(FileTransferController.class)
@ContextConfiguration(classes = {FileTransferController.class, GlobalExceptionHandler.class, RemoteFileAccess.class})
@ActiveProfiles("test")
class FileDownloadMvcTest {
    @Autowired MockMvc mvc;
    @MockitoBean HostService hosts;
    @MockitoBean SshExecutor ssh;
    @MockitoBean SystemConfigService config;
    @MockitoBean DeployGrantService grants;
    @MockitoBean AuditQueryService audit;
    @MockitoBean UserRepositories.UserRepo users;
    @MockitoBean DownloadCacheService downloads;
    @MockitoBean RemoteFileMetaService meta;
    @MockitoBean RemoteTrashService trash;
    @MockitoBean RemoteFileMarkService marks;
    @TempDir Path temp;
    SysUser user;
    Host host;

    @BeforeEach
    void fixture() throws Exception {
        user = new SysUser(); user.setId(7L); user.setUsername("download-fixture");
        user.setFileAccess(true);
        host = new Host(); host.setId(9L);
        when(config.fortressSftp()).thenReturn(true);
        when(hosts.require(9L)).thenReturn(host);
        when(grants.canMakeChanges(user, 9L)).thenReturn(true);
        when(downloads.requireOwned(7L, "cached")).thenReturn(new DownloadCacheService.Entry(
            "cached", "cached.txt", DownloadCacheService.READY, 9, null, java.time.Instant.now(), 7L, 9L));
        Path file = temp.resolve("cached.txt");
        Files.writeString(file, "abcdefghi", StandardCharsets.UTF_8);
        when(downloads.file(7L, "cached")).thenReturn(file);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"membership", "host grants", "file download", "file management"})
    void revocationRejectsStatusNormalAndRangeBeforeRefreshingCache(String revoked) throws Exception {
        switch (revoked) {
            case "membership" -> org.mockito.Mockito.doThrow(new BizException(403, "无权使用此主机"))
                .when(hosts).assertCanUse(host, user.getUsername());
            case "host grants" -> when(grants.canMakeChanges(user, 9L)).thenReturn(false);
            case "file download" -> user.setFilePerms("list");
            case "file management" -> when(config.fortressSftp()).thenReturn(false);
            default -> throw new AssertionError(revoked);
        }
        String path = "/api/ops/files/download/cached";
        mvc.perform(get(path + "/status").requestAttr(AuthInterceptor.ATTR_USER, user)).andExpect(status().isForbidden());
        mvc.perform(get(path).requestAttr(AuthInterceptor.ATTR_USER, user)).andExpect(status().isForbidden());
        mvc.perform(get(path).requestAttr(AuthInterceptor.ATTR_USER, user).header("Range", "bytes=0-2"))
            .andExpect(status().isForbidden());
        org.mockito.Mockito.verify(downloads, org.mockito.Mockito.never()).status(7L, "cached");
        org.mockito.Mockito.verify(downloads, org.mockito.Mockito.never()).file(7L, "cached");
    }

    @Test
    void rangeResponseHasExactBytesAndHeaders() throws Exception {
        mvc.perform(get("/api/ops/files/download/cached").requestAttr(AuthInterceptor.ATTR_USER, user)
                .header("Range", "bytes=2-5"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Content-Range", "bytes 2-5/9"))
            .andExpect(header().string("Content-Length", "4"))
            .andExpect(content().bytes("cdef".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void requestWithoutRangeReturnsTheWholeFile() throws Exception {
        mvc.perform(get("/api/ops/files/download/cached").requestAttr(AuthInterceptor.ATTR_USER, user))
            .andExpect(status().isOk()).andExpect(header().string("Content-Length", "9"))
            .andExpect(content().bytes("abcdefghi".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void outOfBoundsRangeIsRejectedWithResourceLength() throws Exception {
        mvc.perform(get("/api/ops/files/download/cached").requestAttr(AuthInterceptor.ATTR_USER, user)
                .header("Range", "bytes=100-200"))
            .andExpect(status().is(416)).andExpect(header().string("Content-Range", "bytes */9"));
    }

    @Test
    void unauthenticatedRequestCannotReadCache() throws Exception {
        mvc.perform(get("/api/ops/files/download/cached"))
            .andExpect(status().isUnauthorized());
    }
}
