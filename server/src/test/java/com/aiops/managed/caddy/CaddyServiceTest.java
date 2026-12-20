package com.aiops.managed.caddy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class CaddyServiceTest {
    private final ManagedExecutor exec = mock(ManagedExecutor.class);
    private final CaddyService service = new CaddyService(exec, new ObjectMapper());

    private CaddyService.Form form() {
        return new CaddyService.Form(
                "demo", "demo.example.com", "http://127.0.0.1:8080", "https", null);
    }

    @Test
    void rejectsCredentialsPathsAndInjectionBeforeConnecting() {
        for (String upstream :
                new String[] {
                    "",
                    "file:///etc/passwd",
                    "http://user:password@127.0.0.1",
                    "http://host/a",
                    "http://host?x=y",
                    "http://host;id",
                    "http://host:0"
                }) {
            assertEquals(
                    400,
                    assertThrows(
                                    BizException.class,
                                    () ->
                                            service.save(
                                                    1,
                                                    "user",
                                                    null,
                                                    new CaddyService.Form(
                                                            "demo",
                                                            "demo.example.com",
                                                            upstream,
                                                            "https",
                                                            null)))
                            .getCode());
        }
        verifyNoInteractions(exec);
    }

    @Test
    void updateMustSupplyCurrentRevisionAndCannotRename() {
        assertThrows(BizException.class, () -> service.save(1, "user", "demo", form()));
        assertThrows(BizException.class, () -> service.save(1, "user", "other", form()));
        verifyNoInteractions(exec);
    }

    @Test
    void writeRequiresManagementAuthorizationBeforeRemoteExecution() {
        doThrow(new BizException(403, "denied")).when(exec).assertManageable(1L, "user");
        assertEquals(
                403,
                assertThrows(BizException.class, () -> service.save(1, "user", null, form()))
                        .getCode());
        verify(exec, never())
                .runAdminScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt());
    }

    @Test
    void verifiedHostIdentityRequiredForWrites() {
        var host = new Host();
        when(exec.require(1L, "user")).thenReturn(host);
        assertEquals(
                409,
                assertThrows(BizException.class, () -> service.save(1, "user", null, form()))
                        .getCode());
        verify(exec, never())
                .runAdminScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt());
    }

    @Test
    void deleteRequiresNameAndRevisionBeforeConnecting() {
        for (String name : new String[] {"../escape", "external.caddy", ""})
            assertThrows(
                    BizException.class,
                    () ->
                            service.remove(
                                    1, "user", name, new CaddyService.DeleteForm("a".repeat(64))));
        assertThrows(
                BizException.class,
                () -> service.remove(1, "user", "demo", new CaddyService.DeleteForm(null)));
        verifyNoInteractions(exec);
    }

    @Test
    void deleteRequiresManagementAuthorization() {
        doThrow(new BizException(403, "denied")).when(exec).assertManageable(1L, "user");
        assertEquals(
                403,
                assertThrows(
                                BizException.class,
                                () ->
                                        service.remove(
                                                1,
                                                "user",
                                                "demo",
                                                new CaddyService.DeleteForm("a".repeat(64))))
                        .getCode());
        verify(exec, never())
                .runAdminScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt());
    }

    @Test
    void deleteUsesVerifiedHostAndRevisionInAuditedFixedTemplate() {
        var host = new Host();
        host.setHostKeyFp("trusted");
        when(exec.require(1L, "user")).thenReturn(host);
        when(exec.runAdminScript(
                        eq(1L),
                        eq("user"),
                        eq("trusted"),
                        isNull(),
                        eq("删除Caddy平台代理站点 demo"),
                        anyString(),
                        any(),
                        eq(90)))
                .thenAnswer(
                        call -> {
                            String text =
                                    new String(
                                            call.<byte[]>getArgument(6),
                                            java.nio.charset.StandardCharsets.UTF_8);
                            var matcher =
                                    java.util.regex.Pattern.compile("'([A-Za-z0-9+/=]+)'\\n$")
                                            .matcher(text);
                            assertTrue(matcher.find());
                            var payload =
                                    new ObjectMapper()
                                            .readTree(
                                                    java.util.Base64.getDecoder()
                                                            .decode(matcher.group(1)));
                            assertEquals("delete", payload.path("operation").asString());
                            assertEquals("a".repeat(64), payload.path("revision").asString());
                            assertEquals("demo", payload.path("name").asString());
                            return "{\"installed\":true,\"sites\":[],\"ready\":true}";
                        });
        assertTrue(
                service.remove(1, "user", "demo", new CaddyService.DeleteForm("a".repeat(64)))
                        .sites()
                        .isEmpty());
        verify(exec).assertManageable(1L, "user");
    }
}
