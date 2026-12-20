package com.aiops.k8s;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

import java.util.*;

class KubeWorkloadsTest {
    final ObjectMapper json = new ObjectMapper();
    final KubeWorkloadRepo repo = mock(KubeWorkloadRepo.class);
    final KubeClusters clusters = mock(KubeClusters.class);
    final KubeResources resources = mock(KubeResources.class);
    final KubeApi api = mock(KubeApi.class);
    final ManagedExecutor managed = mock(ManagedExecutor.class);
    final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final AuditQueryService audit = mock(AuditQueryService.class);
    KubeWorkloads service;
    KubeStore.Cluster cluster;
    SysUser actor;

    KubeWorkloads.Request request(String key) {
        return new KubeWorkloads.Request(
                "ops",
                "demo",
                "Deployment",
                "registry.test/app:1.4",
                1,
                100,
                128,
                "worker",
                "node-1",
                "kubernetes.io/hostname",
                "worker",
                "测试",
                key);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        when(tx.execute(any()))
                .thenAnswer(
                        i ->
                                ((org.springframework.transaction.support.TransactionCallback<?>)
                                                i.getArgument(0))
                                        .doInTransaction(null));
        var provider = mock(ObjectProvider.class);
        service =
                new KubeWorkloads(
                        repo,
                        clusters,
                        resources,
                        api,
                        managed,
                        users,
                        tx,
                        json,
                        audit,
                        provider,
                        "registry.test/app:1.4");
        actor = new SysUser();
        actor.setId(10L);
        actor.setUsername("owner");
        actor.setStatus(1);
        cluster = new KubeStore.Cluster();
        cluster.id = 1L;
        cluster.ownerId = 10L;
        cluster.nodeRead = true;
        cluster.binding = 1;
        when(clusters.unchanged(cluster,actor)).thenReturn(cluster);
        when(clusters.require(eq(1L), any(), anyBoolean())).thenReturn(cluster);
        when(clusters.canCreateWorkloads(any(), any(), anyString())).thenReturn(true);
        when(managed.isEnabled()).thenReturn(true);
        when(clusters.allowedWorkloadImages(any(), anyString()))
                .thenReturn(List.of("registry.test/app:1.4"));
        when(resources.rawList(cluster, "nodes", null))
                .thenReturn(
                        List.of(
                                json.readTree(
                                        "{\"metadata\":{\"name\":\"worker\",\"uid\":\"node-1\",\"labels\":{\"kubernetes.io/hostname\":\"worker\"}},\"status\":{\"conditions\":[{\"type\":\"Ready\",\"status\":\"True\"}]}}")));
        when(resources.raw(cluster, "deployments", "ops", "demo"))
                .thenThrow(new BizException(404, "missing"));
        when(repo.saveAndFlush(any()))
                .thenAnswer(
                        i -> {
                            KubeWorkloadRecord r = i.getArgument(0);
                            if (r.id == null) r.id = 2L;
                            return r;
                        });
    }

    @Test
    void submissionNeverCreatesAndPersonalRequiresExplicitExecution() {
        var view = service.submit(1, request("a"), actor);
        assertEquals("PENDING", view.status());
        assertTrue(view.canApprove());
        verify(api, never()).post(any(), anyString(), any());
    }

    @Test
    void requestKeyCannotBeReusedWithDifferentDraft() {
        var row = new KubeWorkloadRecord();
        row.binding = 1;
        row.draft = json.writeValueAsString(request("a"));
        when(repo.findByClusterIdAndActorIdAndRequestKey(1L, 10L, "b"))
                .thenReturn(Optional.of(row));
        assertEquals(
                409,
                assertThrows(BizException.class, () -> service.submit(1, request("b"), actor))
                        .getCode());
    }

