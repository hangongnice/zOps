package com.aiops.auth;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class AiopsCompressedLogTest {
    @Test void gzipLogIsReadableAndFiltersLikePlaintext(@TempDir Path dir) throws Exception {
        String text = "2026-11-17 12:00:00.000 INFO [main] demo - hello\n2026-11-17 12:00:01.000 ERROR [main] demo - failure\n";
        try (var out = new GZIPOutputStream(Files.newOutputStream(dir.resolve("aiops-test.log.gz")))) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
        var user = new SysUser(); user.setUsername("admin"); user.setRole(SysUser.ROLE_ADMIN);
        var req = new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER, user);
        var controller = new AiopsLogController(dir.resolve("aiops.log").toString(), mock(UserRepositories.UserRepo.class));
        var result = controller.read("aiops-test.log.gz", null, "ERROR", null, null, 10, "tail", req).getData();
        assertEquals(1, result.get("total"));
    }

    @Test void personalPanelManagerCanReadSystemLogsWhilePlainUserIsRejected(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("aiops.log"), "2026-11-24 12:00:00.000 INFO [main] demo - ready\n", StandardCharsets.UTF_8);
        var manager = new SysUser(); manager.setUsername("demoops"); manager.setRole(SysUser.ROLE_USER); manager.setStatus(1);
        var plain = new SysUser(); plain.setUsername("guest"); plain.setRole(SysUser.ROLE_USER); plain.setStatus(1);
        var identity = mock(IdentityPolicy.class);
        when(identity.canManagePanelSettings(manager)).thenReturn(true);
        when(identity.canManagePanelSettings(plain)).thenReturn(false);

        var controller = new AiopsLogController(dir.resolve("aiops.log").toString(), mock(UserRepositories.UserRepo.class));
        ReflectionTestUtils.setField(controller, "identity", identity);

        var okReq = new MockHttpServletRequest(); okReq.setAttribute(AuthInterceptor.ATTR_USER, manager);
        assertEquals(1, controller.read(null, null, null, null, null, 10, "tail", okReq).getData().get("total"));

        var denyReq = new MockHttpServletRequest(); denyReq.setAttribute(AuthInterceptor.ATTR_USER, plain);
        var ex = assertThrows(BizException.class, () -> controller.read(null, null, null, null, null, 10, "tail", denyReq));
        assertEquals(403, ex.getCode());
    }
}
