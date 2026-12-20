package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.batch.BatchEngine;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 钉住"单机工具与批量工具的处置必须一致"。
 *
 * <h3>为什么单独一条测试</h3>
 * 两个工具必须共用同一份模式判定：若各自维护矩阵，新增模式时容易只改一处，
 * 导致批量工具按旧规则执行，而批量一次会作用于 N 台机器。
 *
 * <p>本测试用**真实的两个工具实例**、同一批命令、逐个模式地比对它们的
 * {@code needsApproval} 与 {@code hardBlocked} 是否一致 —— 不是比对
 * {@code decide()} 自己（那是恒真断言，等于什么都没测）。
 *
 * <p>另外用一段"读源码文本"的结构守卫，挡住"有人又把矩阵写回工具类里"。
 */
@ExtendWith(MockitoExtension.class)
class PermissionMatrixParityTest {

    @Mock SystemConfigService configService;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock BatchEngine batchEngine;
    @Mock TaskRepositories.BatchHostResultRepo resultRepo;
    @Mock UserRepositories.UserRepo users;
    @Mock com.aiops.deploy.DeployGrantService grants;

    /** 真护栏，不是 mock */
    private final CommandGuard guard = new CommandGuard();

    private ExecCommandTool single;
    private ExecOnMultipleHostsTool multi;

    @BeforeEach
    void setUp() {
        single = new ExecCommandTool(hostService, ssh, guard, audit, configService, users);
        multi = new ExecOnMultipleHostsTool(hostService, batchEngine, resultRepo, guard, audit,
            configService);

        Host host = new Host();
        host.setId(1L);
        host.setName("机器A");
        lenient().when(hostService.require(anyLong())).thenReturn(host);
        lenient().when(hostService.decryptPassword(any(Host.class))).thenReturn("pw");
        // 判定为"直接跑"的那几档会真的走到执行 —— 桩掉 SSH，免得 NPE
        lenient().when(ssh.exec(any(Host.class), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "ok", "", 5, false, null));
    }

    /** 同一组输入下，两个工具的授权要求与硬拒绝判定必须一致 */
    private void assertParity(String command, PermissionMode mode) {
        when(configService.permissionMode()).thenReturn(mode);

        ExecCommandTool.Result s = single.run(
            Map.of("command", command, "purpose", "排查"), new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        ExecOnMultipleHostsTool.Pre m = multi.preCheck(
            Map.of("hostIds", List.of(1L, 2L), "command", command, "purpose", "排查"),
            new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

        assertEquals(s.isNeedsApproval(), m.isNeedsApproval(),
            "「" + command + "」在 " + mode.wire() + " 下的授权要求不一致");
        assertEquals(s.isHardBlocked(), m.hardBlocked(),
            "「" + command + "」在 " + mode.wire() + " 下的硬拒绝判定不一致");
    }

    /**
     * 只读与硬拒绝：两个工具的判定必须**完全一致**。
     *
     * <p>这两类不涉及"批量禁写"那条刻意差异，所以是纯粹的一致性检查 ——
     * 一旦有人把模式分支写回某个工具里，这里会红。
     */
    @Test
    void parity_holds_forReadOnlyAndHardBlocked() {
        String[] commands = {
            "df -h",                     // 只读
            "kubectl delete pod nginx",  // 硬拒绝（K8S 核心组件写操作）
            "df $(reboot)",              // 硬拒绝（命令替换）
        };
        for (PermissionMode m : PermissionMode.values()) {
            for (String cmd : commands) {
                assertParity(cmd, m);
            }
        }
    }

    /**
     * 写操作：两个工具<b>故意不一致</b> —— 批量一律拒，单机按模式走。
     *
     * <p>该差异是有意为之，不是缺陷：批量一次作用于 N 台机器，风险被放大，
     * 而授权只点击一次（见 {@code ExecOnMultipleHostsTool} 类注释）。
     */
    @Test
    void divergence_isIntentional_forWrites() {
        String[] writes = {"systemctl restart nginx", "rm -rf /var/tmp/x"};
        for (PermissionMode m : PermissionMode.values()) {
            for (String cmd : writes) {
                when(configService.permissionMode()).thenReturn(m);

                ExecOnMultipleHostsTool.Pre batch = multi.preCheck(
                    Map.of("hostIds", List.of(1L, 2L), "command", cmd, "purpose", "排查"),
                    new ToolContext("admin", 1L, null, com.aiops.agent.TaskMode.DEPLOY));

                assertTrue(batch.hardBlocked(),
                    "批量范围在 " + m.wire() + " 下也必须拒绝写操作：「" + cmd + "」");
            }
        }
    }

    /**
     * 结构守卫：两个工具类里**不允许**再出现各自的模式矩阵。
     *
     * <p>用于防止模式矩阵再次分散到各工具类中。
     */
    @Test
    void tools_doNotReintroduceTheirOwnMatrix() throws Exception {
        String base = "src/main/java/com/aiops/agent/tool/";
        for (String cls : new String[] {"ExecCommandTool.java", "ExecOnMultipleHostsTool.java"}) {
            String src = Files.readString(Path.of(base + cls));
            assertFalse(src.contains("case READ_ONLY ->"),
                cls + " 里又出现了自己的模式矩阵，应该调 PermissionMode.decide()");
            assertTrue(src.contains("PermissionMode.decide("),
                cls + " 必须调用 PermissionMode.decide()");
        }
    }
}
