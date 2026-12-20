package com.aiops.batch;

import com.aiops.repo.TaskRepositories;
import com.aiops.audit.AuditQueryService;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.domain.Example;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 启动对账：进程崩溃后遗留的 RUNNING 批量任务必须被收尾。
 *
 * <p>批量任务一落库就是 RUNNING，只有 {@code run()} 跑完才会改成 SUCCESS / FAILED。
 * 进程被 kill -9 / 断电时这两步都执行不到，库里那条 RUNNING 永远没人改 ——
 * 界面上这些批次就永远显示「运行中」。所以启动时要按「上次进程留下的」把它们收尾。
 *
 * <p>收尾的两条底线：
 * <blockquote>
 *   ① 只动上次进程留下的 —— 本进程正在跑的批次创建时间更晚，不能被误伤；
 *   ② 只写数据库 —— 收尾过程不许调模型 / SSH / 邮件，那些是长耗时外部调用。
 * </blockquote>
 */
@ExtendWith(MockitoExtension.class)
class BatchEngineStartupReconcileTest {

    @Mock TaskRepositories.BatchTaskRepo taskRepo;
    @Mock TaskRepositories.BatchHostResultRepo resultRepo;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock TaskExecutor hostExecutor;

    private final CommandGuard guard = new CommandGuard();
    private BatchEngine engine;

    @BeforeEach
    void setUp() {
        engine = new BatchEngine(taskRepo, resultRepo, hostService, ssh, guard,
            audit, hostExecutor);
    }

    /** 造一条指定状态 / 创建时间的批次（createdAt 只在 @PrePersist 时赋值，测试里直接塞）。 */
    private BatchTask task(long id, String status, Instant createdAt) {
        BatchTask t = new BatchTask();
        t.setId(id);
        t.setQuestion("检查磁盘");
        t.setCommand("df -h");
        t.setMode(BatchTask.MODE_AI);
        t.setHostCount(1);
        t.setStatus(status);
        t.setCreatedBy("admin");
        ReflectionTestUtils.setField(t, "createdAt", createdAt);
        return t;
    }

    @Test
    void staleRunningTask_fromPreviousProcess_isFinalized() {
        BatchTask stale = task(1L, BatchTask.STATUS_RUNNING,
            Instant.now().minusSeconds(3600));
        when(taskRepo.findAll(any(Example.class))).thenReturn(List.of(stale));

        engine.reconcileStaleRunningTasks();

        assertEquals(BatchTask.STATUS_UNKNOWN, stale.getStatus());
        assertNotNull(stale.getErrorMessage());
        assertNotNull(stale.getFinishedAt());
        verify(taskRepo).save(stale);
    }

    @Test
    void taskCreatedByThisProcess_isLeftAlone() {
        BatchTask fresh = task(2L, BatchTask.STATUS_RUNNING, Instant.now());
        when(taskRepo.findAll(any(Example.class))).thenReturn(List.of(fresh));

        engine.reconcileStaleRunningTasks();

        assertEquals(BatchTask.STATUS_RUNNING, fresh.getStatus());
        assertNull(fresh.getFinishedAt());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void alreadyFinishedTask_isNotTouched() {
        BatchTask done = task(3L, BatchTask.STATUS_SUCCESS, Instant.now().minusSeconds(3600));
        when(taskRepo.findAll(any(Example.class))).thenReturn(List.of(done));

        engine.reconcileStaleRunningTasks();

        assertEquals(BatchTask.STATUS_SUCCESS, done.getStatus());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void reconcileIsIdempotent() {
        BatchTask stale = task(4L, BatchTask.STATUS_RUNNING,
            Instant.now().minusSeconds(3600));
        when(taskRepo.findAll(any(Example.class))).thenReturn(List.of(stale));

        engine.reconcileStaleRunningTasks();
        engine.reconcileStaleRunningTasks();

        // 第二次已经没得收了：状态已改成 FAILED，findAll 只捞 RUNNING
        assertEquals(BatchTask.STATUS_UNKNOWN, stale.getStatus());
        verify(taskRepo).save(stale);
    }

    @Test
    void reconcileDoesNotCallExternalServices() {
        BatchTask stale = task(5L, BatchTask.STATUS_RUNNING,
            Instant.now().minusSeconds(3600));
        when(taskRepo.findAll(any(Example.class))).thenReturn(List.of(stale));

        engine.reconcileStaleRunningTasks();

        verify(ssh, never()).exec(any(), any(), any());
        verify(audit, never()).recordForHost(any(), any(), any(), any(), any(Boolean.class),
            any(), any(), any(), any(), any(Integer.class));
    }
}
