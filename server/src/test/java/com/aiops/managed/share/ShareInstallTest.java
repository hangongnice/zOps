package com.aiops.managed.share;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShareInstallTest {
    private final ManagedExecutor exec = mock(ManagedExecutor.class);
    private final ShareService service = new ShareService(exec, mock(FileShareRepo.class));
    private final Host host = new Host();
    private static final String MISSING = "@@PKG\napt-get\n@@SMB_BIN\n@@SMB_ACTIVE\n@@FTP_LOGIN";
    private static final String FOUND = MISSING.replace("@@SMB_ACTIVE", "/usr/sbin/smbd\n@@SMB_ACTIVE");

    @Test void permissionIsCheckedBeforeProbeOrInstall() {
        doThrow(new BizException(403, "缺少主机部署权限")).when(exec).assertWritable(1L,"desk");
        assertThrows(BizException.class, () -> service.install(1L,"desk",ShareKind.SMB));
        verify(exec).assertWritable(1L,"desk");
        verifyNoMoreInteractions(exec);
    }

    @Test void installUsesFixedPackagesAndReprobeAndIsIdempotent() {
        host.setId(1L);
        when(exec.require(1L,"desk")).thenReturn(host);
        when(exec.read(eq(host),eq("desk"),anyString(),eq(ManagedSource.SHARE),eq(ShareService.PROBE))).thenReturn(MISSING,FOUND,FOUND);
        assertTrue(service.install(1L,"desk",ShareKind.SMB).kinds().getFirst().installed());
        assertTrue(service.install(1L,"desk",ShareKind.SMB).kinds().getFirst().installed());
        verify(exec,times(1)).write(eq(1L),eq("desk"),anyString(),eq(ManagedSource.SHARE),
            argThat(command -> command.contains("flock -n") && command.contains("-- samba samba-common-bin") && !command.contains("systemctl start")),eq(300));
        assertTrue(ShareService.installCommand(ShareKind.WEBDAV,"dnf").contains("dnf install -y -- rclone"));
        assertTrue(ShareService.installCommand(ShareKind.FTP,"yum").contains("yum install -y -- vsftpd"));
        assertThrows(BizException.class, () -> ShareService.installCommand(ShareKind.SMB,"unsupported"));
    }

    @Test void zeroExitWithMissingBinaryOrProbeFailureCannotBeReportedAsInstalled() {
        host.setId(1L);
        when(exec.require(1L,"desk")).thenReturn(host);
        when(exec.read(eq(host),anyString(),anyString(),anyString(),anyString())).thenReturn(MISSING,MISSING,"connection error");
        assertThrows(BizException.class, () -> service.install(1L,"desk",ShareKind.SMB));
        assertThrows(BizException.class, () -> service.status(1L,"desk"));
    }
}
