package com.aiops.managed;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.container.ContainerService;
import com.aiops.database.DatabaseAdminService;
import com.aiops.database.DbInstance;
import com.aiops.database.DbInstanceService;
import com.aiops.database.HostDatabaseService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.firewall.FirewallAdminService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.toolbox.DeviceService;
import com.aiops.user.SysUser;
import com.aiops.vm.VmService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedWriteMatrixTest {
    private final HostService hosts = mock(HostService.class);
    private final Host host = new Host();
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final SshReadGate gate = new SshReadGate(4);
    private final AuditQueryService audit = mock(AuditQueryService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final TeamService teams = mock(TeamService.class);
    private final DeployGrantService grants = new DeployGrantService(null);
    private final ManagedExecutor managed = ManagedWriteFixture.enabled(hosts, users, grants);

    private void setup(String role, boolean enabled) {
        var user = new SysUser();
        user.setId(10L);
        user.setUsername("fixture");
        user.setStatus(1);
        user.setRole(role.equals("platform") ? "ADMIN" : "USER");
        host.setId(7L);
        host.setTeamId(role.equals("personal") ? null : 12L);
        host.setCreatedBy(role.equals("personal") ? "fixture" : "owner");
        var repo = mock(HostRepositories.HostRepo.class);
        when(hosts.require(7L)).thenReturn(host);
        when(repo.findById(7L)).thenReturn(Optional.of(host));
        when(hosts.decryptPassword(host)).thenReturn("fixture");
        when(users.findByUsername("fixture")).thenReturn(Optional.of(user));
        when(users.findById(10L)).thenReturn(Optional.of(user));
        if (role.matches("ADMIN|OPERATOR|READONLY"))
            when(teams.getUserRoleInTeam(12L,10L)).thenReturn(Optional.of(TeamRole.valueOf(role)));
        if (!role.equals("ADMIN") && !role.equals("personal"))
            doThrow(new BizException(403,"非管理者")).when(hosts).assertCanManageHost(host,"fixture");
        ReflectionTestUtils.setField(grants, "users", users);
        ReflectionTestUtils.setField(grants, "hosts", repo);
        ReflectionTestUtils.setField(grants, "teams", teams);
        ReflectionTestUtils.setField(managed, "enabled", enabled);
        var response = new SshExecutor.SshExecResult(0,"{\"ok\":true,\"data\":{}}","",1,false,null);
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenReturn(response);
        when(ssh.execWithInput(eq(host), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(response);
    }

    @ParameterizedTest
    @CsvSource({"personal,true","ADMIN,true","OPERATOR,true","READONLY,false","outsider,false","platform,false"})
    void managedEntryPoints(String role, boolean authorized) {
        setup(role, false);
        var containers = new ContainerService(hosts,ssh,gate,audit,managed,null);
        var device = new DeviceService(hosts,ssh,gate,audit,managed,null);
        var vm = new VmService(hosts,ssh,gate,audit,users,null,managed);
        var dbs = mock(DbInstanceService.class);
        var db = new DbInstance();
        db.setHostId(7L);
        db.setEngine("mysql");
        db.setPort(3306);
        when(dbs.require(5L,"fixture")).thenReturn(db);
        when(dbs.decryptPassword(db)).thenReturn("fixture");
        var database = new HostDatabaseService(hosts,dbs,ssh,gate,audit,null,managed);
        var inventory = mock(com.aiops.hostinfo.HostInfoService.class);
        var service = mock(com.aiops.hostinfo.HostInfoService.DatabaseService.class);
        when(service.name()).thenReturn("sample");
        when(service.engine()).thenReturn("mysql");
        when(service.source()).thenReturn("docker");
        when(service.port()).thenReturn(3306);
        when(inventory.databaseServices(7L, "fixture")).thenReturn(
                new com.aiops.hostinfo.HostInfoService.DatabaseServices(List.of(service),List.of()));
        ReflectionTestUtils.setField(database, "inventory", inventory);
        var admin = spy(new DatabaseAdminService(dbs,hosts,ssh,audit,gate,null,managed));
        doReturn(new DatabaseAdminService.ServiceState("systemd","mysql","active")).when(admin).service(5L,"fixture");
        var firewall = spy(new FirewallAdminService(hosts,ssh,gate,audit,managed));
        doReturn(null).when(firewall).state(7L,"fixture");
        var target = new HostDatabaseService.Target("mysql","docker","sample",3306,"",null);
        List<Runnable> writes = List.of(
                () -> containers.control(7L,"abcdef123456","start","fixture"),
                () -> containers.remove(7L,"abcdef123456",false,"fixture"),
                () -> device.setHostname(7L,"test-node","fixture"),
                () -> vm.operate(7L,"demo","start","fixture"),
                () -> admin.control(5L,"fixture","start"),
                () -> firewall.setIcmp(7L,"fixture",true));
        for (boolean enabled : new boolean[]{false,true}) {
            ReflectionTestUtils.setField(managed,"enabled",enabled);
            clearInvocations(ssh);
            if (enabled && authorized) {
                database.controlService(7L,target,"start","fixture");
                verify(ssh).execWithInput(eq(host), anyString(), anyString(), anyInt(), any(byte[].class));
            } else {
                assertEquals(403, assertThrows(BizException.class,
                    () -> database.controlService(7L,target,"start","fixture")).getCode());
                verifyNoInteractions(ssh);
            }
            for (var action : writes) {
                clearInvocations(ssh);
                if (enabled && authorized) {
                    action.run();
                    verify(ssh).exec(eq(host),anyString(),anyString(),anyInt());
                } else {
                    assertEquals(403,assertThrows(BizException.class,action::run).getCode());
                    verifyNoInteractions(ssh);
                }
            }
            clearInvocations(ssh);
            if (enabled && (role.equals("personal") || role.equals("ADMIN"))) {
                vm.deleteVolume(7L,"default","sample.iso","fixture");
                verify(ssh).exec(eq(host),anyString(),contains(" && "),anyInt());
            } else {
                assertEquals(403,assertThrows(BizException.class,
                        () -> vm.deleteVolume(7L,"default","sample.iso","fixture")).getCode());
                verifyNoInteractions(ssh);
            }
        }
    }

    @Test void readAndReleaseSwitchAreIndependent() {
        setup("personal",false);
        new VmService(hosts,ssh,gate,audit,users,null,managed).snapshots(7L,"demo","fixture");
        verify(ssh).exec(eq(host),anyString(),anyString(),anyInt());
        for (boolean enabled:new boolean[]{true,false}) for (boolean release:new boolean[]{true,false}) {
            ReflectionTestUtils.setField(managed,"enabled",enabled);
            ReflectionTestUtils.setField(managed,"releaseEnabled",release);
            if (release) managed.assertReleaseWritable(7L,"fixture");
            else assertThrows(BizException.class,() -> managed.assertReleaseWritable(7L,"fixture"));
            if (enabled) managed.assertWritable(7L,"fixture");
            else assertThrows(BizException.class,() -> managed.assertWritable(7L,"fixture"));
        }
    }
}
