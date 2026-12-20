package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.k8s.KubeEvidenceService;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KubeMaterialSessionsTest {
    private final KubeEvidenceService cases = mock(KubeEvidenceService.class);
    private final SessionEventService events = mock(SessionEventService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final KubeMaterialSessions material = new KubeMaterialSessions(cases, events, users, new ObjectMapper());
    private final SysUser owner = new SysUser();
    private final KubeEvidenceService.Entry state = new KubeEvidenceService.Entry(13L,"pod","app","pod-uid","app · Pod 状态",Instant.EPOCH,"Pending");
    private final KubeEvidenceService.Entry log = new KubeEvidenceService.Entry(19L,"log","app","pod-uid","app · 第 1 行",Instant.EPOCH,"worker failed");

    private KubeEvidenceService.CaseView incident(List<KubeEvidenceService.Entry> entries) {
        return new KubeEvidenceService.CaseView(3L, 8L,"ops","app","deployments","app-uid",Instant.EPOCH,7L,entries);
    }

    @Test void modelUsesCurrentAuthorizedEvidenceAndRevocationBlocksHistoryAndFurtherTurns() {
        var initial = incident(List.of(state,log));
        when(events.materialSource(7L)).thenReturn(KubeMaterialSessions.source(initial));
        when(users.findByUsername("owner")).thenReturn(Optional.of(owner));
        when(cases.forDiagnosis(8L,3L,owner)).thenReturn(initial);
        String data = material.modelEvidence(7L,"owner");
        assertTrue(data.contains("worker failed"));
        assertTrue(data.contains("Pod 状态"));
        verify(events).capture(7L,new AgentEvent.KubeEvidenceScope(List.of(13L,19L)));
        when(events.kubeEvidenceScope(7L)).thenReturn(List.of(13L,19L));
        when(cases.forDiagnosis(8L,3L,owner)).thenReturn(incident(List.of(state)));
        when(cases.access(8L,3L,owner)).thenReturn(new KubeEvidenceService.CaseAccess("ops","app","app-uid",7L,List.of(13L)));
        assertFalse(material.canRead(7L,"owner"));
        assertThrows(BizException.class, () -> material.modelEvidence(7L,"owner"));
        var other = new SysUser();
        when(users.findByUsername("other")).thenReturn(Optional.of(other));
        when(cases.access(8L,3L,other)).thenThrow(new BizException(404,"不可见"));
        assertFalse(material.canRead(7L,"other"));
    }

    @Test void aDisabledAccountCannotContinueToReceiveCaseEvents() {
        when(events.materialSource(7L)).thenReturn(KubeMaterialSessions.source(incident(List.of(state))));
        owner.setStatus(0);
        when(users.findByUsername("owner")).thenReturn(Optional.of(owner));
        assertEquals(401, assertThrows(BizException.class, () -> material.requireVisible(7L, "owner")).getCode());
        verifyNoInteractions(cases);
    }

    @Test void mismatchedObjectIdentityCannotAttachToTheCase() {
        var source = new AgentEvent.MaterialSource("k8s",null,null,null,null,null,8L,3L,"ops","app","recreated-uid");
        when(cases.forDiagnosis(8L,3L,owner)).thenReturn(incident(List.of(state)));
        assertThrows(BizException.class, () -> material.resolve(source,owner));
    }
}
