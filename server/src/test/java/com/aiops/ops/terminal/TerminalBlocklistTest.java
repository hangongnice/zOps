package com.aiops.ops.terminal;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TerminalBlocklistTest {
    @Test void authorizedWriterCanSaveAndUnauthorizedCannotChangeSharedRules() {
        var policy=mock(SharedSettingsPolicy.class);var service=mock(TerminalBlocklistService.class);
        var controller=new TerminalBlocklistController(service,mock(UserRepositories.UserRepo.class),policy);
        var user=new SysUser();user.setId(1L);user.setUsername("alice");
        var req=new MockHttpServletRequest();req.setAttribute(AuthInterceptor.ATTR_USER,user);
        var body=new TerminalBlocklistController.SaveRequest(List.of("test-fragment"));
        doThrow(new BizException(403,"无权修改")).when(policy).write(eq(user), any(Runnable.class));
        assertThrows(BizException.class,()->controller.save(body,req));
        verify(service,never()).save(anyList());
        doAnswer(invocation -> { invocation.getArgument(1, Runnable.class).run(); return null; })
            .when(policy).write(eq(user), any(Runnable.class));
        when(service.save(List.of("test-fragment"))).thenReturn(List.of("test-fragment"));
        assertEquals(List.of("test-fragment"),controller.save(body,req).getData());
    }
    @Test void configurationRejectsMultilineAndOversizedValues() {
        var config=mock(SystemConfigService.class);var service=new TerminalBlocklistService(config);
        assertThrows(BizException.class,()->service.save(List.of("one\ntwo")));
        assertThrows(BizException.class,()->service.save(java.util.stream.IntStream.range(0, 20)
            .mapToObj(i -> i + "x".repeat(150)).toList()));
        verify(config,never()).set(anyString(),anyString());
    }
}