    @Test
    void duplicateLabelsOrRecreatedNodeCannotBeSelected() {
        var node =
                json.readTree(
                        "{\"metadata\":{\"name\":\"worker\",\"uid\":\"node-1\",\"labels\":{\"kubernetes.io/hostname\":\"worker\"}}}");
        when(resources.rawList(cluster, "nodes", null)).thenReturn(List.of(node, node));
        assertEquals(
                409,
                assertThrows(BizException.class, () -> service.submit(1, request("a"), actor))
                        .getCode());
        verify(api, never()).post(any(), anyString(), any());
    }

    @Test
    void preexistingResourcesAreNeverOverwritten() {
        doReturn(json.readTree("{}")).when(resources).raw(cluster, "deployments", "ops", "demo");
        assertEquals(
                409,
                assertThrows(BizException.class, () -> service.submit(1, request("a"), actor))
                        .getCode());
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void creationRequiresExplicitPermissionAndManagedSwitch() {
        when(clusters.canCreateWorkloads(any(), any(), anyString())).thenReturn(false);
        assertEquals(
                403,
                assertThrows(BizException.class, () -> service.submit(1, request("a"), actor))
                        .getCode());
    }

    @Test
    void manifestContainsOnlyRestrictedStructuredPodAndExactNodeAffinity() {
        var doc = json.valueToTree(KubeWorkloads.manifest(request("a"), "marker"));
        var spec = doc.path("spec").path("template").path("spec");
        assertFalse(spec.path("automountServiceAccountToken").asBoolean(true));
        assertFalse(spec.has("nodeName"));
        assertFalse(spec.has("volumes"));
        var container = spec.path("containers").get(0);
        assertFalse(container.has("command"));
        assertFalse(container.has("args"));
        assertFalse(container.has("env"));
        assertFalse(container.has("ports"));
        assertTrue(container.path("securityContext").path("runAsNonRoot").asBoolean());
        assertEquals(
                "worker",
                spec.path("affinity")
                        .path("nodeAffinity")
                        .path("requiredDuringSchedulingIgnoredDuringExecution")
                        .path("nodeSelectorTerms")
                        .get(0)
                        .path("matchFields")
                        .get(0)
                        .path("values")
                        .get(0)
                        .asString());
    }

    @Test
    void configurationComparisonAllowsDefaultsButRejectsExtraContainersOrChangedImage() {
        var expected = json.readTree("{\"containers\":[{\"image\":\"safe\"}]}");
        assertTrue(
                KubeWorkloads.contains(
                        json.readTree(
                                "{\"containers\":[{\"image\":\"safe\",\"imagePullPolicy\":\"Always\"}],\"dnsPolicy\":\"ClusterFirst\"}"),
                        expected));
        assertFalse(
                KubeWorkloads.contains(
                        json.readTree(
                                "{\"containers\":[{\"image\":\"safe\"},{\"image\":\"evil\"}]}"),
                        expected));
    }

    @Test
    void emptyOrRevokedNamespaceCatalogNeverFallsBackToArbitraryImages() {
        when(clusters.allowedWorkloadImages(any(), anyString())).thenReturn(List.of());
        assertEquals(
                403,
                assertThrows(BizException.class, () -> service.submit(1, request("a"), actor))
                        .getCode());
        verify(api, never()).post(any(), anyString(), any());
    }

    @Test
    void globalConfigurationIsOnlyACeilingOverExplicitNamespaceCatalog() {
        when(clusters.allowedWorkloadImages(any(), anyString()))
                .thenReturn(List.of("registry.test/app:1.4", "other:2"));
        assertEquals(List.of("registry.test/app:1.4"), service.allowedImages(cluster, "ops"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void namespaceCatalogWorksWhenNoGlobalCeilingIsConfigured() {
        var local =
                new KubeWorkloads(
                        repo,
                        clusters,
                        resources,
                        api,
                        managed,
                        users,
                        tx,
                        json,
                        audit,
                        mock(ObjectProvider.class),
                        "");
        when(clusters.allowedWorkloadImages(any(), anyString())).thenReturn(List.of("other:2"));
        assertEquals(List.of("other:2"), local.allowedImages(cluster, "ops"));
    }
}
