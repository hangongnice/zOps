package com.aiops.deploy;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeployGrantControllerTest {

    private final DeployGrantService grants = mock(DeployGrantService.class);
    private final UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
    private final AuditQueryService audit = mock(AuditQueryService.class);

    private DeployGrantController controller() {
        return new DeployGrantController(grants, userRepo, audit,
            mock(com.aiops.notice.NoticeService.class));
    }

    private HttpServletRequest request(String username) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn(username);
        return req;
    }

    private SysUser user(long id, String name, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(role);
        when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void statusReportsGrantAndPending() {
        user(7L, "alice", SysUser.ROLE_USER);
        when(grants.hasValidGrant(7L)).thenReturn(true);
        when(grants.mine(7L)).thenReturn(List.of());

        var resp = controller().status(request("alice"));
        assertEquals(true, resp.getData().get("hasGrant"));
        assertEquals(false, resp.getData().get("pending"));
    }

    @Test
    void regularUserCannotListPending() {
        user(7L, "alice", SysUser.ROLE_USER);
        HttpServletRequest req = request("alice");
        assertThrows(BizException.class, () -> controller().adminList("PENDING", req));
    }

    @Test
    void regularUserCannotApprove() {
        user(7L, "alice", SysUser.ROLE_USER);
        HttpServletRequest req = request("alice");
        assertThrows(BizException.class, () -> controller().approve(1L, null, req));
    }

    /** 平台级部署审批已取消：申请入口返回 410，且不得产生任何写记录。 */
    @Test
    void requestIsGoneAndWritesNothing() {
        user(7L, "alice", SysUser.ROLE_USER);

        DeployGrantController.RequestBodyPayload payload = new DeployGrantController.RequestBodyPayload();
        payload.setPurpose("装 MySQL");

        BizException e = assertThrows(BizException.class,
            () -> controller().request(payload, request("alice")));
        assertEquals(410, e.getCode());
        org.mockito.Mockito.verify(grants, org.mockito.Mockito.never())
            .request(any(), any(), any(), any(), any(), any());
    }

    @Test
    void unauthenticatedRequestIsRejected() {
        when(userRepo.findByUsername("ghost")).thenReturn(Optional.empty());
        HttpServletRequest req = request("ghost");
        assertThrows(BizException.class, () -> controller().status(req));
    }

    @Test
    void adminCanListPending() {
        user(1L, "admin", SysUser.ROLE_ADMIN);
        when(grants.listByStatus("PENDING")).thenReturn(List.of());
        var resp = controller().adminList("PENDING", request("admin"));
        assertTrue(resp.getData().isEmpty());
    }

    /** 批准入口已停用：不能再发放新的全局/永久部署授权。 */
    @Test
    void approveIsGoneAndGrantsNothing() {
        user(1L, "admin", SysUser.ROLE_ADMIN);

        DeployGrantController.ApprovePayload payload = new DeployGrantController.ApprovePayload();
        payload.setHours(2);

        BizException e = assertThrows(BizException.class,
            () -> controller().approve(1L, payload, request("admin")));
        assertEquals(410, e.getCode());
        org.mockito.Mockito.verify(grants, org.mockito.Mockito.never())
            .approve(any(), any(), any());
    }

    /** 直接授予永久权限同样停用。 */
    @Test
    void directPermanentGrantIsGone() {
        user(1L, "admin", SysUser.ROLE_ADMIN);

        DeployGrantController.ApprovePayload payload = new DeployGrantController.ApprovePayload();
        payload.setHours(0);

        BizException e = assertThrows(BizException.class,
            () -> controller().grantDirectly(7L, payload, request("admin")));
        assertEquals(410, e.getCode());
        org.mockito.Mockito.verify(grants, org.mockito.Mockito.never())
            .grantDirectly(any(), any(), any(), any());
    }

    @Test
    void directGrantRejectsUnknownUser() {
        user(1L, "admin", SysUser.ROLE_ADMIN);
        when(userRepo.findById(99L)).thenReturn(Optional.empty());
        HttpServletRequest req = request("admin");
        assertThrows(BizException.class, () -> controller().grantDirectly(99L, null, req));
    }

    @Test
    void mineIsOwnerScoped() {
        user(7L, "alice", SysUser.ROLE_USER);
        when(grants.mine(7L)).thenReturn(List.of());
        assertFalse(controller().mine(request("alice")).getData().iterator().hasNext());
    }

    @Test
    void adminAlwaysHasDeployGrant() {
        user(1L, "admin", SysUser.ROLE_ADMIN);
        when(grants.mine(1L)).thenReturn(List.of());
        var resp = controller().status(request("admin"));
        assertEquals(true, resp.getData().get("hasGrant"),
            "管理员不需要申请部署权限");
    }
}
