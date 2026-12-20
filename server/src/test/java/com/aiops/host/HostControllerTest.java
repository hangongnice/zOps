package com.aiops.host;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 手动命令执行接口的权限与红线测试。
 *
 * <h3>force 参数的边界</h3>
 * <ol>
 *   <li>force=true 不能绕过<b>硬拒绝</b>。硬拒绝的含义是「任何模式、任何人批准
 *       都不执行」（见 GuardDecision）。</li>
 *   <li>force 仅限「添加这台主机的人」本人使用。管理员账号被禁止访问运维路径
 *       （见 AuthInterceptor），要求管理员等于让这个功能永远不可达。</li>
 * </ol>
 *
 * <p>护栏用真实的 {@link CommandGuard}（判定逻辑是被测对象的一部分），
 * SSH 与审计用 mock —— 测的是"该不该到 SSH 那一步"，不是 SSH 本身。
 */
@ExtendWith(MockitoExtension.class)
class HostControllerTest {

    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock AuditQueryService audit;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.config.SystemConfigService configService;
    @Mock com.aiops.deploy.DeployGrantService deployGrants;
    @Mock com.aiops.host.HostProbeService probeService;

    /**
     * 审计查询用【真实实现】而非 mock —— 本测试要验的正是它的作用域过滤，
     * mock 掉等于把被测对象换成假的。只有仓储是 mock。
     */
    @Mock AuditRepositories.AuditRepo auditRepo;

    private final CommandGuard guard = new CommandGuard();

    private HostController controller;

    private static final Long HOST_ID = 1L;

