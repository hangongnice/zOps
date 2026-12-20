package com.aiops.agent;

import com.aiops.config.AppProperties;
import com.aiops.common.ApiResponse;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostService;
import com.aiops.llm.LlmUserContext;
import com.aiops.security.AuthInterceptor;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 自动选择接口：开关关闭时绝不调用模型。 */
@ExtendWith(MockitoExtension.class)
class AutoChooseControllerTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock AppProperties.Agent props;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock AuthInterceptor streamTickets;
    @Mock HostService hostService;
    @Mock com.aiops.llm.LlmClient llm;
    @Mock SystemConfigService config;
    @Mock HttpServletRequest httpReq;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        SysUser alice = new SysUser();
        alice.setId(7L);
        alice.setUsername("alice");
        alice.setStatus(1);
        lenient().when(httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn("alice");
        lenient().when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo, streamTickets, config, llm,
            null, runs, streams);
    }

    private AgentController.AutoChooseRequest request() {
        AgentController.AutoChooseRequest req = new AgentController.AutoChooseRequest();
        req.setContext("磁盘满了");
        req.setOptions(List.of("直接清理", "先备份再清理"));
        req.setRecommend("先备份再清理");
        return req;
    }

    @Test
    void disabledReturnsEmptyWithoutCallingModel() {
        when(config.autoChooseEnabled()).thenReturn(false);

        ApiResponse<Map<String, Object>> resp = controller.autoChoose(request(), httpReq);

        assertEquals("", resp.getData().get("chosen"));
        verifyNoInteractions(llm);
    }

    @Test
    void enabledReturnsChosenOption() {
        when(config.autoChooseEnabled()).thenReturn(true);

        ApiResponse<Map<String, Object>> resp = controller.autoChoose(request(), httpReq);

        assertEquals("先备份再清理", resp.getData().get("chosen"));
    }

    @Test
    void undecidableReturnsEmptyString() {
        when(config.autoChooseEnabled()).thenReturn(true);
        when(llm.chat(org.mockito.ArgumentMatchers.anyList())).thenReturn("UNKNOWN");

        AgentController.AutoChooseRequest req = request();
        req.setRecommend(null);

        ApiResponse<Map<String, Object>> resp = controller.autoChoose(req, httpReq);

        assertEquals("", resp.getData().get("chosen"));
    }

    @Test
    void unknownUserFailsClosed() {
        when(config.autoChooseEnabled()).thenReturn(true);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.empty());

        com.aiops.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
            com.aiops.common.BizException.class,
            () -> controller.autoChoose(request(), httpReq));

        assertEquals(401, e.getCode());
        verifyNoInteractions(llm);
    }

    @Test
    void setsUserContextBeforeCallingModel() {
        when(config.autoChooseEnabled()).thenReturn(true);
        SysUser alice = new SysUser();
        alice.setId(7L);
        alice.setUsername("alice");
        alice.setStatus(1);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(alice));

        java.util.concurrent.atomic.AtomicReference<Long> seen =
            new java.util.concurrent.atomic.AtomicReference<>();
        when(llm.chat(org.mockito.ArgumentMatchers.anyList())).thenAnswer(inv -> {
            seen.set(LlmUserContext.get());
            return "先备份再清理";
        });

        AgentController.AutoChooseRequest req = request();
        req.setRecommend(null);

        ApiResponse<Map<String, Object>> resp = controller.autoChoose(req, httpReq);

        assertEquals("先备份再清理", resp.getData().get("chosen"));
        assertEquals(7L, seen.get(), "调用模型时必须已设置该用户的上下文");
        assertEquals(null, LlmUserContext.get(), "调用结束后必须清掉上下文");
    }
}
