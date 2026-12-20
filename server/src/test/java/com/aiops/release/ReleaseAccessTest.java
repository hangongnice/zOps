package com.aiops.release;

import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseAccessTest {
    @Test void platformSwitchDoesNotGrantHostRights() {
        var grants = new DeployGrantService(null);
        var hosts = mock(HostRepositories.HostRepo.class);
        var users = mock(UserRepositories.UserRepo.class);
        var teams = mock(TeamService.class);
        var managed = mock(ManagedExecutor.class);
        ReflectionTestUtils.setField(grants, "users", users);
        ReflectionTestUtils.setField(grants, "hosts", hosts);
        ReflectionTestUtils.setField(grants, "teams", teams);
        var releases = new ReleaseService(null,null,managed,null,grants,null,teams,".",100);
        var user = new SysUser();
        user.setId(1L); user.setStatus(1); user.setUsername("owner");
        var host = new Host();
        host.setId(2L); host.setTeamId(3L); host.setCreatedBy("owner");
        when(users.findById(1L)).thenReturn(Optional.of(user));
        when(hosts.findById(2L)).thenReturn(Optional.of(host));
        when(teams.getUserRoleInTeam(3L,1L)).thenReturn(Optional.of(TeamRole.ADMIN));
        assertFalse(releases.writable(user,2L));
        when(managed.isReleaseEnabled()).thenReturn(true);
        assertTrue(releases.writable(user,2L));
        when(teams.getUserRoleInTeam(3L,1L)).thenReturn(Optional.of(TeamRole.READONLY));
        assertFalse(releases.writable(user,2L));
        when(teams.getUserRoleInTeam(3L,1L)).thenReturn(Optional.empty());
        assertFalse(releases.writable(user,2L));
        host.setTeamId(null);
        assertTrue(releases.writable(user,2L));
        user.setStatus(0);
        assertFalse(releases.writable(user,2L));
    }
}
