package com.aiops.agent.tool;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * exec_command 工具的护栏交互测试 —— 这是整个 Agent 最危险的一条路径。
 *
 * <p>为什么这里用 Mockito 而不是真 SSH：本测试关心的是"命令该不该被拦、拦到什么程度"，
 * 属于纯粹的判定逻辑。真连机器既慢又不稳，还会让"写命令"真的落到服务器上。
 * 命令下发前到底走没走 SSH、有没有写审计，用 verify 断言即可。
 *
 * <p>护栏用真实的 {@link CommandGuard}：判定逻辑本身就是被测对象的一部分，
 * 不能一起 mock 掉，否则测的是"mock 说了什么"。
 */
@ExtendWith(MockitoExtension.class)
class ExecCommandToolTest {

    @Mock SystemConfigService configService;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock com.aiops.repo.UserRepositories.UserRepo users;
    @Mock com.aiops.deploy.DeployGrantService grants;

    /** 真护栏，不是 mock */
    private CommandGuard guard;

    private ExecCommandTool tool;
    private Host host;
    private ToolContext ctx;

    @ParameterizedTest
    @CsvSource({"0,true", "1,true", "0,false", "1,false"})
    void approvedReceiptSurvivesAuditFailure(int code, boolean failAudit) {
        String command = "systemctl restart nginx";
        when(ssh.exec(eq(host), eq("pw"), eq(command), anyInt()))
            .thenReturn(new SshExecResult(code, "output password=example-secret", "detail", 12, false, null));
        if (failAudit) when(audit.recordForHost(eq(host), any(), eq(command), any(), eq(true),
            any(), eq(code), any(), any(), eq(12L))).thenThrow(new IllegalStateException("storage"));
        var result = tool.runApproved(cmd(command), ctx, "tester");
        assertEquals(code, result.getExitCode());
        assertTrue(result.getStdout().contains("output"));
        assertFalse(result.getStdout().contains("example-secret"));
        assertEquals("detail", result.getStderr());
        assertNull(result.getErrorMessage());
        assertEquals(failAudit, result.isAuditUnconfirmed());
        verify(ssh).exec(eq(host), eq("pw"), eq(command), anyInt());
        verify(audit).recordForHost(eq(host), any(), eq(command), any(), eq(true), any(), eq(code), any(), any(), eq(12L));
    }

    @BeforeEach
    void setUp() {
        // 默认用只读模式（写操作需审批）—— 全自动模式的行为另有专门的测试
        lenient().when(configService.permissionMode()).thenReturn(PermissionMode.DEFAULT);
        guard = new CommandGuard(configService);
        tool = new ExecCommandTool(hostService, ssh, guard, audit, configService, users);
        var user = new com.aiops.user.SysUser();
        user.setUsername("tester");
        lenient().when(users.findByUsername("tester")).thenReturn(java.util.Optional.of(user));
        lenient().when(grants.canMakeChanges(user, 1L)).thenReturn(true);

        host = new Host();
        host.setId(1L);
        host.setName("测试机");

        // 默认主机存在且密码可解；用 lenient 是因为并非每个用例都会走到这一步
        lenient().when(hostService.require(1L)).thenReturn(host);
        lenient().when(hostService.decryptPassword(host)).thenReturn("pw");

        ctx = new ToolContext("tester", 1L, null, com.aiops.agent.TaskMode.DEPLOY);
    }

    private Map<String, Object> cmd(String command) {
        return Map.of("command", command);
    }

    // ==================== 只读：放行 ====================

    @Test
    void readOnlyCommand_returnsNeedsApprovalFalse() {
        when(ssh.exec(eq(host), eq("pw"), eq("df -h"), anyInt()))
            .thenReturn(new SshExecResult(0, "Filesystem Size Used\n/dev/sda1 50G 40G", "", 12, false, null));

        ExecCommandTool.Result r = tool.run(cmd("df -h"), ctx);

        assertFalse(r.isNeedsApproval(), "只读命令不该弹审批：" + r.getReason());
        assertFalse(r.isHardBlocked(), "只读命令不该被硬拒绝");
        assertNull(r.getErrorMessage(), "正常执行不应有错误信息");
        assertEquals(0, r.getExitCode(), "退出码应来自 SSH 结果");
        verify(ssh).exec(eq(host), eq("pw"), eq("df -h"), anyInt());
        // 放行的命令也必须留审计
        verify(audit).recordForHost(eq(host), eq("tester"), eq("df -h"), eq(CommandAudit.SOURCE_AGENT),
            eq(true), isNull(), eq(0), anyString(), anyString(), anyLong());
    }

