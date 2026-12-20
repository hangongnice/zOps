package com.aiops.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import com.aiops.common.BizException;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class ObservabilityControllerTest {
    private final ObservabilityController metrics = new ObservabilityController(mock(UserRepositories.UserRepo.class), mock(javax.sql.DataSource.class), "target");
    @Test void counters_are_bounded_and_private() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/hosts/123456-secret");
        var response = new MockHttpServletResponse();
        metrics.doFilter(request, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(503));
        assertNotNull(response.getHeader("X-Request-Id"));
        SysUser admin = new SysUser(); admin.setRole("ADMIN");
        request.setAttribute(AuthInterceptor.ATTR_USER, admin);
        String output = metrics.prometheus(request);
        assertTrue(output.contains("aiops_http_failures_total{group=\"hosts\"} 1"));
        assertFalse(output.contains("123456-secret"));
    }
    @Test void regular_user_cannot_read_metrics() {
        assertThrows(BizException.class, () -> metrics.metrics(new MockHttpServletRequest()));
    }
    @Test void client_event_rejects_unknown_kind() {
        assertThrows(BizException.class, () -> metrics.clientError(new ObservabilityController.ClientEvent("password", "/", "1"), new MockHttpServletRequest()));
    }
}
