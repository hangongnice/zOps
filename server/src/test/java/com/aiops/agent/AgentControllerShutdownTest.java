package com.aiops.agent;

import com.aiops.deploy.DeployGrantService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 停机时正在跑的排查必须被中止。
 *
 * <p>不停的话，优雅停机的那 45 秒里 Agent 循环仍在往目标主机上跑命令 ——
 * 服务已经准备下线，命令却还挂着，用户以为停了其实没停。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerShutdownTest {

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
            new AuthInterceptor(null, null), null, null, null, runs, streams);
    }

    @SuppressWarnings("unchecked")
    private Map<Long, AtomicBoolean> cancelsMap() throws Exception {
        Field f = AgentRunService.class.getDeclaredField("cancels");
        f.setAccessible(true);
        return (Map<Long, AtomicBoolean>) f.get(controller.runs());
    }

    @Test
    void shutdownMarksRunningSessionsCancelled() throws Exception {
        Map<Long, AtomicBoolean> cancels = cancelsMap();
        AtomicBoolean running = new AtomicBoolean(false);
        cancels.put(9L, running);

        controller.onShutdown();

        assertTrue(running.get(), "停机时正在跑的排查必须被标记为取消");
    }

    @Test
    void shutdownWithNothingRunningIsHarmless() throws Exception {
        // 没有在跑的排查时，停机钩子不能抛异常（否则会拖慢停机）
        controller.onShutdown();
        assertTrue(cancelsMap().isEmpty());
    }
}
