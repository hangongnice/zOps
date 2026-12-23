package com.aiops.inspect;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.common.BizException;
import com.aiops.notice.NoticeService;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InspectionServiceTest {

    private static final long POLICY_ID = 42L;

    @Test
    void parseHostIds_handlesSpacesAndEmpty() {
        assertEquals(List.of(1L, 2L, 3L), InspectionService.parseHostIds(" 1, 2 ,3 "));
        assertEquals(List.of(), InspectionService.parseHostIds(""));
        assertEquals(List.of(), InspectionService.parseHostIds(null));
    }

    @Test
    void parseHostIds_ignoresGarbage() {
        assertEquals(List.of(5L), InspectionService.parseHostIds("5,abc,,"));
    }

    @Test
    void joinHostIds_roundTrip() {
        assertEquals("1,2,3", InspectionService.joinHostIds(List.of(1L, 2L, 3L)));
    }

    @Test
    void validate_rejectsEmptyFocus() {
        InspectionService svc = new InspectionService(null, null);
        InspectionPolicy p = new InspectionPolicy();
        p.setName("每日巡检");
        p.setHostIds("1");
        p.setFocus("   ");
        p.setCronExpr("0 9 * * *");
        assertThrows(RuntimeException.class, () -> svc.validate(p));
    }

    @Test
    void adminCannotRunPolicyOwnedBySomeoneElse() {
        InspectRepositories.InspectionPolicyRepo repo = mock(InspectRepositories.InspectionPolicyRepo.class);
        InspectRepositories.InspectionRunRepo runRepo = mock(InspectRepositories.InspectionRunRepo.class);
        InspectionEngine engine = spy(new InspectionEngine(runRepo,
            mock(DutyDiagnosisService.class), mock(NoticeService.class)));
        var queued = new ArrayList<Runnable>();
        when(repo.findById(POLICY_ID)).thenReturn(Optional.of(policyOwnedBy("alice")));
        InspectionController controller = newController(repo, engine, queued);

        BizException e = assertThrows(BizException.class,
            () -> controller.runNow(POLICY_ID, requestAs("admin")));

        assertEquals(403, e.getCode());
        verifyNoInteractions(engine);
        verifyNoInteractions(runRepo);
        assertTrue(queued.isEmpty());
    }

    @Test
    void runNowRejectsMissingPolicy() {
        InspectRepositories.InspectionPolicyRepo repo = mock(InspectRepositories.InspectionPolicyRepo.class);
        InspectionEngine engine = mock(InspectionEngine.class);
        var queued = new ArrayList<Runnable>();
        when(repo.findById(POLICY_ID)).thenReturn(Optional.empty());
        InspectionController controller = newController(repo, engine, queued);

        BizException e = assertThrows(BizException.class,
            () -> controller.runNow(POLICY_ID, requestAs("alice")));

        assertEquals(404, e.getCode());
        verifyNoInteractions(engine);
        assertTrue(queued.isEmpty());
    }

    @Test
    void ownerCanRunOwnPolicy() {
        InspectRepositories.InspectionPolicyRepo repo = mock(InspectRepositories.InspectionPolicyRepo.class);
        InspectionEngine engine = mock(InspectionEngine.class);
        var queued = new ArrayList<Runnable>();
        InspectionPolicy policy = policyOwnedBy("alice");
        policy.setHostIds("1,2");
        when(engine.lastRunId(POLICY_ID)).thenReturn(123L);
        when(repo.findById(POLICY_ID)).thenReturn(Optional.of(policy));
        when(engine.reserve(POLICY_ID)).thenReturn(true);
        InspectionController controller = newController(repo, engine, queued);

        var response = controller.runNow(POLICY_ID, requestAs("alice"));

        assertEquals(Boolean.TRUE, response.getData().get("ok"));
        assertEquals(123L, response.getData().get("afterRunId"));
        assertEquals(List.of(1L, 2L), response.getData().get("hostIds"));
        verify(engine).reserve(POLICY_ID);
        assertEquals(1, queued.size());
        queued.removeFirst().run();
        verify(engine).runReservedPolicy(policy);
    }

    @Test
    void adminAsOwnerCanRunOwnPolicy() {
        // 拒绝条件是归属而不是管理员身份，管理员跑自己的策略应当放行
        InspectRepositories.InspectionPolicyRepo repo = mock(InspectRepositories.InspectionPolicyRepo.class);
        InspectionEngine engine = mock(InspectionEngine.class);
        var queued = new ArrayList<Runnable>();
        when(repo.findById(POLICY_ID)).thenReturn(Optional.of(policyOwnedBy("admin")));
        when(engine.reserve(POLICY_ID)).thenReturn(true);
        InspectionController controller = newController(repo, engine, queued);

        controller.runNow(POLICY_ID, requestAs("admin"));

        verify(engine).reserve(POLICY_ID);
    }

    private static InspectionPolicy policyOwnedBy(String owner) {
        InspectionPolicy p = new InspectionPolicy();
        p.setId(POLICY_ID);
        p.setCreatedBy(owner);
        return p;
    }

    private static MockHttpServletRequest requestAs(String username) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return request;
    }

    private static InspectionController newController(InspectRepositories.InspectionPolicyRepo repo,
                                                      InspectionEngine engine,
                                                      List<Runnable> queued) {
        // 两参构造器：执行引擎只由控制器持有，服务层不注入
        return new InspectionController(new InspectionService(repo, null), engine,
            mock(UserRepositories.UserRepo.class), queued::add);
    }
}
