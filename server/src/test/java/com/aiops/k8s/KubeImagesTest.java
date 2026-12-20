package com.aiops.k8s;

import static org.junit.jupiter.api.Assertions.*;

import com.aiops.common.BizException;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

import java.util.*;

class KubeImagesTest {
    @Test
    void acceptsOnlyExplicitVersionTagsOrFullDigests() {
        for (String value :
                List.of(
                        "nginx:1.27-alpine",
                        "team/app:git-abdcfe",
                        "registry.example.com:5000/team/app:v1.4.2",
                        "team/app@sha256:" + "a".repeat(64)))
            assertTrue(KubeImages.valid(value), value);
        for (String value :
                List.of(
                        "nginx",
                        "nginx:latest",
                        "nginx:",
                        "https://registry/app:1",
                        "app:1;id",
                        "app@sha256:abc",
                        "reg:99999/app:1",
                        "../app:1",
                        "APP:1",
                        "app:1\n")) assertFalse(KubeImages.valid(value), value);
    }

    @Test
    void catalogIsBoundedAndRejectsNullsDuplicatesAndInvalidReferences() {
        assertThrows(
                BizException.class, () -> KubeImages.validate(Collections.nCopies(33, "app:1")));
        assertThrows(BizException.class, () -> KubeImages.validate(List.of("app:1", "app:1")));
        assertThrows(BizException.class, () -> KubeImages.validate(Arrays.asList("app:1", null)));
        assertEquals(List.of("app:1"), KubeImages.validate(List.of("app:1")));
    }

    @Test
    void legacyPermissionJsonKeepsExistingReadAndScaleWithoutGrantingCreateOrImages() {
        var permission =
                new ObjectMapper()
                        .readValue(
                                "{\"namespace\":\"ops\",\"canWrite\":true,\"logsEnabled\":true}",
                                KubeClusters.Permission.class);
        assertTrue(permission.canWrite());
        assertTrue(permission.logsEnabled());
        assertFalse(permission.canCreateWorkloads());
        assertNull(permission.allowedImages());
    }
}
