package com.aiops.ops.terminal;

import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TerminalHandshakeInterceptorTest {

    @Test
    void rejectsMissingTicket() throws Exception {
        AuthInterceptor auth = mock(AuthInterceptor.class);
        when(auth.redeem(org.mockito.ArgumentMatchers.isNull(), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL))).thenReturn(null);
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        TerminalHandshakeInterceptor i =
            new TerminalHandshakeInterceptor(auth, mock(HostService.class),
                mock(UserRepositories.UserRepo.class), grants(false), mock(com.aiops.config.SystemConfigService.class));

        boolean ok = i.beforeHandshake(request("ws://localhost/ws/terminal"), response,
            mock(WebSocketHandler.class), new HashMap<>());

        assertFalse(ok);
        verify(response).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void acceptsValidTicketAndChecksHostOwnership() throws Exception {
        AuthInterceptor auth = mock(AuthInterceptor.class);
        var login = new AuthInterceptor.LoginSession("fingerprint", Long.MAX_VALUE, 7);
        when(auth.redeem(eq("tk"), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL)))
            .thenReturn(new AuthInterceptor.TicketEntry("alice", 1L, Long.MAX_VALUE, AuthInterceptor.TicketPurpose.SSH_TERMINAL, login));

        Host host = new Host();
        host.setId(1L);
        host.setName("web-01");
        host.setCreatedBy("alice");

        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);

        TerminalHandshakeInterceptor i =
            new TerminalHandshakeInterceptor(auth, hostService,
                repoWith(user("alice", SysUser.ROLE_USER)), grants(true), mock(com.aiops.config.SystemConfigService.class));
        Map<String, Object> attrs = new HashMap<>();

        boolean ok = i.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk"),
            mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attrs);

        assertTrue(ok);
        assertEquals("alice", attrs.get("username"));
        assertEquals(1L, attrs.get("hostId"));
        assertEquals(login, attrs.get(AuthInterceptor.ATTR_LOGIN_SESSION));
        verify(hostService).assertCanUse(host, "alice");
    }

    /**
     * WebSocket 握手按目标主机权限判断；平台角色本身不构成交互终端禁令。
     */
    @Test
    void adminAllowedOnOwnHostButRejectedOnOthers() throws Exception {
        // 平台管理员不再被角色一刀切挡住：能连自己获准的主机，别人的主机仍然拒绝
        AuthInterceptor auth = mock(AuthInterceptor.class);
        when(auth.redeem(eq("tk"), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL)))
            .thenReturn(new AuthInterceptor.TicketEntry("admin", 1L, Long.MAX_VALUE));

        HostService hostService = mock(HostService.class);
        Host host = new Host();
        host.setId(1L);
        host.setName("kvm");
        when(hostService.require(1L)).thenReturn(host);

        TerminalHandshakeInterceptor i =
            new TerminalHandshakeInterceptor(auth, hostService,
                repoWith(user("admin", SysUser.ROLE_ADMIN)), grants(true),
                mock(com.aiops.config.SystemConfigService.class));
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean ok = i.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk"),
            response, mock(WebSocketHandler.class), new HashMap<>());
        // 管理员在自己的主机上：允许建立交互终端
        assertTrue(ok, "管理员对自己获准的主机应能开终端");

        // 但对没有写权限的主机：拒绝
        TerminalHandshakeInterceptor denied =
            new TerminalHandshakeInterceptor(auth, hostService,
                repoWith(user("admin", SysUser.ROLE_ADMIN)), grants(false),
                mock(com.aiops.config.SystemConfigService.class));
        ServerHttpResponse deniedRes = mock(ServerHttpResponse.class);
        boolean ok2 = denied.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk"),
            deniedRes, mock(WebSocketHandler.class), new HashMap<>());
        assertFalse(ok2, "对没有写权限的主机应拒绝");
        verify(deniedRes).setStatusCode(HttpStatus.FORBIDDEN);
    }

    /** 账号已被停用或删除：ticket 还没过期也不能继续用。 */
    @Test
    void rejectsDisabledAccount() throws Exception {
        AuthInterceptor auth = mock(AuthInterceptor.class);
        when(auth.redeem(eq("tk"), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL)))
            .thenReturn(new AuthInterceptor.TicketEntry("alice", 1L, Long.MAX_VALUE));

        SysUser disabled = user("alice", SysUser.ROLE_USER);
        disabled.setStatus(0);

        TerminalHandshakeInterceptor i = new TerminalHandshakeInterceptor(
            auth, mock(HostService.class), repoWith(disabled), grants(true), mock(com.aiops.config.SystemConfigService.class));
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        boolean ok = i.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk"),
            response, mock(WebSocketHandler.class), new HashMap<>());

        assertFalse(ok);
        verify(response).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    /**
     * 交互终端是一个能任意执行命令的 shell：没有该主机写权限的账号不能连。
     *
     * <p>PTY 里方向键回放历史、程序内执行都绕得过行级护栏，所以只能在入口上关门。
     */
    @Test
    void rejectsUserWithoutDeployGrant() throws Exception {
        AuthInterceptor auth = mock(AuthInterceptor.class);
        when(auth.redeem(eq("tk"), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL)))
            .thenReturn(new AuthInterceptor.TicketEntry("alice", 1L, Long.MAX_VALUE));

        Host host = new Host();
        host.setId(1L);
        host.setCreatedBy("alice");
        HostService hostService = mock(HostService.class);
        when(hostService.require(1L)).thenReturn(host);
        ServerHttpResponse response = mock(ServerHttpResponse.class);

        TerminalHandshakeInterceptor i = new TerminalHandshakeInterceptor(
            auth, hostService, repoWith(user("alice", SysUser.ROLE_USER)), grants(false), mock(com.aiops.config.SystemConfigService.class));

        boolean ok = i.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk"),
            response, mock(WebSocketHandler.class), new HashMap<>());

        assertFalse(ok, "没有部署权限不应能开交互终端");
        verify(response).setStatusCode(HttpStatus.FORBIDDEN);
        verify(hostService, never()).assertCanUse(any(Host.class), anyString());
    }

    @Test
    void interactiveHandshakeUsesModeAndHostPermissionRatherThanPlatformRole() throws Exception {
        for (var mode : new com.aiops.config.PermissionMode[]{com.aiops.config.PermissionMode.DEFAULT,
                com.aiops.config.PermissionMode.AUTO, com.aiops.config.PermissionMode.PLAN,
                com.aiops.config.PermissionMode.DONT_ASK}) {
            for (String role : new String[]{SysUser.ROLE_USER, SysUser.ROLE_ADMIN}) {
                for (boolean allowed : new boolean[]{false, true}) {
                    var auth = mock(AuthInterceptor.class);
                    when(auth.redeem(eq("tk"), anyLong(), eq(AuthInterceptor.TicketPurpose.SSH_TERMINAL)))
                        .thenReturn(new AuthInterceptor.TicketEntry("subject", 1L, Long.MAX_VALUE));
                    var hostService = mock(HostService.class);
                    Host host = new Host(); host.setId(1L); when(hostService.require(1L)).thenReturn(host);
                    var account = user("subject", role); account.setId(5L);
                    var config = mock(com.aiops.config.SystemConfigService.class); when(config.permissionMode()).thenReturn(mode);
                    var interceptor = new TerminalHandshakeInterceptor(auth, hostService, repoWith(account), grants(allowed), config);
                    var attrs = new HashMap<String, Object>();
                    boolean result = interceptor.beforeHandshake(request("ws://localhost/ws/terminal?ticket=tk&mode=interactive"),
                        mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attrs);
                    boolean expected = allowed && mode != com.aiops.config.PermissionMode.PLAN && mode != com.aiops.config.PermissionMode.DONT_ASK;
                    assertEquals(expected, result, mode + "/" + role + "/host=" + allowed);
                    if (expected) assertEquals("interactive", attrs.get("mode"));
                }
            }
        }
    }

    private static com.aiops.deploy.DeployGrantService grants(boolean ok) {
        com.aiops.deploy.DeployGrantService g =
            mock(com.aiops.deploy.DeployGrantService.class);
        when(g.canMakeChanges(org.mockito.ArgumentMatchers.any(SysUser.class), anyLong()))
            .thenReturn(ok);
        return g;
    }

    private static UserRepositories.UserRepo repoWith(SysUser u) {
        UserRepositories.UserRepo repo = mock(UserRepositories.UserRepo.class);
        when(repo.findByUsername(u.getUsername())).thenReturn(Optional.of(u));
        return repo;
    }

    private static SysUser user(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setRole(role);
        u.setStatus(1);
        return u;
    }

    private static ServerHttpRequest request(String url) {
        ServerHttpRequest req = mock(ServerHttpRequest.class);
        when(req.getURI()).thenReturn(URI.create(url));
        return req;
    }

    @org.junit.jupiter.api.Test void clampsInitialAndUpdatedDimensions() {
        assertEquals(1, TerminalHandshakeInterceptor.dimension(0));
        assertEquals(80, TerminalHandshakeInterceptor.dimension(80));
        assertEquals(1000, TerminalHandshakeInterceptor.dimension(Integer.MAX_VALUE));
    }

}
