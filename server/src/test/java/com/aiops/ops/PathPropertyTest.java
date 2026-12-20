package com.aiops.ops;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PathPropertyTest {
    @Test void normalizationIsIdempotentAndRestrictionMatchesWholeSegments() {
        var variants = List.of("/", "//", "/./", "/.//./", "///./");
        for (String a : variants) for (String b : variants) for (String c : variants) {
            String path = a + "sample" + b + "group" + c + "file";
            String canonical = RemotePathPolicy.canonical(path);
            assertEquals("/sample/group/file", canonical);
            assertEquals(canonical, RemotePathPolicy.canonical(canonical));
            assertTrue(RemotePathPolicy.denyMatches(canonical, "/sample/"));
            assertTrue(RemotePathPolicy.denyMatches(canonical, "/sample/*/file"));
            assertFalse(RemotePathPolicy.denyMatches(canonical, "/sam"));
            assertFalse(RemotePathPolicy.denyMatches(canonical, "/sample/*/group/file"));
        }
    }
}
