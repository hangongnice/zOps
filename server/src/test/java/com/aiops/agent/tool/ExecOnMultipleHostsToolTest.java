package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.batch.BatchEngine;
import com.aiops.batch.BatchHostResult;
import com.aiops.repo.TaskRepositories;
import com.aiops.batch.BatchTask;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多机执行工具的授权边界测试。
 *
 * <p>批量的判定与单机 {@code exec_command} 一致：
 * <ul>
 *   <li>只读 → 直接执行</li>
 *   <li>普通写 → 全自动模式直接执行；需审批模式要授权</li>
 *   <li>危险（rm/mkfs/关机…）→ <b>任何模式都要授权</b></li>
 *   <li>硬拒绝（命令替换、K8S 核心组件写操作）→ 拒绝，连授权机会都没有</li>
 * </ul>
 *
 * <p>尤其要保证「危险命令在全自动模式下也必须授权」，
 * 否则批量范围可以自主执行 rm。
 */
@ExtendWith(MockitoExtension.class)
class ExecOnMultipleHostsToolTest {

    @Mock HostService hostService;
    @Mock BatchEngine batchEngine;
    @Mock TaskRepositories.BatchHostResultRepo resultRepo;
    @Mock AuditQueryService audit;
    @Mock SystemConfigService configService;

    private final CommandGuard guard = new CommandGuard();
    private ExecOnMultipleHostsTool tool;

    @BeforeEach
    void setUp() {
        tool = new ExecOnMultipleHostsTool(hostService, batchEngine, resultRepo, guard, audit,
            configService);
        lenient().when(configService.permissionMode()).thenReturn(PermissionMode.DEFAULT);
    }

    private Map<String, Object> args(String command) {
        return Map.of("hostIds", List.of(1L, 2L), "command", command, "purpose", "看磁盘");
    }

    private void mockBatchTask(String command) {
        BatchTask task = new BatchTask();
        task.setId(99L);
        lenient().when(batchEngine.createTask(anyList(), anyString(), eq(command),
            anyString(), anyString(), anyBoolean())).thenReturn(task);

        BatchHostResult r1 = new BatchHostResult();
        r1.setHostName("机器A");
        r1.setHostAddr("10.0.0.1:22");
        r1.setOk(1);
        r1.setExitCode(0);
        r1.setStdout("ok");
        lenient().when(resultRepo.findByBatchIdOrderByIdAsc(99L)).thenReturn(List.of(r1));
    }

    // ==================== 只读：直接执行 ====================

    @Test
    void readOnlyCommand_executesWithoutAuthorization() {
        mockBatchTask("df -h");

        ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("df -h"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));
        assertFalse(pre.isNeedsApproval(), "只读命令不需要授权");
        assertFalse(pre.isWrite());

        ExecOnMultipleHostsTool.Result r =
            tool.executeAuthorized(args("df -h"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY), pre, null);