    @BeforeEach
    void setUp() {
        controller = new HostController(hostService, ssh, guard, audit,
            new com.aiops.audit.AuditQueryService(auditRepo), userRepo, configService, deployGrants,
            probeService);
        // 默认执行模式：只读放行、写操作需 force 确认 —— 与既有用例的预期一致
        lenient().when(configService.permissionMode())
            .thenReturn(com.aiops.config.PermissionMode.DEFAULT);
        // 默认给部署授权：既有用例测的是 force 与模式约束，不是授权门禁；
        // 授权缺失的场景由 normalWrite_withoutDeployGrant_isBlocked 单独覆盖。
        lenient().when(deployGrants.canMakeChanges(any(SysUser.class))).thenReturn(true);
        lenient().when(deployGrants.canMakeChanges(any(SysUser.class), anyLong())).thenReturn(true);
        Host host = new Host();
        host.setId(HOST_ID);
        // exec 归属校验委托给 HostService.assertCanUse（mock 上需要显式 stub）。
        // 规则本身由 HostServiceTest / HostTeamAccessTest 覆盖；本类只验证控制器
        // 在拒绝时不会走到 SSH。默认主机必须指定 owner（bob）。
        host.setCreatedBy("bob");
        lenient().when(hostService.require(HOST_ID)).thenReturn(host);
        lenient().when(hostService.decryptPassword(any(Host.class))).thenReturn("pw");
        // exec 需要做归属校验，先取 operator；两个常用账号给出兜底桩，
        // 各用例中更具体的 when() 会覆盖这里的 lenient 版本。
        lenient().when(userRepo.findByUsername("bob"))
            .thenReturn(Optional.of(user("bob", "USER")));
        lenient().when(userRepo.findByUsername("admin"))
            .thenReturn(Optional.of(user("admin", "ADMIN")));
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    /** exec 归属校验要用 operator 的 username 比对 created_by，二者必须一致地给。 */
    private SysUser user(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setRole(role);
        return u;
    }

    private Host hostOwnedBy(String username) {
        Host host = new Host();
        host.setId(HOST_ID);
        host.setCreatedBy(username);
        return host;
    }

    // ==================== 硬拒绝：连管理员强制也不放行 ====================

    @Test
    void hardBlocked_evenAdminForce_isRefused() {
        // systemctl restart kubelet：写操作 + K8S 核心组件 → 硬拒绝
        lenient().when(userRepo.findByUsername("admin")).thenReturn(
            Optional.of(user("admin", "ADMIN")));
        // 管理员同样只能操作自己的主机
        when(hostService.require(HOST_ID)).thenReturn(hostOwnedBy("admin"));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart kubelet", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("admin"));

        assertTrue(resp.getData().get("blocked").equals(true), "硬拒绝必须 blocked");
        assertEquals(false, resp.getData().get("forceable"), "硬拒绝不可强制执行");
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void hardBlocked_forceIsAlsoRefusedForRegularUser() {
        lenient().when(userRepo.findByUsername("bob")).thenReturn(
            Optional.of(user("bob", "USER")));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart etcd", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertTrue(resp.getData().get("blocked").equals(true));
        assertEquals(false, resp.getData().get("forceable"));
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    // ==================== 普通写命令：可强制，但仅限主机所有者 ====================

    @Test
    void forceCannotBypassReadOnlyPlanMode() {
        // 「只读规划」是用户明确选的「少执行」策略，手工通道同样受约束 ——
        // 否则 force 一勾就把它绕过去了，「六档模式是唯一判定入口」也就成了空话。
        when(configService.permissionMode())
            .thenReturn(com.aiops.config.PermissionMode.PLAN);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertEquals(true, resp.getData().get("blocked"),
            "只读规划模式下即使 force 也不能执行写操作：" + resp.getData());
        assertEquals(false, resp.getData().get("forceable"),
            "模式拦截不是「可强制」类拦截");
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void forceCannotBypassDontAskMode() {
        // 「不打扰」：没有预先放行的命令一律不执行，force 也不例外
        when(configService.permissionMode())
            .thenReturn(com.aiops.config.PermissionMode.DONT_ASK);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertEquals(true, resp.getData().get("blocked"),
            "不打扰模式下即使 force 也不能执行写操作：" + resp.getData());
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void readOnlyStillRunsUnderPlanMode() {
        // 反向约束：只读规划只是「少执行」，不能连查状态都不让
        when(configService.permissionMode())
            .thenReturn(com.aiops.config.PermissionMode.PLAN);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));
        when(ssh.exec(any(Host.class), anyString(), anyString()))
            .thenReturn(new SshExecResult(0, "ok", "", 10, false, null));

        HostController.ExecRequest req = new HostController.ExecRequest("df -h", false);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertEquals(false, resp.getData().get("blocked"),
            "只读命令在只读规划模式下应当放行：" + resp.getData());
        verify(ssh).exec(any(Host.class), anyString(), eq("df -h"));
    }

    @Test
    void normalWrite_withoutForce_isBlockedButForceable() {
        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", false);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertTrue(resp.getData().get("blocked").equals(true));
        assertEquals(true, resp.getData().get("forceable"), "普通写命令管理员可强制执行");
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void normalWrite_withoutDeployGrant_isBlockedAndNotForceable() {
        // force 是「主机主人现场确认」，不是「跳过部署授权」的通道：
        // 没有部署权限的人，勾了强制执行也不能改机器。
        when(deployGrants.canMakeChanges(any(SysUser.class), anyLong())).thenReturn(false);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertTrue(resp.getData().get("blocked").equals(true));
        assertEquals(false, resp.getData().get("forceable"),
            "没有部署权限时不可强制");
        assertTrue(String.valueOf(resp.getData().get("reason")).contains("查看权限"),
            "提示必须说明缺少当前资产的写权限：" + resp.getData());
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void normalWrite_forceByHostOwner_executes() {
        // 强制执行由「添加这台主机的人」本人在页面上确认 —— 管理员账号被禁止访问
        // 运维路径（见 AuthInterceptor），所以这里必须由主机所有者自己完成。
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));
        when(ssh.exec(any(Host.class), anyString(), anyString()))
            .thenReturn(new SshExecResult(0, "ok", "", 100, false, null));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertEquals(false, resp.getData().get("blocked"));
        assertEquals(true, resp.getData().get("forced"), "主机主人确认后应标记为强制执行");
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> HOST_ID.equals(h.getId())), eq("bob"), eq("systemctl restart nginx"), eq("MANUAL"),
            eq(true), org.mockito.ArgumentMatchers.contains("用户确认执行"), eq(0), eq("ok"), eq(""), eq(100L));
        verify(ssh).exec(any(Host.class), anyString(), eq("systemctl restart nginx"));
    }

    @Test
    void normalWrite_forceByNonOwner_isForbidden() {
        // 归属校验在护栏判定之前：不是自己添加的主机，force 也过不去。
        when(hostService.require(HOST_ID)).thenReturn(hostOwnedBy("alice"));
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(any(Host.class), eq("bob"));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        BizException e = assertThrows(BizException.class,
            () -> controller.exec(HOST_ID, req, reqAs("bob")));
        assertEquals(403, e.getCode());
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void normalWrite_forceByAdmin_executes() {
        when(userRepo.findByUsername("admin")).thenReturn(Optional.of(user("admin", "ADMIN")));
        when(hostService.require(HOST_ID)).thenReturn(hostOwnedBy("admin"));
        when(ssh.exec(any(Host.class), anyString(), anyString()))
            .thenReturn(new SshExecResult(0, "ok", "", 100, false, null));

        HostController.ExecRequest req = new HostController.ExecRequest(
            "systemctl restart nginx", true);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("admin"));

        assertEquals(false, resp.getData().get("blocked"));
        assertEquals(true, resp.getData().get("forced"), "应标记为强制执行");
        verify(ssh).exec(any(Host.class), anyString(), eq("systemctl restart nginx"));
    }

    // ==================== 只读命令：不受影响 ====================

    @Test
    void readOnly_stillExecutesDirectly() {
        when(ssh.exec(any(Host.class), anyString(), anyString()))
            .thenReturn(new SshExecResult(0, "Filesystem...", "", 50, false, null));

        HostController.ExecRequest req = new HostController.ExecRequest("df -h", false);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));

