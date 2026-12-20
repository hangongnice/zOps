package com.aiops.managed.sshd;

import com.aiops.common.GlobalExceptionHandler;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SshManagementControllerTest {
    private final SshManagementService service = mock(SshManagementService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new SshManagementController(service,
        mock(UserRepositories.UserRepo.class))).setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void anonymousRequestsDoNotReachService() throws Exception {
        mvc.perform(get("/api/hosts/1/ssh-management/state")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/hosts/1/ssh-management/service").contentType("application/json")
            .content("{\"operation\":\"stop\"}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void authenticatedRoutesBindActionAndProtectPrivateResponsesFromCaching() throws Exception {
        SysUser user = new SysUser();
        user.setUsername("owner");
        when(service.read(1L, "owner", "state")).thenReturn(Map.of("active", "active"));
        mvc.perform(get("/api/hosts/1/ssh-management/state").requestAttr(AuthInterceptor.ATTR_USER, user))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.active").value("active"));
        when(service.write(1L, "owner", "private-key", Map.of("name", "deploy")))
            .thenReturn(Map.of("content", "test-private-key"));
        mvc.perform(post("/api/hosts/1/ssh-management/private-key").requestAttr(AuthInterceptor.ATTR_USER, user)
            .contentType("application/json").content("{\"name\":\"deploy\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
    }
}
