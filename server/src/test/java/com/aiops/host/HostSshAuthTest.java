package com.aiops.host;

import com.aiops.common.BizException;
import com.aiops.repo.HostRepositories;
import com.aiops.security.SecurityService;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HostSshAuthTest {
    private final HostRepositories.HostRepo repo = mock(HostRepositories.HostRepo.class);
    private final SecurityService crypto = mock(SecurityService.class);
    private final HostService service = new HostService(repo, crypto, new HostAddressGuard());
    private Host host;

    @BeforeEach void init() {
        host = new Host(); host.setId(1L); host.setName("fixture"); host.setHost("10.0.0.1");
        host.setUsername("root"); host.setCreatedBy("alice"); host.setPasswordEnc("enc:old");
        host.setHostKeyFp("SHA256:" + "A".repeat(43));
        when(repo.lockById(1L)).thenReturn(Optional.of(host));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "events",
            mock(org.springframework.context.ApplicationEventPublisher.class));
        when(repo.findById(1L)).thenReturn(Optional.of(host));
        when(repo.save(any())).thenAnswer(a -> a.getArgument(0));
        when(crypto.encrypt(any())).thenAnswer(a -> "enc:" + a.getArgument(0));
        when(crypto.decrypt(any())).thenAnswer(a -> ((String) a.getArgument(0)).substring(4));
    }

    @Test void changedPortDoesNotReuseOldFingerprintOrOfflineState() {
        var req = request();
        req.setPort(2222);
        req.setHostKeyFp(host.getHostKeyFp());
        host.setStatus(Host.STATUS_OFFLINE);
        host.recordProbeFailures(3);
        service.update(1L, req, "alice");
        assertNull(host.getHostKeyFp());
        assertEquals(Host.STATUS_UNKNOWN, host.getStatus());
        assertEquals(0, host.probeFailures());
    }

    @Test void staleConfirmationCannotRestoreOldPortFingerprint() {
        var req = request();
        req.setPort(2222);
        String previous = host.getHostKeyFp();
        service.update(1L, req, "alice");
        var error = assertThrows(BizException.class, () ->
            service.confirmFingerprint(1L, "alice", host.getHost(), 22, "ssh-ed25519", previous));
        assertEquals(409, error.getCode());
        assertNull(host.getHostKeyFp());
    }

    private HostService.HostRequest request() {
        return new HostService.HostRequest("fixture", "10.0.0.1", 22, "root", "", null);
    }

    private String key(String phrase) throws Exception {
        KeyPair pair = KeyPair.genKeyPair(new JSch(), KeyPair.RSA, 2048);
        try {
            var out = new ByteArrayOutputStream();
            pair.writePrivateKey(out, phrase == null ? null : phrase.getBytes(StandardCharsets.UTF_8));
            return out.toString(StandardCharsets.UTF_8);
        } finally { pair.dispose(); }
    }

    @Test void switchRequiresNewSecretAndClearsOldMode() throws Exception {
        var req = request(); req.setAuthType(Host.AUTH_PRIVATE_KEY);
        assertThrows(BizException.class, () -> service.update(1L, req, "alice"));
        req.setPrivateKey(key("phrase")); req.setPassphrase("phrase");
        var view = service.update(1L, req, "alice");
        assertEquals("", host.getPasswordEnc()); assertTrue(view.hasPrivateKey());
        assertTrue(view.hasPassphrase()); assertEquals("", service.decryptPassword(host));
        var passwordReq = request(); passwordReq.setAuthType(Host.AUTH_PASSWORD);
        assertThrows(BizException.class, () -> service.update(1L, passwordReq, "alice"));
        passwordReq.setPassword("new"); service.update(1L, passwordReq, "alice");
        assertNull(host.getPrivateKeyEnc()); assertNull(host.getPassphraseEnc());
        assertEquals("enc:new", host.getPasswordEnc());
    }

    @Test void emptySecretsRetainAndReplacementRetainsPhraseUnlessExplicitlyCleared() throws Exception {
        host.setAuthType(Host.AUTH_PRIVATE_KEY); host.setPasswordEnc("");
        host.setPrivateKeyEnc("enc:" + key("phrase")); host.setPassphraseEnc("enc:phrase");
        String original = host.getPrivateKeyEnc();
        service.update(1L, request(), "alice"); assertEquals(original, host.getPrivateKeyEnc());
        var req = request(); req.setPrivateKey(key("phrase"));
        service.update(1L, req, "alice"); assertEquals("enc:phrase", host.getPassphraseEnc());
        req.setClearPassphrase(true);
        assertThrows(BizException.class, () -> service.update(1L, req, "alice"));
        req.setPrivateKey(key(null)); service.update(1L, req, "alice");
        assertNull(host.getPassphraseEnc());
    }

    @Test void fingerprintAloneDoesNotVerifyAndEditedConfigurationInvalidatesOldResults() {
        assertNull(service.get(1L).sshVerifiedAt());
        service.recordConnectInfo(1L, "ssh-rsa", host.getHostKeyFp(), null);
        assertNull(service.get(1L).sshVerifiedAt());
        service.recordSshVerification(host, true); assertNotNull(service.get(1L).sshVerifiedAt());
        var req = request(); req.setNote("cosmetic"); service.update(1L, req, "alice");
        assertNotNull(service.get(1L).sshVerifiedAt());
        Host old = new Host(); old.setId(1L); old.setHost(host.getHost()); old.setPort(host.getPort());
        old.setUsername(host.getUsername()); old.setPasswordEnc(host.getPasswordEnc()); old.setHostKeyFp(host.getHostKeyFp());
        req.setPassword("changed"); service.update(1L, req, "alice");
        service.recordSshVerification(old, true); assertNull(service.get(1L).sshVerifiedAt());
        service.recordSshVerification(host, true); assertNotNull(service.get(1L).sshVerifiedAt());
        host.setHostKeyFp("SHA256:" + "B".repeat(43));
        assertNull(service.get(1L).sshVerifiedAt());
    }

    @Test void rotatingSystemPasswordDoesNotOverridePrivateKeyMode() {
        host.setAuthType(Host.AUTH_PRIVATE_KEY); host.setPasswordEnc("");
        service.rememberChangedPassword(1L, "root", "new", "alice");
        assertEquals("", host.getPasswordEnc()); verify(repo, never()).saveAndFlush(any());
    }

    @Test void malformedKeyAndUnknownAuthenticationAreRejectedWithoutEchoingSecrets() {
        var req = request(); req.setAuthType(Host.AUTH_PRIVATE_KEY); req.setPrivateKey("SECRET-invalid-key");
        var error = assertThrows(BizException.class, () -> service.update(1L, req, "alice"));
        assertFalse(error.getMessage().contains("SECRET")); assertEquals("enc:old", host.getPasswordEnc());
        req.setAuthType("agent");
        assertThrows(BizException.class, () -> service.update(1L, req, "alice"));
    }
}
