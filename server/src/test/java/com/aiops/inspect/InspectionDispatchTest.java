package com.aiops.inspect;

import com.aiops.host.HostService;
import com.aiops.repo.InspectRepositories;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class InspectionDispatchTest {
    @Test void queuedPolicyIsRecheckedAndOnlyRuntimeFieldIsUpdated() {
        var repo = mock(InspectRepositories.InspectionPolicyRepo.class);
        var engine = mock(InspectionEngine.class);
        var service = new InspectionService(repo, mock(HostService.class), engine);
        var queued = new ArrayList<Runnable>(); service.setScheduledExecutor(queued::add);
        var p = new InspectionPolicy(); p.setId(1L); p.setEnabled(1);
        p.setCronExpr("0 * * * * *"); p.setLastRunAt(Instant.now().minusSeconds(120));
        when(repo.findByEnabled(1)).thenReturn(List.of(p));
        when(repo.findById(1L)).thenReturn(Optional.of(p));
        when(engine.reserve(1L)).thenReturn(true);
        service.tick(); assertEquals(1, queued.size());
        verify(engine, never()).runWhileReserved(any());
        p.setEnabled(0); queued.removeFirst().run();
        verify(engine, never()).runWhileReserved(any()); verify(engine).release(1L);
        p.setEnabled(1); service.tick(); queued.removeFirst().run();
        verify(engine).runWhileReserved(p); verify(repo).updateLastRun(eq(1L), any());
        verify(repo, never()).save(any());
    }
}
