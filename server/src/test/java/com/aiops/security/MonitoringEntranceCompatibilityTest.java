package com.aiops.security;
import com.aiops.config.MonitoringAccess;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class MonitoringEntranceCompatibilityTest {
    @Test void validMonitorTokenReachesOnlyTheAllowedReadEndpointsWhenEntranceEnabled() throws Exception {
        String token = "synthetic-monitoring-token-32-characters-long";
        var entrance = mock(SecurityEntranceService.class);
        when(entrance.enabled()).thenReturn(true);
        var filter = new SecurityEntranceFilter(entrance);
        try {
            var field = SecurityEntranceFilter.class.getDeclaredField("monitoringAccess"); field.setAccessible(true);
            field.set(filter, new MonitoringAccess(token));
        } catch (NoSuchFieldException missingBeforeFix) { /* reproduce current filter behavior */ }
        var good = new MockHttpServletRequest("GET", "/api/admin/observability/prometheus");
        good.addHeader("Authorization", "Bearer " + token);
        var goodResponse = new MockHttpServletResponse(); var goodChain = new MockFilterChain();
        filter.doFilter(good, goodResponse, goodChain);
        assertNotNull(goodChain.getRequest());
        var other = new MockHttpServletRequest("GET", "/api/users"); other.addHeader("Authorization", "Bearer " + token);
        var denied = new MockHttpServletResponse(); var deniedChain = new MockFilterChain();
        filter.doFilter(other, denied, deniedChain);
        assertEquals(404, denied.getStatus()); assertNull(deniedChain.getRequest());
        var write = new MockHttpServletRequest("POST", "/api/admin/observability"); write.addHeader("Authorization", "Bearer " + token);
        var writeResponse = new MockHttpServletResponse(); var writeChain = new MockFilterChain();
        filter.doFilter(write, writeResponse, writeChain);
        assertEquals(404, writeResponse.getStatus()); assertNull(writeChain.getRequest());
    }
}
