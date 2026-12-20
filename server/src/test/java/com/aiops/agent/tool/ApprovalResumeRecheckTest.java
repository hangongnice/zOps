package com.aiops.agent.tool;

import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审批恢复时的复核。
 *
 * <p>审批最长可挂起 300 秒，而权限模式是随时可改的。如果恢复时不再过一遍判定，
 * 「管理员把模式收紧 / 收回部署授权」在挂起窗口内就完全不起作用 ——
 * 用户点一下「同意」，一条早先发出的审批就能执行一条现在已被禁止的命令。
 *
 * <p>这里钉住两点：① 模式收紧为「只读规划 / 不打扰」后，已批准的写操作不再执行；
 * ② 模式未收紧时照常执行（不能把审批功能整体废掉）。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalResumeRecheckTest {

    @Mock SystemConfigService configService;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock com.aiops.repo.UserRepositories.UserRepo users;
    @Mock com.aiops.deploy.DeployGrantService grants;

    private ExecCommandTool tool;
    private Host host;
    private ToolContext deployCtx;

    @BeforeEach
    void setUp() {
        CommandGuard guard = new CommandGuard(configService);
        tool = new ExecCommandTool(hostService, ssh, guard, audit, configService, users);
        var user = new com.aiops.user.SysUser();
        user.setUsername("tester");
        lenient().when(users.findByUsername("tester")).thenReturn(java.util.Optional.of(user));
        lenient().when(grants.canMakeChanges(user, 1L)).thenReturn(true);

        host = new Host();
        host.setId(1L);
        host.setName("测试机");
        lenient().when(hostService.require(1L)).thenReturn(host);
        lenient().when(hostService.decryptPassword(host)).thenReturn("pw");

        deployCtx = new ToolContext("tester", 1L, null, TaskMode.DEPLOY);
    }

    private Map<String, Object> cmd(String command) {
        return Map.of("command", command);
    }

    @Test
    void approvedWriteStillRunsWhenModeUnchanged() {
        when(configService.permissionMode()).thenReturn(PermissionMode.DEFAULT);
        when(ssh.exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "ok", "", 5, false, null));

        ExecCommandTool.Result r = tool.runApproved(cmd("systemctl restart nginx"), deployCtx, "admin");

        assertFalse(r.isHardBlocked(), "模式未变时，已批准的写操作应当执行：" + r.getReason());
        verify(ssh).exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt());
    }

    @Test
    void approvedWriteIsRefusedWhenModeTightenedToPlan() {
        // 挂起期间管理员把模式切成「只读规划」
        when(configService.permissionMode()).thenReturn(PermissionMode.PLAN);

        ExecCommandTool.Result r = tool.runApproved(cmd("systemctl restart nginx"), deployCtx, "admin");

        assertTrue(r.isHardBlocked(),
            "模式已收紧为只读规划，已批准的写操作不能再执行：" + r.getReason());
        assertNotNull(r.getReason());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
        // 拒绝也要留审计
        verify(audit).recordForHost(eq(host), eq("tester"), eq("systemctl restart nginx"),
            anyString(), eq(false), anyString(), isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void approvedWriteIsRefusedWhenModeTightenedToDontAsk() {
        // 挂起期间模式切成「不打扰」：没有预先放行的命令一律不执行
        when(configService.permissionMode()).thenReturn(PermissionMode.DONT_ASK);

        ExecCommandTool.Result r = tool.runApproved(cmd("systemctl restart nginx"), deployCtx, "admin");

        assertTrue(r.isHardBlocked(),
            "模式已收紧为不打扰，已批准的写操作不能再执行：" + r.getReason());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void hardBlockedCommandIsStillRefusedAfterApproval() {
        // 与模式无关的硬底线：人工批准也不允许。
        // 硬拒在模式判定之前就返回，所以这里不 stub permissionMode。
        ExecCommandTool.Result r = tool.runApproved(cmd("rm -rf /"), deployCtx, "admin");

        assertTrue(r.isHardBlocked(), "硬禁止的命令在批准后仍应拒绝：" + r.getReason());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
        assertEquals(false, r.isNeedsApproval());
    }
}
