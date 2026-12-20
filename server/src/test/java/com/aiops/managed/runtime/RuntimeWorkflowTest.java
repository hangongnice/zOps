package com.aiops.managed.runtime;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RuntimeWorkflowTest {
    @TempDir Path temp;
    @Test
    void incompleteProbeCannotBeShownAsUninstalled() {
        var exec = mock(ManagedExecutor.class);
        var host = new Host(); host.setId(1L);
        when(exec.require(1L, "alice")).thenReturn(host);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn("@@PM\n/usr/bin/apt-get\n");
        assertEquals(502, assertThrows(BizException.class, () -> new RuntimeService(exec, null).probe(1L, "alice")).getCode());
    }
    @Test
    void dotnetVersionAndSoftwareSourcePackagesAreExplicit() {
        var type = RuntimeService.requireType("dotnet");
        assertEquals("dotnet-sdk-10.0", RuntimeService.packageFor(RuntimeService.PackageManager.APT, RuntimeService.requireVersion(type, "10.0")));
        assertNull(RuntimeService.packageFor(RuntimeService.PackageManager.YUM, RuntimeService.requireVersion(type, "10.0")));
        var host = new Host(); host.setId(1L);
        var state = new RuntimeService(null, null).parse(host, "@@PM\n/usr/bin/apt-get\n@@OS\nUbuntu\n@@TOOLS\n@@NODE\n@@PYTHON\n@@JAVA\n@@GO\n@@PHP\n@@DOTNET\n/usr/bin/dotnet\n10.0.100\n");
        assertEquals("10.0.100", state.types().stream().filter(t -> t.type().equals("dotnet")).findFirst().orElseThrow().version());
    }
    @Test
    void failedPackageInstallNeverEmitsSuccessMarker() throws Exception {
        Files.createDirectories(temp.resolve("web"));
        Files.writeString(temp.resolve("web/.aiops-managed"), "test");
        Files.writeString(temp.resolve("web/package.json"), "{}");
        String cmd = "npm() { return 17; }\n" + RuntimeService.depsCommand("node", "/opt/aiops/runtimes/web", "example")
            .replace("/opt/aiops/runtimes", temp.toString().replace('\\', '/'));
        Path file = temp.resolve("test.sh"); Files.writeString(file, cmd);
        Path bash = Path.of(java.io.File.separatorChar == '\\' ? System.getenv("ProgramFiles") + "/Git/bin/bash.exe" : "/bin/bash");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(bash));
        var p = new ProcessBuilder(bash.toString(), file.toString()).redirectErrorStream(true).redirectOutput(temp.resolve("result").toFile()).start();
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        assertEquals(17, p.exitValue());
        assertFalse(Files.readString(temp.resolve("result")).contains("@@OK"));
        assertThrows(BizException.class, () -> RuntimeService.depsCommand("node", "/opt/aiops/runtimes/../../etc", "example"));
    }
}