        assertFalse(r.isHardBlocked());
        assertTrue(r.getRendered().contains("机器A"), "结果应包含各主机输出");
        verify(batchEngine).run(eq(99L), anyList(), eq(false));
    }

    @Test
    void batchResultIsRedactedBeforeBeingReturnedToModel() {
        mockBatchTask("df -h");
        BatchHostResult result = new BatchHostResult();
        result.setHostName("机器A"); result.setHostAddr("example.test:22"); result.setOk(1);
        result.setStdout("usage=90%\npassword=example-secret");
        when(resultRepo.findByBatchIdOrderByIdAsc(99L)).thenReturn(List.of(result));
        var context = new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY);
        var pre = tool.preCheck(args("df -h"), context);

        String rendered = tool.executeAuthorized(args("df -h"), context, pre, null).getRendered();
        assertTrue(rendered.contains("usage=90%"));
        assertFalse(rendered.contains("example-secret"));
    }

    // ==================== 批量范围禁止写操作 ====================

    /**
     * 批量范围里，<b>任何模式下的写操作都不下发</b>。
     *
     * <p>为什么单独一条硬约束：一次 rm 会同时作用到 N 台机器，而授权只点一下 ——
     * 影响面被放大 N 倍，但人的注意力没有。要改系统，先让用户选定具体某一台。
     *
     * <p>注意它与"权限模式"是两回事：模式管的是"授权到什么程度"，
     * 这条管的是"这个动作在批量范围里压根不该发生"。
     */
    @Test
    void writeCommand_isRefusedInBatchScope_inEveryMode() {
        for (PermissionMode m : PermissionMode.values()) {
            when(configService.permissionMode()).thenReturn(m);

            // 普通写
            ExecOnMultipleHostsTool.Pre w = tool.preCheck(args("systemctl restart nginx"),
                new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));
            assertTrue(w.hardBlocked(), m.wire() + " 模式下批量普通写也应当被拒");

            // 拒绝文案是分层的（有意为之）：
            //   · plan / dontAsk 先由**模式自己**拒 —— "现在是只读规划模式"，这更贴切
            //   · 其余模式（default/acceptEdits/auto/bypass）由**批量禁写**那条兜住，
            //     提示里会告诉模型"先选定具体某一台主机"
            // 无论哪一层，都必须给出可执行的下一步，不能只说"不行"。
            boolean noAskMode = m == PermissionMode.PLAN || m == PermissionMode.DONT_ASK;
            if (noAskMode) {
                assertTrue(w.reason().contains("模式"),
                    "plan/dontAsk 应当由模式理由先拒：" + w.reason());
            } else {
                assertTrue(w.reason().contains("选定"),
                    "其余模式应当提示「先选定某一台主机」：" + w.reason());
            }

            // 危险写
            ExecOnMultipleHostsTool.Pre d = tool.preCheck(args("rm -rf /var/tmp/x"),
                new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));
            assertTrue(d.hardBlocked(), m.wire() + " 模式下批量危险写也应当被拒");
        }
    }

    /** 即便拿到了人工授权，批量范围也不下发写操作 */
    @Test
    void writeCommand_isRefused_evenWhenHumanApproved() {
        when(configService.permissionMode()).thenReturn(PermissionMode.DEFAULT);
        ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("systemctl restart nginx"),
            new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        ExecOnMultipleHostsTool.Result r = tool.executeAuthorized(
            args("systemctl restart nginx"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY), pre, "admin");

        assertTrue(r.isHardBlocked(), "批量范围不该因为点了授权就下发写操作");
        verify(batchEngine, never()).run(anyLong(), anyList(), anyBoolean());
    }

    /** 拒绝必须留审计：批量是最不能"悄悄跑出去"的地方 */
    @Test
    void writeCommand_refusal_isAudited() {
        when(configService.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);

        tool.preCheck(args("rm -rf /var/tmp/x"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        verify(audit).record(isNull(), eq("admin"), contains("批量"),
            eq(CommandAudit.SOURCE_AGENT), eq(false), contains("批量范围禁写"),
            isNull(), isNull(), isNull(), anyLong());
    }

    /**
     * 两种「不弹框」模式（{@code plan} / {@code dontAsk}）在批量场景下必须拦截。
     *
     * <p>批量是最需要这道保证的地方：一条命令影响 N 台机器，
     * 绝不能因为新模式没处理就悄悄跑出去。
     */
    @Test
    void planOnlyAndDontAsk_refuseBatchWrites() {
        for (PermissionMode m : new PermissionMode[]{
            PermissionMode.PLAN, PermissionMode.DONT_ASK}) {
            when(configService.permissionMode()).thenReturn(m);
            ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("systemctl restart nginx"),
                new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));
            assertTrue(pre.hardBlocked(),
                m + " 模式下批量写操作应被拒绝，而不是弹审批：" + pre.reason());
        }
    }

    /** 但这两种模式下，只读批量照常跑 */
    @Test
    void planOnlyAndDontAsk_allowBatchReads() {
        for (PermissionMode m : new PermissionMode[]{
            PermissionMode.PLAN, PermissionMode.DONT_ASK}) {
            when(configService.permissionMode()).thenReturn(m);
            ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("df -h"),
                new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));
            assertFalse(pre.hardBlocked(), m + " 模式下只读批量不该被拦");
            assertFalse(pre.isNeedsApproval());
        }
    }

    // ==================== 硬拒绝：连授权机会都没有 ====================

    @Test
    void hardBlockedCommand_neverRuns() {
        // kubectl delete pod x：写操作 + 碰 K8S 集群控制入口 → 硬拒
        ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("kubectl delete pod nginx"),
            new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        assertTrue(pre.hardBlocked());
        assertFalse(pre.isNeedsApproval(), "硬拒绝的命令不给授权机会");

        ExecOnMultipleHostsTool.Result r = tool.executeAuthorized(
            args("kubectl delete pod nginx"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY), pre, "admin");

        assertTrue(r.isHardBlocked(), "即便带了批准人也不执行");
        verify(batchEngine, never()).createTask(anyList(), anyString(), anyString(),
            anyString(), anyString(), anyBoolean());
    }

    @Test
    void commandSubstitution_hardBlocked() {
        // $(...) 内容静态判定不了 —— 批量下发到 N 台更不可能给授权
        ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("df $(reboot)"),
            new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        assertTrue(pre.hardBlocked());
        verify(batchEngine, never()).run(any(), anyList(), anyBoolean());
    }

    // ==================== 目标范围描述 ====================

    @Test
    void scopeLabel_listsTargetCount() {
        ExecOnMultipleHostsTool.Pre pre = tool.preCheck(args("df -h"),
            new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        assertEquals(2, pre.getHostIds().size());
        assertTrue(pre.getScopeLabel().contains("2 台"),
            "审批弹窗要能看出这次影响几台机器：" + pre.getScopeLabel());
    }
}
