package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 同一会话并发请求时，占位标志必须只删自己那一个。
 *
 * <p>真 bug 回归：异常路径上用 {@code cancels.remove(id)} 无条件删除，
 * 会把【另一个请求正在跑的那次排查】的 cancel 标志一起删掉。后果是
 * 正在跑的排查停不下来（取消报「当前没有正在进行的排查」），
 * 会话删掉后命令仍在那台主机上继续执行。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerChatRaceTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;
    @Mock DeployGrantService deployGrants;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        com.aiops.config.AppProperties.Agent props = new com.aiops.config.AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private SysUser user(long id, String name, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(role);
        lenient().when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    /** 会话占位表。 */
    @SuppressWarnings("unchecked")
    private java.util.Map<Long, AtomicBoolean> cancelsMap() throws Exception {
        java.lang.reflect.Field f = AgentRunService.class.getDeclaredField("cancels");
        f.setAccessible(true);
        return (java.util.Map<Long, AtomicBoolean>) f.get(controller.runs());
    }

    @ParameterizedTest
    @ValueSource(longs = {9L, 128L, 4294967297L, Long.MAX_VALUE})
    void failedRequestDoesNotRemoveAnotherRunsCancelFlag(long sessionId) throws Exception {
        user(7L, "alice", SysUser.ROLE_USER);

        AgentSession s = new AgentSession();
        s.setId(sessionId);
        s.setCreatedBy("alice");
        when(sessions.require(sessionId)).thenReturn(s);

        // 主机不属于 alice：归属校验直接拒，chat() 抛异常
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(any(), eq("alice"));

        // 预置：会话 9 已经有人在跑（A 的 cancel 标志）
        java.util.Map<Long, AtomicBoolean> cancels = cancelsMap();
        AtomicBoolean flagA = new AtomicBoolean(false);
        cancels.put(sessionId, flagA);

        AgentController.ChatRequest req = new AgentController.ChatRequest("装 docker", null);
        req.setHostId(1L);

        assertThrows(BizException.class, () -> controller.chat(sessionId, req, reqAs("alice")));

        assertTrue(cancels.containsKey(sessionId),
            "别人正在跑的那次排查的 cancel 标志不能被这次失败请求删掉");
        assertTrue(cancels.get(sessionId) == flagA, "标志必须是原来那一个");
        verify(loop, never()).run(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void ownFailedRequestReleasesItsOwnFlag() throws Exception {
        user(7L, "alice", SysUser.ROLE_USER);

        AgentSession s = new AgentSession();
        s.setId(9L);
        s.setCreatedBy("alice");
        when(sessions.require(9L)).thenReturn(s);
        doThrow(new BizException(403, "这台主机不可用"))
            .when(hostService).assertCanUse(any(), eq("alice"));

        java.util.Map<Long, AtomicBoolean> cancels = cancelsMap();

        AgentController.ChatRequest req = new AgentController.ChatRequest("装 docker", null);
        req.setHostId(1L);

        assertThrows(BizException.class, () -> controller.chat(9L, req, reqAs("alice")));

        assertTrue(!cancels.containsKey(9L),
            "自己占位后失败，必须把自己的标志清掉，否则这次会话再也起不了新任务");
    }
}
