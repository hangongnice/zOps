package com.aiops.managed.website;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class WebsiteCertificateTest {
    @TempDir Path temp;
    @Test
    void wildcardCoversOnlyOneLabelAndNeverBroadensWildcardSite() {
        assertTrue(WebsiteCertificate.covers("*.example.com", "www.example.com"));
        assertFalse(WebsiteCertificate.covers("*.example.com", "example.com"));
        assertFalse(WebsiteCertificate.covers("*.example.com", "a.b.example.com"));
        assertFalse(WebsiteCertificate.covers("www.example.com", "*.example.com"));
        assertThrows(BizException.class, () -> WebsiteCertificate.parse("not a certificate"));
    }

    @Test
    void realSelfSignedCertificateCanBeReadAndImportedButMismatchedKeyCannotReplaceIt() throws Exception {
        Path conf = prepare();
        assertEquals(0, run(script("true", null)), () -> output());
        String pem = Files.readString(temp.resolve("ssl/aiops-blog/cert.pem"));
        String key = Files.readString(temp.resolve("ssl/aiops-blog/key.pem"));
        var info = WebsiteCertificate.info(pem);
        assertTrue(info.selfSigned()); assertEquals(List.of("example.com"), info.domains());
        assertEquals(95, info.fingerprint().length());
        var input = new WebsiteCertificate.Import(pem, key);
        WebsiteCertificate.validate(input, List.of("example.com"));
        assertThrows(BizException.class, () -> WebsiteCertificate.validate(input, List.of("other.com")));
        assertEquals(0, run(script("true", input)));
        String before = Files.readString(conf);
        var broken = new WebsiteCertificate.Import(pem, "-----BEGIN PRIVATE KEY-----\ninvalid\n-----END PRIVATE KEY-----");
        assertNotEquals(0, run(script("true", broken)));
        assertEquals(before, Files.readString(conf));
        assertEquals(key, Files.readString(temp.resolve("ssl/aiops-blog/key.pem")));
    }

    @Test
    void nginxFailureRestoresCertificateKeyAndConfigurationTogether() throws Exception {
        Path conf = prepare();
        Files.createDirectories(temp.resolve("ssl/aiops-blog"));
        Files.writeString(temp.resolve("ssl/aiops-blog/cert.pem"), "old certificate");
        Files.writeString(temp.resolve("ssl/aiops-blog/key.pem"), "old private key");
        assertNotEquals(0, run(script("[ \"$(cat \"$path\")\" = 'old config' ]", null)));
        assertEquals("old config", Files.readString(conf));
        assertEquals("old certificate", Files.readString(temp.resolve("ssl/aiops-blog/cert.pem")));
        assertEquals("old private key", Files.readString(temp.resolve("ssl/aiops-blog/key.pem")));
    }
    private Path prepare() throws Exception {
        Files.createDirectories(temp.resolve("conf.d"));
        Path conf = temp.resolve("conf.d/aiops-blog.conf"); Files.writeString(conf, "old config"); return conf;
    }
    private String script(String test, WebsiteCertificate.Import input) {
        var spec = new WebsiteConfig.Spec("blog", List.of("example.com"), "static", "/var/www/blog", "", 443, true);
        return "flock() { :; }\n" + WebsiteCertificate.script("blog", WebsiteConfig.configPath("blog"),
            WebsiteConfig.build(spec), test, List.of("example.com"), input).replace("/etc/nginx", temp.toString().replace('\\', '/'));
    }
    private int run(String script) throws Exception {
        Path bash = Path.of(java.io.File.separatorChar == '\\' ? System.getenv("ProgramFiles") + "/Git/bin/bash.exe" : "/bin/bash");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(bash));
        Path file = temp.resolve("run.sh"); Files.writeString(file, script);
        var builder = new ProcessBuilder(bash.toString(), file.toString()).redirectErrorStream(true).redirectOutput(temp.resolve("output.log").toFile());
        builder.environment().put("MSYS_NO_PATHCONV", "1");
        var p = builder.start();
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        return p.exitValue();
    }
    private String output() { try { return Files.readString(temp.resolve("output.log")); } catch (Exception e) { return "读取执行日志失败"; } }
}
