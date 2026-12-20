package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.upload.UploadService;
import com.aiops.upload.UploadSessionRepo;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FileTransferServiceTest {
    private HostService hostService;
    private DeployGrantService grants;
    private SystemConfigService config;
    private FileTransferService service;

    @BeforeEach
    void setUp() {
        hostService = mock(HostService.class);
        grants = mock(DeployGrantService.class);
        config = mock(SystemConfigService.class);
        RemoteFileAccess access = new RemoteFileAccess(hostService, grants, config);
        service = new FileTransferService(hostService, mock(SshExecutor.class), access,
            mock(AuditQueryService.class), mock(UploadService.class),
            mock(UploadSessionRepo.class), mock(UserRepositories.UserRepo.class));
    }

    @Test
    void rejects_when_fortress_disabled() {
        when(config.fortressSftp()).thenReturn(false);

        BizException e = assertThrows(BizException.class,
            () -> service.checkTarget(user(true, "upload"), 1L, "/tmp/a.log"));
        assertEquals(403, e.getCode());
    }

    @Test
    void rejects_when_account_file_access_off() {
        when(config.fortressSftp()).thenReturn(true);

        BizException e = assertThrows(BizException.class,
            () -> service.checkTarget(user(false, "upload"), 1L, "/tmp/a.log"));
        assertEquals(403, e.getCode());
    }

    @Test
    void rejects_when_upload_permission_missing() {
        when(config.fortressSftp()).thenReturn(true);

        BizException e = assertThrows(BizException.class,
            () -> service.checkTarget(user(true, "list"), 1L, "/tmp/a.log"));
        assertEquals(403, e.getCode());
    }

    @Test
    void rejects_path_traversal() {
        when(config.fortressSftp()).thenReturn(true);
        Host host = new Host();
        host.setId(1L);
        when(hostService.require(1L)).thenReturn(host);
        when(grants.canMakeChanges(org.mockito.ArgumentMatchers.any(SysUser.class),
            org.mockito.ArgumentMatchers.eq(1L))).thenReturn(true);

        BizException e = assertThrows(BizException.class,
            () -> service.checkTarget(user(true, "upload"), 1L, "/tmp/../etc/passwd"));
        assertEquals(400, e.getCode());
    }

    private static SysUser user(boolean fileAccess, String perms) {
        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("alice");
        u.setFileAccess(fileAccess);
        u.setFilePerms(perms);
        return u;
    }
}
