package com.aiops.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * readiness 门禁回归：Web 端口已监听但启动检查尚未完成时不能误报 200。
 */
class WebSupportControllerTest {

    @Test
    void websitePagesSupportDirectNavigationWithoutSwallowingMissingApisOrAssets() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller()).build();
        for (String route : new String[]{"/websites/certificates", "/websites/templates", "/websites/runtimes", "/websites/caddy"}) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl("/index.html"));
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/missing-workspace-page"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                .string(org.hamcrest.Matchers.containsString("页面不存在")));
        for (String route : new String[]{"/websites/unknown", "/api/missing", "/assets/missing.js"})
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(route))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
    }

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final SingleInstanceGuard instanceGuard = mock(SingleInstanceGuard.class);
    private final ApplicationAvailability availability = mock(ApplicationAvailability.class);

    private WebSupportController controller() {
        return new WebSupportController(mock(FileStorageService.class), mock(SystemConfigService.class),
            mock(UserRepositories.UserRepo.class), jdbcTemplate, instanceGuard, availability);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 5})
    void refusingTrafficReturns503EvenWhenDatabaseQuerySucceeds(int attempts) {
        when(availability.getReadinessState()).thenReturn(ReadinessState.REFUSING_TRAFFIC);
        when(instanceGuard.isAvailable()).thenReturn(true);
        when(jdbcTemplate.queryForObject("select 1", Integer.class)).thenReturn(1);

        for (int i = 1; i < attempts; i++) assertEquals(503, controller().ready().getStatusCode().value());
        ResponseEntity<Map<String, Object>> response = controller().ready();

        assertEquals(503, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("not-ready", response.getBody().get("status"));
        assertEquals("应用尚未就绪", response.getBody().get("reason"));
        // 启动门禁未放行时不应继续探测实例锁与数据库。
        verifyNoInteractions(instanceGuard);
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void acceptingTrafficWithHealthyLockAndDatabaseReturns200() {
        when(availability.getReadinessState()).thenReturn(ReadinessState.ACCEPTING_TRAFFIC);
        when(instanceGuard.isAvailable()).thenReturn(true);
        when(jdbcTemplate.queryForObject("select 1", Integer.class)).thenReturn(1);

        ResponseEntity<Map<String, Object>> response = controller().ready();

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("ready", response.getBody().get("status"));
    }

    @Test
    void acceptingTrafficButLostLockReturns503WithoutQueryingDatabase() {
        when(availability.getReadinessState()).thenReturn(ReadinessState.ACCEPTING_TRAFFIC);
        when(instanceGuard.isAvailable()).thenReturn(false);
        when(instanceGuard.unavailableReason()).thenReturn("单实例锁已丢失");

        ResponseEntity<Map<String, Object>> response = controller().ready();

        assertEquals(503, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("单实例锁已丢失", response.getBody().get("reason"));
        verify(jdbcTemplate, never()).queryForObject("select 1", Integer.class);
    }

    @Test
    void acceptingTrafficButDatabaseFailureReturnsGeneric503() {
        when(availability.getReadinessState()).thenReturn(ReadinessState.ACCEPTING_TRAFFIC);
        when(instanceGuard.isAvailable()).thenReturn(true);
        when(jdbcTemplate.queryForObject("select 1", Integer.class))
            .thenThrow(new RuntimeException("Communications link failure: jdbc:mysql://db:3306/opsmind"));

        ResponseEntity<Map<String, Object>> response = controller().ready();

        assertEquals(503, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("not-ready", response.getBody().get("status"));
        assertEquals("数据库不可用", response.getBody().get("reason"));
        // 对外消息不能携带原始 SQL/连接串异常。
        String body = response.getBody().toString();
        assertFalse(body.contains("Communications link failure"));
        assertFalse(body.contains("jdbc:mysql"));
    }

    @org.junit.jupiter.api.Test void missingApiDoesNotEchoTheRequestedResource() {
        var handler = new com.aiops.common.GlobalExceptionHandler();
        var req = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/missing-example");
        var missing = org.mockito.Mockito.mock(org.springframework.web.servlet.resource.NoResourceFoundException.class);
        org.mockito.Mockito.when(missing.getResourcePath()).thenReturn("missing-example");
        var response = handler.handleNoResource(missing,req);
        org.junit.jupiter.api.Assertions.assertEquals(404, response.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertFalse(String.valueOf(response.getBody()).contains("missing-example"));
    }

}
