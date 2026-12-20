package com.aiops.ops;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemotePathPropertiesTest {
    @Test
    void redundantSeparatorsPreserveTheCanonicalNameAndPolicyResult() {
        var separators = new String[]{"/", "//", "/./", "///.//", "/././"};
        for (var a : separators) for (var b : separators) for (var c : separators) {
            var raw = a + "var" + b + "log" + c + "messages";
            var name = RemotePathPolicy.canonical(raw);
            assertEquals("/var/log/messages", name);
            assertEquals(name, RemotePathPolicy.canonical(name));
            assertEquals(name, RemotePathPolicy.downloadSource(raw));
            assertThrows(BizException.class, () -> RemotePathPolicy.uploadTarget(a + "etc" + b + "nginx" + c + "site.conf"));
            assertThrows(BizException.class, () -> RemotePathPolicy.downloadSource(a + "etc" + b + "ssh" + c + "config"));
        }
    }
}
