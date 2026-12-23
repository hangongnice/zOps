package com.aiops.host;

import com.aiops.common.BizException;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/**
 * 企业版团队共享主机的权限测试。
 *
 * <p>角色约定：ADMIN 可管理 + 可使用；OPERATOR 可使用不能管理；
 * READONLY 只能查看；非成员一律拒绝。
 */
@ExtendWith(MockitoExtension.class)
class HostTeamAccessTest {

    private static final Long TEAM_ID = 9L;
    private static final Long ALICE_ID = 1L;
    private static final Long BOB_ID = 2L;

    @Mock HostRepositories.HostRepo repo;
    @Mock SecurityService crypto;
    @Mock TeamService teamService;
    @Mock UserRepositories.UserRepo userRepo;

    private HostService service;
    private Host teamHost;

    @BeforeEach
    void setUp() {
        service = new HostService(repo, crypto, new HostAddressGuard(), teamService, userRepo);
        teamHost = new Host();
        teamHost.setId(100L);
        teamHost.setName("team-web");
        teamHost.setHost("10.0.0.2");
        teamHost.setPort(22);
        teamHost.setUsername("root");
        teamHost.setPasswordEnc("enc");
        teamHost.setCreatedBy("alice");
        teamHost.setTeamId(TEAM_ID);
    }

    private SysUser user(Long id, String username) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(username);
        return u;
    }

    private void bobHasRole(TeamRole role) {
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(user(BOB_ID, "bob")));
        when(teamService.getUserRoleInTeam(TEAM_ID, BOB_ID)).thenReturn(Optional.of(role));
    }

    @Test
    void readonly_canViewButCannotUseOrManage() {
        bobHasRole(TeamRole.READONLY);

        assertDoesNotThrow(() -> service.assertCanView(teamHost, "bob"));
        assertThrows(BizException.class, () -> service.assertCanUse(teamHost, "bob"));
        assertThrows(BizException.class, () -> service.assertCanManageHost(teamHost, "bob"));
    }

    @Test
    void operator_canUseButCannotManage() {
        bobHasRole(TeamRole.OPERATOR);

        assertDoesNotThrow(() -> service.assertCanView(teamHost, "bob"));
        assertDoesNotThrow(() -> service.assertCanUse(teamHost, "bob"));
        assertThrows(BizException.class, () -> service.assertCanManageHost(teamHost, "bob"));
    }

    @Test
    void operatorSeesSamePermissionsAfterCreatingOrMovingHostIntoTeam() {
        bobHasRole(TeamRole.OPERATOR);
        var request = new HostService.HostRequest("test", "10.0.0.2", 22, "root", "pw", null);
        request.setTeamId(TEAM_ID);
        when(crypto.encrypt("pw")).thenReturn("enc");
        when(repo.save(org.mockito.ArgumentMatchers.any(Host.class))).thenAnswer(call -> call.getArgument(0));
        var created = service.create(request, "bob");
        assertEquals(false, created.canManage());
        assertEquals(true, created.canWriteManaged());

        teamHost.setTeamId(null);
        teamHost.setCreatedBy("bob");
        when(repo.lockById(100L)).thenReturn(Optional.of(teamHost));
        when(repo.findById(100L)).thenReturn(Optional.of(teamHost));
        var moved = service.update(100L, request, "bob");
        assertEquals(false, moved.canManage());
        assertEquals(moved, service.getForViewer(100L, "bob"));
    }

    @Test
    void admin_canManage() {
        bobHasRole(TeamRole.ADMIN);

        assertDoesNotThrow(() -> service.assertCanManageHost(teamHost, "bob"));
        assertDoesNotThrow(() -> service.assertCanUse(teamHost, "bob"));
    }

    @Test
    void nonMember_isDeniedEverything() {
        when(userRepo.findByUsername("eve")).thenReturn(Optional.of(user(3L, "eve")));
        when(teamService.getUserRoleInTeam(TEAM_ID, 3L)).thenReturn(Optional.empty());

        assertThrows(BizException.class, () -> service.assertCanView(teamHost, "eve"));
        assertThrows(BizException.class, () -> service.assertCanUse(teamHost, "eve"));
        assertThrows(BizException.class, () -> service.assertCanManageHost(teamHost, "eve"));
    }

    @Test
    void listVisible_filtersOwnAndTeamHostsInOneQuery() {
        Host own = new Host();
        own.setId(101L);
        own.setCreatedBy("bob");

        when(teamService.activeRolesOf("bob")).thenReturn(Map.of(TEAM_ID, TeamRole.READONLY));
        when(repo.findVisible("bob", false, false, Set.of(TEAM_ID))).thenReturn(List.of(own, teamHost));

        List<Host> visible = service.listVisible("bob");

        assertEquals(2, visible.size());
        assertEquals(101L, visible.get(0).getId(), "列表按 id 倒序，101 在前");
        assertEquals(100L, visible.get(1).getId());
    }
}
