package com.aiops.batch;

import com.aiops.repo.TaskRepositories;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 批量引擎的授权闸测试。
 *
 * <p>这一层是<b>命令真正下发到 SSH 之前最后一道关口</b>，其不变式为：
 * <blockquote>
 *   没有授权标记（writeAuthorized=false）的写操作，<b>绝不下发</b>。
 * </blockquote>
 * 上游（工具 + 审批）负责判断"该不该批"，引擎只负责"没批就发不出去" ——
 * 这样即便将来有人绕过工具直接调引擎，也发不出未经授权的写命令。
 *
 * <p>顺带钉住：硬拒绝那两类（命令替换、K8S 核心组件写操作）<b>连授权都救不了</b>。
 */
@ExtendWith(MockitoExtension.class)
class BatchEngineTest {

    @Mock TaskRepositories.BatchTaskRepo taskRepo;
    @Mock TaskRepositories.BatchHostResultRepo resultRepo;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock TaskExecutor hostExecutor;

    /** 用真实的护栏 —— 这个测试的意义就在于它和护栏的配合 */
    private final CommandGuard guard = new CommandGuard();
    private BatchEngine engine;

    private static final List<Long> HOSTS = List.of(1L, 2L, 3L);

    @BeforeEach
    void setUp() {
        engine = new BatchEngine(taskRepo, resultRepo, hostService, ssh, guard,
            audit, hostExecutor);
        lenient().when(taskRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private BatchTask create(String command, boolean writeAuthorized) {
        return engine.createTask(HOSTS, "目的", command, BatchTask.MODE_AI, "admin",
            writeAuthorized);
    }

    // ==================== 只读：不需要授权 ====================

    @Test
    void readOnlyCommand_needsNoAuthorization() {
        BatchTask t = create("df -h", false);

        assertNotNull(t);
        assertEquals(3, t.getHostCount());
    }

    // ==================== 写操作：没授权就发不出去 ====================

    @Test
    void writeCommand_withoutAuthorization_isRejected() {
        BizException e = assertThrows(BizException.class,
            () -> create("systemctl restart nginx", false));

        assertEquals(403, e.getCode());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void writeCommand_withAuthorization_isAccepted() {
        BatchTask t = create("systemctl restart nginx", true);

        assertNotNull(t);
        assertEquals("systemctl restart nginx", t.getCommand());
    }

    // ==================== 硬拒绝：授权也救不了 ====================

    @Test
    void hardBlockedCommand_rejectedEvenWithAuthorization() {
        // 碰 K8S 集群控制入口的写操作 —— 授权了也不能在 N 台机器上删 pod
        BizException e = assertThrows(BizException.class,
            () -> create("kubectl delete pod nginx", true));

        assertEquals(403, e.getCode());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void commandSubstitution_rejectedEvenWithAuthorization() {
        // $(...) 里的内容静态判定不了 —— 更不可能给授权
        BizException e = assertThrows(BizException.class,
            () -> create("df $(reboot)", true));

        assertEquals(403, e.getCode());
    }
}