        assertEquals(false, resp.getData().get("blocked"));
        assertFalse(resp.getData().get("forced").equals(true));
        verify(ssh).exec(any(Host.class), anyString(), eq("df -h"));
    }

    // ============ exec 归属校验 ============

    /** exec 与改/删共用同一道归属校验：A 不能对 B 添加的主机执行命令。 */
    @Test
    void exec_onHostOwnedByOtherUser_isForbidden() {
        Host host = new Host();
        host.setCreatedBy("alice");
        when(hostService.require(HOST_ID)).thenReturn(host);
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(any(Host.class), eq("bob"));

        HostController.ExecRequest req = new HostController.ExecRequest("df -h", false);

        BizException e = assertThrows(BizException.class,
            () -> controller.exec(HOST_ID, req, reqAs("bob")));
        assertEquals(403, e.getCode());
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    @Test
    void exec_onOwnHost_byRegularUser_succeeds() {
        Host host = new Host();
        host.setCreatedBy("bob");
        when(hostService.require(HOST_ID)).thenReturn(host);
        when(ssh.exec(any(Host.class), anyString(), anyString()))
            .thenReturn(new SshExecResult(0, "ok", "", 50, false, null));

        HostController.ExecRequest req = new HostController.ExecRequest("df -h", false);

        ApiResponse<Map<String, Object>> resp =
            controller.exec(HOST_ID, req, reqAs("bob"));
        assertEquals(false, resp.getData().get("blocked"));
        verify(ssh).exec(any(Host.class), anyString(), eq("df -h"));
    }

    @Test
    void exec_onHostOwnedByOther_adminIsForbidden() {
        Host host = new Host();
        host.setCreatedBy("alice");
        when(hostService.require(HOST_ID)).thenReturn(host);
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanUse(any(Host.class), eq("admin"));

        HostController.ExecRequest req = new HostController.ExecRequest("df -h", false);

        BizException e = assertThrows(BizException.class,
            () -> controller.exec(HOST_ID, req, reqAs("admin")));
        assertEquals(403, e.getCode());
        verify(ssh, never()).exec(any(Host.class), anyString(), anyString());
    }

    // ============ 审计出口的越权防护 ============

    /**
     * {@code GET /api/hosts/{id}/audits} 必须经过 operator 作用域过滤：
     * 若直接按 hostId 查询，任意登录用户改个 hostId 就能读到他人在该主机上
     * 执行过的命令原文（含 stdout/stderr）。
     *
     * <p>断言方式：实际执行传给仓储的 Specification（针对 mock 的 CriteriaBuilder），
     * 验证过滤条件本身向数据库索要了 operator，而不只是验证调用了某个方法。
     */
    @Test
    void hostAudits_asNormalUser_isScopedToSelf() {
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user("bob", "USER")));
        when(auditRepo.findAll(any(org.springframework.data.jpa.domain.Specification.class),
            any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(org.springframework.data.domain.Page.empty());

        controller.audits(HOST_ID, 0, 20, reqAs("bob"));

        assertScopedTo("bob", true);
    }

    @Test
    void hostAudits_asAdmin_isNotScoped() {
        when(userRepo.findByUsername("admin")).thenReturn(Optional.of(user("admin", "ADMIN")));
        when(auditRepo.findAll(any(org.springframework.data.jpa.domain.Specification.class),
            any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(org.springframework.data.domain.Page.empty());

        controller.audits(HOST_ID, 0, 20, reqAs("admin"));

        assertScopedTo("admin", false);
    }

    /**
     * 抓取传给仓储的 Specification，对着 mock 的 CriteriaBuilder 执行一遍，
     * 验证它是否施加了 {@code operator = username} 过滤。
     *
     * @param username  当前登录用户
     * @param expectScope 期望是否被限定到该用户
     */
    @SuppressWarnings("unchecked")
    private void assertScopedTo(String username, boolean expectScope) {
        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification> cap =
            org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);
        verify(auditRepo).findAll(cap.capture(),
            any(org.springframework.data.domain.Pageable.class));

        jakarta.persistence.criteria.CriteriaBuilder cb =
            mock(jakarta.persistence.criteria.CriteriaBuilder.class);
        jakarta.persistence.criteria.Root root =
            mock(jakarta.persistence.criteria.Root.class);
        jakarta.persistence.criteria.Path operatorPath =
            mock(jakarta.persistence.criteria.Path.class);
        jakarta.persistence.criteria.Predicate pred =
            mock(jakarta.persistence.criteria.Predicate.class);

        // lenient + 宽泛匹配：withFilters 还会取 hostId 等其它字段，
        // 严格模式下未预料的调用会直接报错，与本次验证目标无关。
        lenient().when(root.get(anyString())).thenReturn(operatorPath);
        lenient().when(cb.equal(any(), any())).thenReturn(pred);
        lenient().when(cb.conjunction()).thenReturn(pred);

        cap.getValue().toPredicate(root, mock(jakarta.persistence.criteria.CriteriaQuery.class), cb);

        if (expectScope) {
            verify(cb, org.mockito.Mockito.atLeastOnce()).equal(operatorPath, username);
        } else {
            // 管理员：不应出现任何"等于某个 operator 值"的谓词
            verify(cb, never()).equal(any(), eq(username));
        }
    }

    @Test
    void reject_checksHostOwnership() {
        HostController.RejectRequest body = new HostController.RejectRequest("df -h", "不批");
        controller.reject(HOST_ID, body, reqAs("bob"));

        // 与 exec 同一把尺子：拒绝记录也带主机归属校验，
        // 否则任何登录用户都能在别人的主机审计里写条目。
        verify(hostService).assertCanUse(any(Host.class), eq("bob"));
    }
}
