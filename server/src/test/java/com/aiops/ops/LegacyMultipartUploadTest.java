package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 使用独立小目录、真实嵌入式容器和模拟 SSH，不访问任何真实主机。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class LegacyMultipartUploadTest {
    private static final Path DIR;
    static { try { DIR = Files.createTempDirectory("opsmind-legacy-test-"); }
        catch (java.io.IOException e) { throw new ExceptionInInitializerError(e); } }
    @org.junit.jupiter.api.AfterAll static void cleanupDirectory() throws java.io.IOException {
        Files.deleteIfExists(DIR);
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("aiops.legacy-upload.temp-dir", () -> DIR.toString());
        r.add("aiops.legacy-upload.max-file-bytes", () -> "64");
        r.add("aiops.legacy-upload.max-concurrent", () -> "1");
        r.add("aiops.upload.rate-per-minute", () -> "3");
    }
    @LocalServerPort int port;
    @Autowired UserRepositories.UserRepo users;
    @Autowired SecurityService security;
    @MockitoBean HostService hosts;
    @MockitoBean RemoteFileAccess access;
    @MockitoBean SshExecutor ssh;
    @MockitoBean AuditQueryService audit;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private String token;
    private Host host;

    @BeforeEach void setup() {
        var user = new SysUser();
        user.setUsername("legacy-" + java.util.UUID.randomUUID().toString().substring(0, 8));
        user.setPassword("synthetic"); user.setRole(SysUser.ROLE_ADMIN); user = users.save(user);
        token = security.issue(user.getUsername());
        host = new Host(); host.setId(1L); host.setName("synthetic");
        when(access.requireUsableHost(any(), eq(1L))).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
    }

    private byte[] multipart(int bytes) {
        String body = "--syntheticBoundary\r\nContent-Disposition: form-data; name=\"hostId\"\r\n\r\n1\r\n"
            + "--syntheticBoundary\r\nContent-Disposition: form-data; name=\"remotePath\"\r\n\r\n/tmp/test.txt\r\n"
            + "--syntheticBoundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"test.txt\"\r\nContent-Type: text/plain\r\n\r\n"
            + "x".repeat(bytes) + "\r\n--syntheticBoundary--\r\n";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private HttpResponse<String> post(String path, byte[] body, String authorization, String origin, boolean cookie) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "multipart/form-data; boundary=syntheticBoundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (authorization != null) b.header(cookie ? "Cookie" : "Authorization", cookie ? "aiops_token=" + authorization : "Bearer " + authorization);
        if (origin != null) b.header("Origin", origin);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void aRemoteWriteRefusalIsNotReportedAsAnOversizedMultipart() throws Exception {
        doThrow(new IllegalStateException("目标文件已存在，上传不会覆盖已有文件"))
            .when(ssh).uploadFile(any(), any(), any(), any(), anyLong());
        var response = post("/api/ops/files/upload", multipart(20), token, null, false);
        assertEquals(502, response.statusCode(), response.body());
        assertTrue(response.body().contains("目标主机"));
    }

    @Test void actualContainerKeepsAuthenticationOriginAndAssetChecks() throws Exception {
        assertEquals(401, post("/api/ops/files/upload", multipart(10), null, null, false).statusCode());
        assertEquals(403, post("/api/ops/files/upload", multipart(10), token, "https://evil.invalid", true).statusCode());
        doThrow(new BizException(403, "没有主机权限")).when(access).requireUsableHost(any(), eq(1L));
        assertEquals(403, post("/api/ops/files/upload", multipart(10), token, null, false).statusCode());
        verify(ssh, never()).uploadFile(any(), any(), any(), any(), anyLong());
        try (var files = Files.list(DIR)) { assertEquals(0, files.count()); }
    }

    @Test void actualContainerAcceptsSmallFileAndRejectsOversizeWithoutAffectingOtherMultipart() throws Exception {
        HttpResponse<String> ok = post("/api/ops/files/upload", multipart(20), token, null, false);
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(ok.body().contains("\"bytes\":20"), ok.body());
        verify(ssh).uploadFile(eq(host), eq("synthetic"), eq("/tmp/test.txt"), any(), eq(20L));
        HttpResponse<String> oversized = post("/api/ops/files/upload", multipart(128), token, null, false);
        assertEquals(413, oversized.statusCode(), oversized.body());
        assertTrue(oversized.body().contains("分片上传"));
        HttpResponse<String> logo = post("/api/files/logo", multipart(128), token, null, false);
        assertNotEquals(413, logo.statusCode(), "其它 multipart 不受旧入口 64 字节测试限额影响");
        try (var files = Files.list(DIR)) { assertEquals(0, files.count()); }
    }

    @Test void unsupportedPathCannotBypassLegacyServletAndChunksStaySeparate() throws Exception {
        HttpResponse<String> slash = post("/api/ops/files/upload/", multipart(128), token, null, false);
        assertNotEquals(200, slash.statusCode(), slash.body());
        var chunk = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/upload/no-such-id/chunk/0"))
            .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[128])).build();
        var response = client.send(chunk, HttpResponse.BodyHandlers.ofString());
        assertNotEquals(413, response.statusCode(), response.body());
        verify(ssh, never()).uploadFile(any(), any(), any(), any(), anyLong());
        try (var files = Files.list(DIR)) { assertEquals(0, files.count()); }
    }

    @Test void authenticatedRequestsStillUseAccountFrequencyLimit() throws Exception {
        for (int i = 0; i < 3; i++) assertEquals(200, post("/api/ops/files/upload", multipart(10), token, null, false).statusCode());
        HttpResponse<String> denied = post("/api/ops/files/upload", multipart(10), token, null, false);
        assertEquals(429, denied.statusCode(), denied.body());
        assertEquals("60", denied.headers().firstValue("Retry-After").orElse(""));
    }

    @Test void interruptedRequestReleasesTemporaryFiles() throws Exception {
        byte[] body = multipart(50);
        try (var socket = new java.net.Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            var out = socket.getOutputStream();
            String headers = "POST /api/ops/files/upload HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nAuthorization: Bearer " + token + "\r\nContent-Type: multipart/form-data; boundary=syntheticBoundary"
                + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.UTF_8));
            out.write(body, 0, body.length - 25);
            out.flush();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            boolean sawTemporary = false;
            while (System.nanoTime() < deadline && !sawTemporary) {
                try (var files = Files.list(DIR)) { sawTemporary = files.findAny().isPresent(); }
                if (!sawTemporary) Thread.sleep(10);
            }
            assertTrue(sawTemporary, "中断前应确实进入隔离目录写临时文件");
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean empty = false;
        while (System.nanoTime() < deadline && !empty) {
            try (var files = Files.list(DIR)) { empty = files.findAny().isEmpty(); }
            if (!empty) Thread.sleep(10);
        }
        assertTrue(empty, "断连后容器应回收临时文件");
        verify(ssh, never()).uploadFile(any(), any(), any(), any(), anyLong());
    }

    @Test void insufficientSpaceAndConcurrencyAreRejectedBeforeParsing() throws Exception {
        var controller = mock(FileTransferController.class);
        var noSpace = new LegacyMultipartUpload.UploadServlet(controller, DIR, 1000, 1, () -> 0);
        var req = new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER, new SysUser()); req.setContent(new byte[20]);
        var res = new MockHttpServletResponse(); noSpace.doPost(req, res);
        assertEquals(507, res.getStatus()); verifyNoInteractions(controller);

        var blocking = new LegacyMultipartUpload.UploadServlet(controller, DIR, 1000, 1, () -> 100000);
        var blockedRequest = mock(jakarta.servlet.http.HttpServletRequest.class);
        when(blockedRequest.getAttribute(AuthInterceptor.ATTR_USER)).thenReturn(new SysUser());
        when(blockedRequest.getContentLengthLong()).thenReturn(20L);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        when(blockedRequest.getParts()).thenAnswer(inv -> { entered.countDown(); release.await(); throw new jakarta.servlet.ServletException("cancelled"); });
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> { blocking.doPost(blockedRequest, new MockHttpServletResponse()); return null; });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var busy = new MockHttpServletResponse(); blocking.doPost(req, busy);
            assertEquals(429, busy.getStatus());
            release.countDown(); pending.get(5, TimeUnit.SECONDS);
            var retry = new MockHttpServletResponse(); blocking.doPost(req, retry); assertNotEquals(429, retry.getStatus());
        } finally { release.countDown(); pool.shutdownNow(); }
        verifyNoInteractions(controller);
    }
}
