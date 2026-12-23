package com.aiops.database;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HostDatabaseServiceTest {

    private HostService hostService;
    private DbInstanceService instanceService;
    private SshExecutor ssh;
    private AuditQueryService audit;
    private DbCatalogRepo catalogRepo;
    private UserRepositories.UserRepo userRepo;
    private DeployGrantService deployGrants;
    private HostDatabaseService service;
    private Host host;

    @BeforeEach
    void setUp() {
        hostService = mock(HostService.class);
        instanceService = mock(DbInstanceService.class);
        ssh = mock(SshExecutor.class);
        audit = mock(AuditQueryService.class);
        catalogRepo = mock(DbCatalogRepo.class);
        userRepo = mock(UserRepositories.UserRepo.class);
        deployGrants = mock(DeployGrantService.class);
        service = new HostDatabaseService(hostService, instanceService, ssh, new SshReadGate(4),
            audit, catalogRepo, com.aiops.managed.ManagedWriteFixture.enabled(hostService, userRepo, deployGrants));

        host = new Host();
        host.setId(7L);
        host.setName("db-01");
        host.setHost("db.example.com");
        host.setPort(2222);
        host.setPasswordEnc("enc");

        when(hostService.require(7L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("ssh-pass");
    }

    @Test
    void rejectsUnauthorizedHostBeforeSsh() {
        doThrow(new BizException(403, "没有主机权限")).when(hostService).assertCanUse(host, "viewer");
        var target = new HostDatabaseService.Target("mysql", "docker", "mysql", 3306, "", null);
        BizException ex = assertThrows(BizException.class, () -> service.overview(7L, target, "viewer"));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(ssh);
    }

    @Test
    void registeredBackupUsesRecordedPortAndCommonHelperUnderTheWriteGrant() throws Exception {
        var db = new DbInstance();
        db.setHostId(7L);
        db.setEngine("mysql");
        db.setPort(3317);
        db.setDbUser("sample");
        when(instanceService.require(3L, "owner")).thenReturn(db);
        when(instanceService.decryptPassword(db)).thenReturn("db-pass");
        var user = new SysUser();
        user.setId(9L);
        when(userRepo.findByUsername("owner")).thenReturn(Optional.of(user));
        assertEquals(403, assertThrows(BizException.class,
            () -> service.registeredBackup(3L, "owner", "backup_create", "sample_db", "")).getCode());
        verifyNoInteractions(ssh);
        when(deployGrants.canMakeChanges(9L, 7L)).thenReturn(true);
        var response = new SshExecutor.SshExecResult(0, "{\"ok\":true,\"data\":[]}", "", 1, false, null);
        when(ssh.execWithInput(eq(host), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(response);
        service.registeredBackup(3L, "owner", "backup_create", "sample_db", "");
        var command = ArgumentCaptor.forClass(String.class);
        var stdin = ArgumentCaptor.forClass(byte[].class);
        verify(ssh).execWithInput(eq(host), eq("ssh-pass"), command.capture(), anyInt(), stdin.capture());
        byte[] envelope = stdin.getValue();
        assertFalse(command.getValue().contains(new String(envelope, java.nio.charset.StandardCharsets.US_ASCII)));
        var body = new tools.jackson.databind.ObjectMapper().readTree(Base64.getDecoder().decode(envelope));
        assertEquals("backup_create", body.path("action").asText());
        assertEquals(3317, body.path("target").path("port").asInt());
        assertEquals("sample_db", body.path("payload").path("database").asText());
    }

    @Test
    void loadChecksTheHostAndRegisteredAccountBeforeOpeningSsh() {
        var target = new HostDatabaseService.Target("postgres", "process", "postgres", 5432, "", 2L);
        doThrow(new BizException(403, "无使用权限")).when(hostService).assertCanUse(host, "viewer");
        assertEquals(403, assertThrows(BizException.class, () -> service.load(7L, target, "viewer")).getCode());
        when(instanceService.require(2L, "operator")).thenThrow(new BizException(403, "实例不可见"));
        assertEquals(403, assertThrows(BizException.class, () -> service.load(7L, target, "operator")).getCode());
        verifyNoInteractions(ssh);
    }

    @Test
    void loadNeverSendsSavedCredentialsToAnotherEngineOrNativePort() {
        var registered = new DbInstance();
        registered.setHostId(7L);
        registered.setEngine("postgres");
        registered.setPort(5432);
        when(instanceService.require(2L, "operator")).thenReturn(registered);
        when(instanceService.decryptPassword(registered)).thenReturn("fake");
        for (var target : List.of(
            new HostDatabaseService.Target("mysql", "docker", "mysql", 3306, "", 2L),
            new HostDatabaseService.Target("postgres", "process", "postgres", 5433, "", 2L))) {
            assertEquals(400, assertThrows(BizException.class, () -> service.load(7L, target, "operator")).getCode());
        }
        verifyNoInteractions(ssh);
    }

    @Test
    void loadPreservesZeroAndMissingMetricsAndUsesShortSshTimeout() throws IOException {
        var target = new HostDatabaseService.Target("redis", "docker", "cache", 6379, "", null);
        var result = new SshExecutor.SshExecResult(0, """
            {"ok":true,"data":{"connections":2,"opsPerSec":0,"memoryBytes":12480}}
            """, "", 3, false, null);
        when(ssh.execWithInput(eq(host), eq("ssh-pass"), anyString(), eq(12), any(byte[].class))).thenReturn(result);
        var sample = service.load(7L, target, "operator");
        assertEquals(2L, sample.connections());
        assertEquals(0L, sample.opsPerSec());
        assertEquals(12480L, sample.memoryBytes());
        assertNull(sample.active());
        assertNull(sample.totalOperations());
        Instant.parse(sample.sampledAt());
        verifyNoInteractions(audit, catalogRepo);

        var command = ArgumentCaptor.forClass(String.class);
        verify(ssh).execWithInput(eq(host), eq("ssh-pass"), command.capture(), eq(12), any(byte[].class));
        var embedded = Pattern.compile("gzip\\.decompress\\(base64\\.b64decode\\(\"([A-Za-z0-9+/=]+)\"\\)\\)").matcher(command.getValue());
        assertTrue(embedded.find());
        try (var bytes = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(embedded.group(1))));
             var resource = HostDatabaseService.class.getResourceAsStream("/remote/database_manage.py")) {
            assertArrayEquals(resource.readAllBytes(), bytes.readAllBytes());
        }
    }

    @Test
    void rejectsWriteOperationWithoutDeployGrant() {
        SysUser readonlyUser = new SysUser();
        readonlyUser.setId(99L);
        readonlyUser.setUsername("viewer");
        when(userRepo.findByUsername("viewer")).thenReturn(Optional.of(readonlyUser));
        when(deployGrants.canMakeChanges(99L, 7L)).thenReturn(false);

        var target = new HostDatabaseService.Target("mysql", "docker", "mysql", 3306, "", null);
        BizException ex = assertThrows(BizException.class,
            () -> service.controlService(7L, target, "restart", "viewer"));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(ssh);
    }

    @Test
    void rejectsUnsafeTargetNameAndWriteSqlBeforeSsh() {
        var badTarget = new HostDatabaseService.Target("mysql", "docker", "mysql;rm -rf /", 3306, "", null);
        assertEquals(400, assertThrows(BizException.class,
            () -> service.overview(7L, badTarget, "admin")).getCode());

        var goodTarget = new HostDatabaseService.Target("mysql", "docker", "mysql", 3306, "", null);
        assertEquals(400, assertThrows(BizException.class,
            () -> service.readonlyQuery(7L, goodTarget, "halo", "DROP TABLE users", "admin")).getCode());
        verifyNoInteractions(ssh);
    }

    @Test
    void overviewParsesRemoteJsonAndMergesCatalog() {
        var target = new HostDatabaseService.Target("mysql", "docker", "mysql", 3306, "", null);
        long key = HostDatabaseService.catalogKey(7L, target);
        assertTrue(key < 0);

        DbCatalog meta = new DbCatalog();
        meta.setInstanceId(key);
        meta.setDbName("halo");
        meta.setDescription("博客主库");
        meta.setCreatedAt(Instant.parse("2026-04-14T00:05:12Z"));
        when(catalogRepo.findByInstanceId(key)).thenReturn(List.of(meta));

        String remoteOut = """
            {"ok":true,"data":{"connected":true,"authRequired":false,"authHint":"","version":"8.4.5",
            "remoteAccess":true,"databases":[{"name":"halo","tables":12,"users":["halo@%"],"owner":"","size":""}]}}
            """;
        when(ssh.execWithInput(eq(host), eq("ssh-pass"), anyString(), anyInt(), any(byte[].class)))
            .thenReturn(new SshExecutor.SshExecResult(0, remoteOut, "", 18, false, null));

        var res = service.overview(7L, target, "admin");
        assertTrue(res.connected());
        assertEquals("8.4.5", res.version());
        assertTrue(res.remoteAccess());
        assertEquals("db.example.com", res.hostAddress());
        assertEquals(1, res.databases().size());
        assertEquals("halo", res.databases().getFirst().name());
        assertEquals("博客主库", res.databases().getFirst().description());
        assertEquals(List.of("halo@%"), res.databases().getFirst().users());

        verify(audit).recordForHost(eq(host), eq("admin"), eq("主机数据库概况"),
            eq(CommandAudit.SOURCE_DATABASE), eq(true), isNull(), eq(0), isNull(), isNull(), anyLong());
    }
}
