package com.aiops.managed.jenkins;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class JenkinsServiceTest {
    final ManagedExecutor managed = mock(ManagedExecutor.class);
    final Host host = new Host();

    JenkinsService service() throws Exception {
        host.setId(1L);
        host.setHostKeyFp("SHA256:trusted");
        when(managed.require(1L, "alice")).thenReturn(host);
        return new JenkinsService(managed, new ObjectMapper());
    }

    JenkinsService.Request request(String job) {
        return new JenkinsService.Request(
                "SHA256:trusted",
                "admin",
                "0123456789abcdef0123456789abcdef",
                job,
                "12345678-1234-1234-1234-123456789012",
                null,
                null);
    }

    @Test
    void onlyFixedStdinTemplateReachesAuditedChannel() throws Exception {
        var service = service();
        when(managed.runReadScript(
                        eq(1L),
                        eq("alice"),
                        eq("SHA256:trusted"),
                        isNull(),
                        eq("Jenkins 查询 jobs"),
                        eq(ManagedSource.JENKINS),
                        any(),
                        eq(45)))
                .thenAnswer(
                        call -> {
                            String text =
                                    new String(
                                            call.<byte[]>getArgument(6),
                                            java.nio.charset.StandardCharsets.UTF_8);
                            assertTrue(text.startsWith("python3 - <<'OPSMIND_JENKINS'"));
                            assertTrue(text.contains("http://127.0.0.1:"));
                            assertFalse(text.contains("0123456789abcdef0123456789abcdef"));
                            return "{\"connected\":true,\"jobs\":[]}";
                        });
        assertTrue(service.invoke(1, "alice", "jobs", request(null)).path("connected").asBoolean());
        verify(managed).assertManageable(1L, "alice");
    }

    @Test
    void fingerprintChangeStopsBeforeTransport() throws Exception {
        var service = service();
        host.setHostKeyFp("SHA256:changed");
        assertThrows(BizException.class, () -> service.invoke(1, "alice", "jobs", request(null)));
        verify(managed, never())
                .runAdminScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt());
        verify(managed, never())
                .runReadScript(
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
    void arbitraryUrlsCommandsAndTraversalAreRejected() {
        for (String name :
                new String[] {"../job", "https://outside/job", "a;touch x", "a/../b", "a\nb"})
            assertThrows(BizException.class, () -> JenkinsService.validateJob(name));
        assertDoesNotThrow(() -> JenkinsService.validateJob("folder/build-main"));
    }

    @Test
    void readSurvivesDisabledWritesAndReportsReason() throws Exception {
        var service = service();
        doThrow(new BizException(403, "平台写操作当前被关闭")).when(managed).assertManageable(1L, "alice");
        when(managed.runReadScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt()))
                .thenReturn("{\"connected\":true,\"jobs\":[]}");
        var result = service.invoke(1, "alice", "jobs", request(null));
        assertTrue(result.path("connected").asBoolean());
        assertFalse(result.path("canBuild").asBoolean());
        assertTrue(result.path("cannotBuildReason").asString().contains("被关闭"));
        assertThrows(
                BizException.class, () -> service.invoke(1, "alice", "trigger", request("demo")));
        verify(managed, never())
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
    void contextIsABoundedPathNotAnArbitraryUrl() {
        assertEquals("/jenkins", JenkinsService.context("/jenkins/"));
        assertEquals("", JenkinsService.context("/"));
        for (String path :
                new String[] {"http://evil", "//evil", "/../admin", "/jenkins?x=y", "/%2fadmin"})
            assertThrows(BizException.class, () -> JenkinsService.context(path));
    }

    @Test
    void upstreamFailureDoesNotLeakTokenOrResponse() throws Exception {
        var service = service();
        when(managed.runReadScript(
                        anyLong(),
                        anyString(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        any(),
                        anyInt()))
                .thenThrow(new BizException(500, "ERROR:JENKINS_AUTH secret-value"));
        var e =
                assertThrows(
                        BizException.class,
                        () -> service.invoke(1, "alice", "jobs", request(null)));
        assertTrue(e.getMessage().contains("认证失败"));
        assertFalse(e.getMessage().contains("secret-value"));
    }
}