    @Test
    void commandOutputIsRedactedBeforeItReachesAgentConsumers() {
        when(ssh.exec(eq(host), eq("pw"), eq("df -h"), anyInt()))
            .thenReturn(new SshExecResult(0, "usage=90%\npassword=example-secret", "token=example-token", 12, false, null));

        ExecCommandTool.Result result = tool.run(cmd("df -h"), ctx);

        assertTrue(result.getStdout().contains("usage=90%"));
        assertFalse(result.getStdout().contains("example-secret"));
        assertFalse(result.getStderr().contains("example-token"));
    }

    @Test
    void approvedCommandOutputIsAlsoRedacted() {
        when(ssh.exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt()))
            .thenReturn(new SshExecResult(0, "password=example-secret", "", 12, false, null));
        ExecCommandTool.Result result = tool.runApproved(cmd("systemctl restart nginx"), ctx, "tester");
        assertFalse(result.getStdout().contains("example-secret"));
        assertTrue(result.getStdout().contains("***"));
    }

    // ==================== 部署模式：普通写直接执行 ====================

    @Test
    void deployMode_ordinaryWrite_runsWithoutApproval() {
        when(ssh.exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt()))
            .thenReturn(new SshExecResult(0, "", "", 10, false, null));

        ExecCommandTool.Result r = tool.run(cmd("systemctl restart nginx"), ctx);

        assertFalse(r.isNeedsApproval(), "部署模式下普通写不需要逐条审批：" + r.getReason());
        assertFalse(r.isHardBlocked(), "普通写不该被硬拒绝");
        verify(ssh).exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt());
    }

    @Test
    void unknownScriptAlwaysRequestsHumanApprovalEvenInAutoAndApprovedPlan() {
        com.aiops.agent.PlanApproval.bind(new java.util.concurrent.atomic.AtomicBoolean(true));
        try {
            for (PermissionMode mode : new PermissionMode[]{PermissionMode.DEFAULT, PermissionMode.AUTO}) {
                when(configService.permissionMode()).thenReturn(mode);
                ExecCommandTool.Result result = tool.run(cmd("bash /tmp/deploy.sh"), ctx);
                assertTrue(result.isNeedsApproval(), mode + " should request approval");
                assertTrue(result.getReason().contains("脚本文件"));
            }
            verify(ssh, never()).exec(any(), any(), any(), anyInt());
        } finally {
            com.aiops.agent.PlanApproval.unbind();
        }
    }

    @Test
    void unknownScriptCanExecuteAfterIndividualApproval() {
        when(ssh.exec(eq(host), eq("pw"), eq("bash /tmp/deploy.sh"), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 10, false, null));
        assertTrue(tool.run(cmd("bash /tmp/deploy.sh"), ctx).isNeedsApproval());
        ExecCommandTool.Result result = tool.runApproved(cmd("bash /tmp/deploy.sh"), ctx, "tester");
        assertFalse(result.isHardBlocked());
        assertEquals(0, result.getExitCode());
        verify(ssh).exec(eq(host), eq("pw"), eq("bash /tmp/deploy.sh"), anyInt());
    }

    @Test
    void approvedWrite_afterApproval_executesViaSsh() {
        // 审批通过后（runApproved）才真正下发。这是"AI 想做的"与"实际做的"之间
        // 那道人的开关，必须确认批准后确实会执行，而不是永远停在那里
        when(ssh.exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt()))
            .thenReturn(new SshExecResult(0, "", "", 30, false, null));

        ExecCommandTool.Result r = tool.runApproved(cmd("systemctl restart nginx"), ctx, "admin");

        assertFalse(r.isHardBlocked());
        assertFalse(r.isNeedsApproval());
        assertEquals(0, r.getExitCode());
        verify(ssh).exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt());
    }

    // ==================== 碰核心组件：硬拒绝 ====================

    @Test
    void coreComponentWrite_returnsHardBlocked() {
        ExecCommandTool.Result r = tool.run(cmd("kubectl delete pod x"), ctx);

        assertTrue(r.isHardBlocked(), "改 K8S 核心组件的命令必须硬拒绝（人工批准也不行）：" + r.getReason());
        assertFalse(r.isNeedsApproval(), "硬拒绝就不该再走审批流程");
        assertNull(r.getErrorMessage());
        // 硬拒绝的命令绝不能下发
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
        verify(audit).recordForHost(eq(host), eq("tester"), eq("kubectl delete pod x"),
            eq(CommandAudit.SOURCE_AGENT), eq(false), contains("硬拒绝"),
            isNull(), isNull(), isNull(), eq(0L));
    }

    // ==================== 命令替换：硬拒绝 ====================

    @Test
    void commandSubstitution_returnsHardBlocked() {
        // $(...) 里的内容运行时才确定，静态看不清 —— 不能给人工审批机会，
        // 否则用户看到的是无害的 kill，批准后执行的可能是别的东西
        ExecCommandTool.Result r = tool.run(cmd("kill -9 $(pidof x)"), ctx);

        assertTrue(r.isHardBlocked(), "含 $(...) 命令替换的命令必须硬拒绝：" + r.getReason());
        assertNull(r.getErrorMessage());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    @Test
    void backtickSubstitution_returnsHardBlocked() {
        // 反引号是另一种命令替换，同样看不清，必须一并硬拒
        ExecCommandTool.Result r = tool.run(cmd("kill -9 `pidof x`"), ctx);

        assertTrue(r.isHardBlocked(), "含反引号命令替换的命令必须硬拒绝：" + r.getReason());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    // ==================== 参数缺失与错误处理 ====================

    @Test
    void missingCommand_returnsError() {
        ExecCommandTool.Result r = tool.run(Map.of(), ctx);

        assertFalse(r.isNeedsApproval());
        assertFalse(r.isHardBlocked());
        assertEquals("缺少 command 参数", r.getErrorMessage(), "缺 command 应给出明确错误");
        // 参数就不全，不该有任何副作用
        verifyNoInteractions(ssh, hostService, audit);
    }

    @Test
    void missingHostId_returnsError() {
        // 会话没选主机、模型也没指定 hostId 时，没法确定去哪台机器执行
        ToolContext noHost = new ToolContext("tester", null, null, com.aiops.agent.TaskMode.DEPLOY);

        ExecCommandTool.Result r = tool.run(cmd("uptime"), noHost);

        assertFalse(r.isNeedsApproval());
        assertFalse(r.isHardBlocked());
        assertTrue(r.getErrorMessage() != null && r.getErrorMessage().contains("没有指定主机"),
            "缺主机时应提示先确定目标机，实际：" + r.getErrorMessage());
        assertTrue(r.getErrorMessage().contains("list_hosts"),
            "提示里应引导模型调用 list_hosts 看看有哪些机器");
        verifyNoInteractions(ssh, audit);
    }

    @Test
    void unknownHost_returnsError() {
        when(hostService.require(99L)).thenThrow(new BizException(404, "主机不存在：99"));
        ToolContext badHost = new ToolContext("tester", 99L, null, com.aiops.agent.TaskMode.DEPLOY);

        ExecCommandTool.Result r = tool.run(cmd("uptime"), badHost);

        assertFalse(r.isNeedsApproval());
        assertFalse(r.isHardBlocked());
        assertTrue(r.getErrorMessage() != null && r.getErrorMessage().contains("找不到 hostId=99"),
            "主机不存在时应给出可读提示，实际：" + r.getErrorMessage());
        verifyNoInteractions(ssh, audit);
    }

    // ==================== 全自动模式 ====================

    @Test
    void backupFailureStopsBothAutomaticAndApprovedWrites() {
        var versions = mock(com.aiops.version.FileVersionService.class);
        tool.setFileVersions(versions);
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        when(versions.beforeAiWrite(eq(host), eq("tester"), isNull(), any()))
            .thenThrow(new BizException(409, "文件备份失败，尚未执行变更"));
        assertTrue(tool.run(cmd("systemctl restart nginx"), ctx).isHardBlocked());
        assertTrue(tool.runApproved(cmd("systemctl restart nginx"), ctx, "tester").isHardBlocked());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void fullAuto_normalWrite_runsWithoutAsking() {
        // 部署授权本身就是一道闸：普通变更不再额外弹「第一条写操作」。
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecResult(0, "", "", 10, false, null));

        ExecCommandTool.Result r = tool.run(
            Map.of("command", "docker stop mysql", "purpose", "重启容器"), ctx);

        assertFalse(r.isNeedsApproval(), "全自动 + 部署模式，普通变更应直接执行：" + r.getReason());
        assertEquals(0, r.getExitCode());
        verify(ssh).exec(eq(host), eq("pw"), eq("docker stop mysql"), anyInt());
    }

    @Test
    void fullAuto_dangerousWrite_stillAsks() {
        // 危险档不再被「全自动」吞掉：必须弹窗确认，并由审计层实时上报管理员。
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);

        ExecCommandTool.Result r = tool.run(Map.of("command", "docker volume rm appdata"), ctx);

        assertTrue(r.isNeedsApproval(), "全自动下的危险操作也要确认：" + r.getReason());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    /**
     * 但**用户自己写在规则表里**的"必须授权"要求，全自动也不跳过。
     *
     * <p>{@code bypassPermissions} 跳过常规交互询问，
     * 而用户规则表里的禁止或必须授权规则仍然生效 —— 用户显式写下的规则优先级更高。
     * 这里测的是同一原则在"必须授权"那张表上的体现。
     */
    @Test
    void fullAuto_userAskRule_stillNeedsApproval() {
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        when(configService.all()).thenReturn(Map.of(CommandGuard.KEY_ASK, "systemctl stop *"));

        ExecCommandTool.Result r = tool.run(Map.of("command", "systemctl stop nginx"), ctx);

        assertTrue(r.isNeedsApproval(),
            "用户显式要求授权的命令，连全自动模式也要停下来问：" + r.getReason());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    /**
     * 「只读规划」：只读命令照常执行，写操作直接拒绝（{@code plan} 模式）。
     *
     * <p>语义是"先给方案、别动手" —— 所以它**不弹审批**，而是拒绝并让模型去写方案。
     */
    @Test
    void planOnly_runsReads_butRefusesWrites() {
        when(configService.permissionMode()).thenReturn(PermissionMode.PLAN);
        when(ssh.exec(eq(host), eq("pw"), eq("df -h"), anyInt()))
            .thenReturn(new SshExecResult(0, "/dev/sda1 50%", "", 12, false, null));

        // 只读：照跑（否则它没法排查）
        assertFalse(tool.run(cmd("df -h"), ctx).isHardBlocked(), "只读命令不该被规划模式拦");

        // 写：拒绝，且不弹审批
        ExecCommandTool.Result w = tool.run(cmd("systemctl restart nginx"), ctx);
        assertTrue(w.isHardBlocked(), "规划模式下写操作要被拒：" + w.getReason());
        assertFalse(w.isNeedsApproval(), "规划模式不弹审批 —— 卡在审批上就自相矛盾了");
        assertTrue(w.getErrorMessage().contains("只读规划"), "要告诉模型为什么不能动：" + w.getErrorMessage());
    }

    /**
     * 「不打扰」：只读照跑；写操作只有**规则表预先批准过**的才执行，其余拒绝。
     */
    @Test
    void dontAsk_runsPreApprovedOnly() {
        when(configService.permissionMode()).thenReturn(PermissionMode.DONT_ASK);
        when(ssh.exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt()))
            .thenReturn(new SshExecResult(0, "", "", 30, false, null));

        // 没预先批准 → 拒绝（不是弹审批）
        ExecCommandTool.Result refused = tool.run(cmd("systemctl restart nginx"), ctx);
        assertTrue(refused.isHardBlocked(), "未预先批准的写操作应被拒：" + refused.getReason());
        assertFalse(refused.isNeedsApproval());
        assertTrue(refused.getErrorMessage().contains("预先批准"), refused.getErrorMessage());

        // 规则表放行过 → 直接执行
        when(configService.all()).thenReturn(Map.of(CommandGuard.KEY_ALLOW, "systemctl restart nginx"));

        ExecCommandTool.Result okResult = tool.run(cmd("systemctl restart nginx"), ctx);
        assertFalse(okResult.isHardBlocked(), "预先批准过的命令应当执行");
        verify(ssh).exec(eq(host), eq("pw"), eq("systemctl restart nginx"), anyInt());
    }

    /** 「默认」模式下，危险命令仍然要人工确认 */
    @Test
    void defaultMode_dangerousCommand_stillNeedsApproval() {
        when(configService.permissionMode()).thenReturn(PermissionMode.DEFAULT);

        ExecCommandTool.Result r = tool.run(Map.of("command",
            "mysql -uroot -e 'DROP DATABASE ops'"), ctx);

        assertTrue(r.isNeedsApproval(), "默认模式下危险命令仍要问：" + r.getReason());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    /**
     * 「自动 + 自审」模式下，危险命令不由工具层转人工，而是交给 AgentLoop 的自审环节
     * （用模型分类器代替人审批）。
     *
     * <p>自审会分级：高风险直接拒绝、中风险仍询问用户，因此「放行到自审」不等于放开。
     * 判定矩阵见 {@link PermissionMode#decide}。
     */
    @Test
    void autoMode_dangerousCommand_goesToReviewInsteadOfHuman() {
        when(configService.permissionMode()).thenReturn(PermissionMode.AUTO);
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 10, false, null));

        ExecCommandTool.Result r = tool.run(Map.of("command",
            "mysql -uroot -e 'DROP DATABASE ops'"), ctx);

        assertFalse(r.isNeedsApproval(),
            "auto 模式下危险命令放行到自审环节，工具层不再把它转成人工审批");
        assertFalse(r.isHardBlocked(), "它没有被拒绝 —— 只是换了由谁来判定");
    }

    @Test
    void fullAuto_readOnly_stillExecutesDirectly() {
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 10, false, null));

        ExecCommandTool.Result r = tool.run(Map.of("command", "df -h"), ctx);

        assertFalse(r.isNeedsApproval());
        verify(ssh).exec(eq(host), eq("pw"), eq("df -h"), anyInt());
    }

    @Test
    void fullAuto_k8sCoreComponent_isStillHardBlocked() {
        // 全自动也不放开这条底线：那是一个正在运行的集群，不是待排查的业务
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);

        ExecCommandTool.Result r = tool.run(Map.of("command", "systemctl stop kubelet"), ctx);

        assertTrue(r.isHardBlocked(), "全自动模式下 K8S 核心组件写操作仍应硬拒绝");
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    @Test
    void planMode_refusesOrdinaryWrite() {
        // 只读规划：写操作一律拒绝，不弹审批
        when(configService.permissionMode()).thenReturn(PermissionMode.PLAN);

        ExecCommandTool.Result r = tool.run(Map.of("command", "systemctl restart nginx"), ctx);

        assertTrue(r.isHardBlocked(), "只读规划模式下写操作应被拒绝：" + r.getReason());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }

    /**
     * ip/date 等命令的读写分档不能影响全自动模式：
     * AUTO / BYPASS 的语义是「不再询问」，工具层不应把它转成人工审批。
     */
    @Test
    void fullAuto_networkAndClockWrites_stillRunWithoutAsking() {
        when(configService.permissionMode()).thenReturn(PermissionMode.AUTO);
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecResult(0, "", "", 10, false, null));

        ExecCommandTool.Result net = tool.run(
            Map.of("command", "ip link set eth0 down", "purpose", "测试网络写"), ctx);
        assertFalse(net.isNeedsApproval(),
            "AUTO 模式下网络写操作仍应自动执行：" + net.getReason());

        // BYPASS 下普通变更同样直接执行，不需要任何前置确认。
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        ExecCommandTool.Result clock = tool.run(
            Map.of("command", "date -s '2020-01-01'", "purpose", "测试改时间"), ctx);
        assertFalse(clock.isNeedsApproval(),
            "确认过一次后 BYPASS 模式下改时间应自动执行：" + clock.getReason());

        verify(ssh, org.mockito.Mockito.times(2)).exec(any(), any(), any(), anyInt());
    }

    /** Agent 通道不能绕过主机归属：没有权限时必须在连 SSH 之前就停住。 */
    @Test
    void hostNotOwned_refusesBeforeAnySsh() {
        org.mockito.Mockito.doThrow(
                new BizException(403, "只有添加这台主机的人或管理员可以修改或删除它"))
            .when(hostService).assertCanUse(host, "tester");

        ExecCommandTool.Result r = tool.run(cmd("df -h"), ctx);

        assertEquals("只有添加这台主机的人或管理员可以修改或删除它", r.getErrorMessage());
        verify(ssh, never()).exec(any(), any(), any(), anyInt());
    }
}
