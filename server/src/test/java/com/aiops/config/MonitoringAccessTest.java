package com.aiops.config;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
class MonitoringAccessTest {
    @Test void token_only_grants_metrics_get() {
        String token = "test-monitoring-token-32-characters-minimum";
        MonitoringAccess access = new MonitoringAccess(token);
        var req = new MockHttpServletRequest("GET", "/api/admin/observability/prometheus");
        req.addHeader("Authorization", "Bearer " + token);
        assertTrue(access.authorized(req));
        req.setRequestURI("/api/users"); assertFalse(access.authorized(req));
        req.setRequestURI("/api/admin/observability"); req.setMethod("POST"); assertFalse(access.authorized(req));
    }
    @Test void disabled_and_short_tokens_do_not_enable_access() {
        assertFalse(new MonitoringAccess("").authorized(new MockHttpServletRequest("GET", "/api/admin/observability")));
        assertThrows(IllegalArgumentException.class, () -> new MonitoringAccess("weak"));
    }
}
