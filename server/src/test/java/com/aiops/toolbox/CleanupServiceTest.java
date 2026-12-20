package com.aiops.toolbox;

import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 清理仍只开放原有的两种动作，统一过写权限和审计。 */
class CleanupServiceTest {
    private final ManagedExecutor managed = mock(ManagedExecutor.class);
    private final CleanupService service = new CleanupService(null, null, null, null, managed);

    @Test
    void onlyJournalAndAptCanBeCleaned() {
        for (String target : new String[]{"tmp", "log", "docker", "apt;id"}) {
            assertThrows(BizException.class, () -> service.clean(1L, target, "owner"));
        }
        verifyNoInteractions(managed);
        service.clean(1L, "journal", "owner");
        verify(managed).write(1L, "owner", "磁盘清理 journal", CommandAudit.SOURCE_TOOLBOX,
            "journalctl --vacuum-time=7d 2>&1", 60);
        service.clean(1L, "apt", "owner");
        verify(managed).write(eq(1L), eq("owner"), eq("磁盘清理 apt"), eq(CommandAudit.SOURCE_TOOLBOX),
            startsWith("apt-get clean"), eq(60));
    }
}
