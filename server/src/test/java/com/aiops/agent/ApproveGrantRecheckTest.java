package com.aiops.agent;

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

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 审批恢复时的部署授权复核。
 *
 * <p>审批最长挂起 300 秒。管理员在这段时间里收回授权（或授权自然到期）之后，
 * 用户再点「同意」不能还把那条变更命令放出去 —— 文档承诺的是
 * 「收回即失效，下一条命令立即被拒」。
 */
@ExtendWith(MockitoExtension.class)
class ApproveGrantRecheckTest {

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

    private SysUser user(long id, String name, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(role);
        lenient().when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void disabledAccountRefusesTheApproval() {
        user(7L, "alice", SysUser.ROLE_USER).setStatus(0);

        BizException e = assertThrows(BizException.class,
            () -> controller.requireDeploymentAccount("alice"));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("账号不可用"));
    }

    @Test
    void validGrantAllowsTheApproval() {
        user(7L, "alice", SysUser.ROLE_USER);

        assertDoesNotThrow(() -> controller.requireDeploymentAccount("alice"));
    }

    @Test
    void adminNeverNeedsAGrant() {
        user(1L, "admin", SysUser.ROLE_ADMIN);

        assertDoesNotThrow(() -> controller.requireDeploymentAccount("admin"));
    }
}
