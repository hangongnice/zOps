package com.aiops.config;

import com.aiops.repo.NoticeRepositories;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FileCapabilityEditionTest {
    private SystemConfigService service(String mode, String enabled) {
        var repo = mock(NoticeRepositories.SysConfigRepo.class);
        var edition = new SysConfig(); edition.setKey(SystemConfigService.KEY_DEPLOYMENT_MODE); edition.setValue(mode);
        var sftp = new SysConfig(); sftp.setKey(SystemConfigService.KEY_FORTRESS_SFTP); sftp.setValue(enabled);
        when(repo.findAll()).thenReturn(List.of(edition, sftp));
        return new SystemConfigService(repo);
    }

    @Test void personalFilesAreUsableEvenWhenLegacyFeatureFlagIsOff() {
        assertTrue(service("personal", "false").fortressSftp());
    }

    @Test void teamFilesStillRespectTheFeatureFlag() {
        assertFalse(service("enterprise", "false").fortressSftp());
        assertTrue(service("enterprise", "true").fortressSftp());
        assertFalse(service("", "false").fortressSftp());
    }

    @Test void teamRegistrationAlwaysRequiresEmailVerification() {
        assertTrue(service("enterprise", "false").registrationEmailVerify());
        assertFalse(service("personal", "true").registrationEmailVerify());
    }
}
