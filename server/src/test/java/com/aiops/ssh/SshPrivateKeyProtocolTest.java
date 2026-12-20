package com.aiops.ssh;

import com.aiops.host.Host;
import com.aiops.host.HostAddressGuard;
import com.aiops.security.SecurityService;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class SshPrivateKeyProtocolTest {
    @TempDir Path directory;

    @Test @Timeout(40)
    void encryptedPrivateKeyAuthenticatesAndWrongPinStopsBeforeAuth() throws Exception {
        var available = new ProcessBuilder("python", "-c", "import paramiko").start();
        assumeTrue(available.waitFor(5, TimeUnit.SECONDS) && available.exitValue() == 0,
            "requires existing local Python paramiko; no production dependency");
        String local = java.net.NetworkInterface.networkInterfaces()
            .flatMap(java.net.NetworkInterface::inetAddresses)
            .filter(a -> a instanceof java.net.Inet4Address && !HostAddressGuard.isBlocked(a))
            .map(InetAddress::getHostAddress).findFirst().orElse("127.0.0.1");
        assumeTrue(!HostAddressGuard.isBlocked(InetAddress.getByName(local)), "needs allowed local interface");
        KeyPair pair = KeyPair.genKeyPair(new JSch(), KeyPair.RSA, 2048);
        try (var privateOut = Files.newOutputStream(directory.resolve("client.key"));
             var publicOut = Files.newOutputStream(directory.resolve("client.pub"))) {
            pair.writePrivateKey(privateOut, "fixture-phrase".getBytes(StandardCharsets.UTF_8));
            pair.writePublicKey(publicOut, "fixture");
        } finally { pair.dispose(); }
        var fixture = new ProcessBuilder("python", "-u", "src/test/resources/ssh-key-fixture.py", directory.toString())
            .redirectError(directory.resolve("fixture-error.log").toFile()).start();
        try {
            var reader = new BufferedReader(new InputStreamReader(fixture.getInputStream(), StandardCharsets.UTF_8));
            String[] endpoint = reader.readLine().split(" ");
            Host host = new Host(); host.setId(1L); host.setHost(local); host.setPort(Integer.parseInt(endpoint[0]));
            host.setUsername("fixture"); host.setAuthType(Host.AUTH_PRIVATE_KEY); host.setHostKeyFp(endpoint[1]);
            host.setPrivateKeyEnc("encrypted-key"); host.setPassphraseEnc("encrypted-phrase");
            SecurityService crypto = mock(SecurityService.class);
            when(crypto.decrypt("encrypted-key")).thenReturn(Files.readString(directory.resolve("client.key")));
            when(crypto.decrypt("encrypted-phrase")).thenReturn("fixture-phrase");
            var factory = new SshSessionFactory(5000, crypto);
            var session = factory.openSession(host, "must-never-be-sent-as-password", null);
            assertTrue(session.isConnected()); session.disconnect();
            var log = directory.resolve("auth.log");
            String afterSuccess = Files.readString(log);
            assertTrue(afterSuccess.contains("publickey")); assertFalse(afterSuccess.contains("password"));
            host.setHostKeyFp("SHA256:" + "A".repeat(43));
            assertThrows(JSchException.class, () -> factory.openSession(host, "unused", null));
            assertEquals(afterSuccess, Files.readString(log), "wrong host pin must prevent user authentication");
            host.setHostKeyFp(endpoint[1]); when(crypto.decrypt("encrypted-phrase")).thenReturn("wrong");
            assertThrows(JSchException.class, () -> factory.openSession(host, "unused", null));
            assertEquals(afterSuccess, Files.readString(log), "wrong passphrase must fail locally");
        } finally {
            fixture.destroy(); if (!fixture.waitFor(3, TimeUnit.SECONDS)) fixture.destroyForcibly();
        }
    }
}
