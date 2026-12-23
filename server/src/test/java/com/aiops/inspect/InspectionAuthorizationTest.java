package com.aiops.inspect;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InspectionAuthorizationTest {
    @Test void revokedHostIsSkippedBeforeDiagnosisWhileOtherHostRuns() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var duty = mock(DutyDiagnosisService.class);
        var notices = mock(NoticeService.class);
        var hosts = mock(HostService.class);
        var users = mock(UserRepositories.UserRepo.class);
        var alice = new SysUser(); alice.setId(3L); alice.setUsername("alice");
        when(users.findByUsername("alice")).thenReturn(Optional.of(alice));
        var denied = new Host(); denied.setId(7L);
        var allowed = new Host(); allowed.setId(8L); allowed.setName("allowed"); allowed.setHostKeyFp("fixture");
        when(hosts.find(9L)).thenReturn(Optional.of(new Host()));
        when(hosts.find(7L)).thenReturn(Optional.of(denied)); when(hosts.find(8L)).thenReturn(Optional.of(allowed));
        doThrow(new BizException(403, "no access")).when(hosts).assertCanUse(denied, "alice");
        when(duty.run(eq("alice"), eq(8L), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(9L, "none", "ok", "ok", true));
        var engine = new InspectionEngine(runs, duty, notices);
        engine.setUserRepo(users); engine.setHostService(hosts);
        var policy = new InspectionPolicy(); policy.setId(1L); policy.setName("test");
        policy.setCreatedBy("alice"); policy.setHostIds("7,9,8");
        engine.runPolicy(policy);
        verify(duty, never()).run(eq("alice"), eq(7L), anyString(), anyString());
        verify(duty, never()).run(eq("alice"), eq(9L), anyString(), anyString());
        verify(runs).save(argThat(run -> Long.valueOf(9L).equals(run.getHostId())
            && InspectionRun.STATUS_FAILED.equals(run.getStatus()) && run.getSummary().contains("指纹")));
        verify(duty).run(eq("alice"), eq(8L), anyString(), anyString());
        verify(runs).save(argThat(run -> Long.valueOf(7L).equals(run.getHostId())
            && InspectionRun.STATUS_FAILED.equals(run.getStatus()) && run.getSummary().contains("已跳过")));
        verify(notices, never()).pushText(any(), any(), any(), any());
    }
    @Test void revocationDuringDiagnosisSuppressesResultNotification() {
        var runs = mock(InspectRepositories.InspectionRunRepo.class);
        var duty = mock(DutyDiagnosisService.class); var notices = mock(NoticeService.class);
        var hosts = mock(HostService.class); var users = mock(UserRepositories.UserRepo.class);
        var alice = new SysUser(); alice.setId(3L); alice.setUsername("alice");
        when(users.findByUsername("alice")).thenReturn(Optional.of(alice));
        var host = new Host(); host.setId(7L); host.setName("sensitive"); host.setHostKeyFp("fixture");
        when(hosts.find(7L)).thenReturn(Optional.of(host));
        when(duty.run(anyString(), anyLong(), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(9L, "high", "secret", "secret", true));
        doThrow(new BizException(403, "removed")).when(hosts).assertCanView(host, "alice");
        var engine = new InspectionEngine(runs, duty, notices); engine.setUserRepo(users); engine.setHostService(hosts);
        var policy = new InspectionPolicy(); policy.setId(1L); policy.setName("test");
        policy.setCreatedBy("alice"); policy.setHostIds("7");
        engine.runPolicy(policy);
        verify(duty).run(eq("alice"), eq(7L), anyString(), anyString());
        verify(notices, never()).pushText(any(), any(), any(), any());
    }
}
