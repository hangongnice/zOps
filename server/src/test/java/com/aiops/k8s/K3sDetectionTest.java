package com.aiops.k8s;

import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class K3sDetectionTest {
    @Test void detectsWithoutWritePermissionOrManagedSwitchAndNeverTreatsFailureAsClean() {
        var managed = mock(ManagedExecutor.class);
        var host = new Host(); host.setId(7L); host.setHostKeyFp("confirmed");
        when(managed.require(7L, "viewer")).thenReturn(host);
        var detection = new K3sDetection(managed);
        for (String state : new String[]{"NOT_INSTALLED", "K3S_SERVER", "K3S_AGENT", "OTHER_KUBERNETES", "UNCERTAIN", "FORBIDDEN"}) {
            when(managed.read(eq(host), eq("viewer"), anyString(), anyString(), anyString())).thenReturn(state);
            assertThat(detection.detect(7L, "viewer").state()).isEqualTo(state);
        }
        for (String output : new String[]{"", "connection refused", "NOT_INSTALLED\nerror"}) {
            when(managed.read(eq(host), eq("viewer"), anyString(), anyString(), anyString())).thenReturn(output);
            assertThat(detection.detect(7L, "viewer").state()).isEqualTo("OFFLINE");
        }
        verify(managed, never()).assertManageable(anyLong(), anyString());
        verify(managed, never()).assertWritable(anyLong(), anyString());
    }

    @Test void unconfirmedHostNeverRunsCommands() {
        var managed = mock(ManagedExecutor.class);
        when(managed.require(7L, "viewer")).thenReturn(new Host());
        assertThat(new K3sDetection(managed).detect(7L, "viewer").state()).isEqualTo("UNCONFIRMED");
        verify(managed, never()).read(any(), anyString(), anyString(), anyString(), anyString());
    }
}
