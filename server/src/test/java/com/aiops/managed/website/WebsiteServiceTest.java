package com.aiops.managed.website;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点探测输出的解析、参数校验，以及真正发给目标机的写命令长什么样。
 *
 * <p>写命令的断言看两件事：① 目标路径永远是 {@code conf.d/aiops-*.conf}；
 * ② 配置正文经 base64 传入，命令里不出现用户原文 —— 否则域名/路径里带个引号
 * 就能改写整条 shell。
 */
@ExtendWith(MockitoExtension.class)
class WebsiteServiceTest {

    @Mock ManagedExecutor exec;
    @Mock WebsiteRepo repo;

    private static Host host() {
        Host h = new Host();
        h.setId(7L);
        h.setName("web-01");
        return h;
    }

    private static final String PROBE_OUTPUT = String.join("\n",
        "@@NGINX_BIN", "/usr/sbin/nginx",
        "@@NGINX_VER", "nginx version: nginx/1.24.0 (Ubuntu)",
        "@@NGINX_CTR", "",
        "@@NGINX_CTR_RUN", "",
        "@@NGINX_CTR_VER", "",
        "@@NGINX_CTR_MOUNTS", "",
        "@@NGINX_ACTIVE", "active",
        "@@CONF_DIR", "yes",
        "@@FILES",
        "@@FILE /etc/nginx/conf.d/aiops-blog.conf",
        "# aiops-managed —— 本文件由智维平台生成",
        "server {",
        "    listen 80;",
        "    server_name example.com www.example.com;",
        "    root  /var/www/blog;",
        "}",
        "@@FILE /etc/nginx/conf.d/aiops-api.conf.disabled",
        "server {",
        "    listen 8080;",
        "    server_name api.example.com;",
        "    location / {",
        "        proxy_pass http://127.0.0.1:9000;",
        "    }",
        "}",
        "@@FILE /etc/nginx/conf.d/default.conf",
        "server { listen 80 default_server; }",
        "@@WEBSITE_PROBE_COMPLETE", "");

    @BeforeEach
    void setUp() {
        lenient().when(exec.require(anyLong(), anyString())).thenReturn(host());
    }

    private WebsiteService service() {
        return new WebsiteService(exec, repo);
    }

    /** 写命令里的配置正文是 base64；解出来才能断言生成器的实际输出。 */
    private static String decodedConfig(String command) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("'([A-Za-z0-9+/=]{40,})'").matcher(command);
        if (!m.find()) {
            throw new AssertionError("命令里没有找到 base64 配置正文：" + command);
        }
        return new String(Base64.getDecoder().decode(m.group(1)),
            java.nio.charset.StandardCharsets.UTF_8);
    }

    // ---------------- 探测解析 ----------------

    @Test
    void parsesProbeIntoSites() {
        WebsiteModels.State st = service().parseState(host(), PROBE_OUTPUT);
        assertEquals(7L, st.hostId());
        assertEquals("web-01", st.hostName());
        assertTrue(st.nginxInstalled());
        assertTrue(st.nginxRunning());
        assertTrue(st.configDirPresent());
        assertTrue(st.nginxVersion().contains("1.24.0"));
        assertEquals("", st.note());

        assertEquals(2, st.sites().size(), "只列平台建的站点，主机自带的 default.conf 不显示");

        WebsiteModels.Site blog = st.sites().get(0);
        assertEquals("blog", blog.name());
        assertEquals(List.of("example.com", "www.example.com"), blog.domains());
        assertEquals("static", blog.type());
        assertEquals("/var/www/blog", blog.rootPath());
        assertTrue(blog.enabled());
        assertTrue(blog.managed());

        WebsiteModels.Site api = st.sites().get(1);
        assertEquals("api", api.name());
        assertEquals("proxy", api.type());
        assertEquals("127.0.0.1:9000", api.upstream());
        assertEquals(8080, api.port());
        assertFalse(api.enabled(), ".conf.disabled 应识别为停用");
    }

    @Test
    void probeWithoutNginxReportsMissing() {
        WebsiteModels.State st = service().parseState(host(), String.join("\n",
            "@@NGINX_BIN", "",
            "@@NGINX_VER", "",
            "@@NGINX_CTR", "",
            "@@NGINX_CTR_RUN", "",
            "@@NGINX_CTR_VER", "",
            "@@NGINX_CTR_MOUNTS", "",
            "@@NGINX_ACTIVE", "",
            "@@CONF_DIR", "no",
            "@@FILES", ""));
        assertFalse(st.nginxInstalled());
        assertFalse(st.configDirPresent());
        assertTrue(st.sites().isEmpty());
        assertTrue(st.note().contains("未检测到 Nginx"));
    }

    @Test
    void installedButNotRunningIsNoted() {
        WebsiteModels.State st = service().parseState(host(), String.join("\n",
            "@@NGINX_BIN", "/usr/sbin/nginx",
            "@@NGINX_VER", "nginx version: nginx/1.24.0",
            "@@NGINX_CTR", "",
            "@@NGINX_CTR_RUN", "",
            "@@NGINX_CTR_VER", "",
            "@@NGINX_CTR_MOUNTS", "",
            "@@NGINX_ACTIVE", "inactive",
            "@@CONF_DIR", "yes",
            "@@FILES", ""));
        assertTrue(st.nginxInstalled());
        assertFalse(st.nginxRunning());
        assertTrue(st.note().contains("未运行"));
    }

    @Test
    void ignoresUnrelatedConfFiles() {
        // 前缀相同但文件名不是 *.conf / *.conf.disabled 的，不算平台站点
        WebsiteModels.State st = service().parseState(host(), String.join("\n",
            "@@NGINX_BIN", "/usr/sbin/nginx",
            "@@NGINX_VER", "nginx version: nginx/1.24.0",
            "@@NGINX_CTR", "",
            "@@NGINX_CTR_RUN", "",
            "@@NGINX_CTR_VER", "",
            "@@NGINX_CTR_MOUNTS", "",
            "@@NGINX_ACTIVE", "active",
            "@@CONF_DIR", "yes",
            "@@FILES",
            "@@FILE /etc/nginx/conf.d/aiops-backup.bak",
            "server { server_name x.com; }",
            "@@FILE /etc/nginx/conf.d/other.conf",
            "server { server_name y.com; }",
            ""));
        assertTrue(st.sites().isEmpty());
    }

    // ---------------- 参数校验（在连主机之前就拦住） ----------------

    @Test
    void formRejectsForbiddenRootBeforeAnySsh() {
        WebsiteModels.Form form = new WebsiteModels.Form("blog", "example.com", "static",
            "/etc", "", 80);
        assertThrows(BizException.class, () -> WebsiteService.specOf(form));
        verify(exec, never()).read(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void formRejectsPublicUpstream() {
        WebsiteModels.Form form = new WebsiteModels.Form("api", "api.example.com", "proxy",
            "", "8.8.8.8:53", 80);
        assertThrows(BizException.class, () -> WebsiteService.specOf(form));
    }

    @Test
    void formRejectsBadNameAndPort() {
        assertThrows(BizException.class, () -> WebsiteService.specOf(
            new WebsiteModels.Form("blog;id", "example.com", "static", "/var/www/blog", "", 80)));
        assertThrows(BizException.class, () -> WebsiteService.specOf(
            new WebsiteModels.Form("blog", "example.com", "static", "/var/www/blog", "", 0)));
        assertThrows(BizException.class, () -> WebsiteService.specOf(
            new WebsiteModels.Form("blog", "example.com", "static", "/var/www/blog", "", null)));
        assertThrows(BizException.class, () -> WebsiteService.specOf(
            new WebsiteModels.Form("blog", "example.com", "static", "/var/www/blog", "", 70000)));
    }

    @Test
    void specOfBuildsBothTypes() {
        WebsiteConfig.Spec st = WebsiteService.specOf(new WebsiteModels.Form(
            "blog", "Example.com, www.example.com", "static", "/var/www/blog/", null, 80));
        assertEquals("blog", st.name());
        assertEquals(List.of("example.com", "www.example.com"), st.domains());
        assertEquals("/var/www/blog", st.rootPath());
        assertTrue(st.upstream().isEmpty());
        assertFalse(st.ssl(), "建站时默认不启用证书");

        WebsiteConfig.Spec px = WebsiteService.specOf(new WebsiteModels.Form(
            "api", "api.example.com", "proxy", null, "127.0.0.1:8080", 8080));
        assertEquals("127.0.0.1:8080", px.upstream());
        assertTrue(px.rootPath().isEmpty());
        assertEquals(8080, px.port());
    }

    // ---------------- 写命令 ----------------

    @Test
    void createWritesOnlyManagedFileAndValidatesWithNginx() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");
        when(repo.findByHostIdAndName(anyLong(), anyString())).thenReturn(java.util.Optional.empty());

        service().create(7L, "alice", new WebsiteModels.Form(
            "shop", "shop.example.com", "static", "/var/www/shop", "", 80));

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("创建站点 shop"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("base64 -d > \"$work/new\""), c);
        assertTrue(c.contains("set -eu") && c.contains("mv -f -- \"$work/new\" \"$path\""), c);
        assertTrue(c.contains("nginx -t"), "写完必须做语法校验");
        assertFalse(c.contains("nginx.conf"), "不能碰主配置");
        assertTrue(c.contains("mkdir -p '/var/www/shop'") || c.contains("mkdir -p /var/www/shop"),
            "静态站的根目录不存在时由平台创建");
        assertFalse(c.contains("shop.example.com"), "配置正文走 base64，命令里不应出现用户原文");
        // 正文确实在里面：解出来应等于生成器给出的配置
        String b64 = Base64.getEncoder().encodeToString(
            WebsiteConfig.build(WebsiteService.specOf(new WebsiteModels.Form(
                "shop", "shop.example.com", "static", "/var/www/shop", "", 80)))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(c.contains(b64), "命令里必须带完整配置正文");
    }

    @Test
    void createRejectsDuplicateSite() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        BizException e = assertThrows(BizException.class, () -> service().create(7L, "alice",
            new WebsiteModels.Form("blog", "blog.example.com", "static", "/var/www/blog", "", 80)));
        assertTrue(e.getMessage().contains("已有同名站点"));
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void createRejectedWhenHostHasNoNginx() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(String.join("\n", "@@NGINX_BIN", "", "@@NGINX_VER", "",
                "@@NGINX_ACTIVE", "", "@@CONF_DIR", "no", "@@FILES", "@@WEBSITE_PROBE_COMPLETE", ""));
        BizException e = assertThrows(BizException.class, () -> service().create(7L, "alice",
            new WebsiteModels.Form("shop", "shop.example.com", "static", "/var/www/shop", "", 80)));
        assertTrue(e.getMessage().contains("未检测到 Nginx"));
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void containerNginxFromAppStoreIsManageable() {
        String probe = String.join("\n",
            "@@NGINX_BIN", "",
            "@@NGINX_VER", "",
            "@@NGINX_CTR", "aiops-nginx",
            "@@NGINX_CTR_RUN", "aiops-nginx",
            "@@NGINX_CTR_VER", "nginx version: nginx/1.29.0",
            "@@NGINX_CTR_MOUNTS", "|/etc/nginx/conf.d|/etc/nginx/ssl|/var/log/nginx|/usr/share/nginx/html|",
            "@@NGINX_ACTIVE", "",
            "@@CONF_DIR", "yes",
            "@@FILES", "@@WEBSITE_PROBE_COMPLETE", "");
        WebsiteModels.State st = service().parseState(host(), probe);
        assertTrue(st.nginxInstalled(), "容器把宿主 conf.d 挂进来，就算这台主机有 nginx");
        assertTrue(st.nginxRunning());
        assertEquals("aiops-nginx", st.nginxContainer());
        assertTrue(st.nginxVersion().contains("1.29.0"));

        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn(probe);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");
        when(repo.findByHostIdAndName(anyLong(), anyString())).thenReturn(java.util.Optional.empty());
        service().create(7L, "alice",
            new WebsiteModels.Form("shop", "shop.example.com", "static", "/var/www/shop", "", 80));

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("创建站点 shop"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        assertTrue(cmd.getValue().contains("docker exec 'aiops-nginx' nginx -t"),
            "容器版要在容器里校验配置：" + cmd.getValue());
    }

    @Test
    void nginxContainerWithoutConfMountIsNotUsable() {
        WebsiteModels.State st = service().parseState(host(), String.join("\n",
            "@@NGINX_BIN", "",
            "@@NGINX_VER", "",
            "@@NGINX_CTR", "some-nginx",
            "@@NGINX_CTR_RUN", "some-nginx",
            "@@NGINX_CTR_VER", "nginx version: nginx/1.29.0",
            "@@NGINX_CTR_MOUNTS", "|/usr/share/nginx/html|",
            "@@NGINX_ACTIVE", "",
            "@@CONF_DIR", "no",
            "@@FILES", ""));
        assertFalse(st.nginxInstalled(), "没挂宿主 conf.d 的容器，平台写了它也看不到");
        assertEquals("", st.nginxContainer());
    }

    @Test
    void deleteChecksBothKnownPathsButRemovesOnlyTheObservedFile() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");
        when(repo.findByHostIdAndName(anyLong(), anyString())).thenReturn(java.util.Optional.empty());

        // 先让 state() 返回后再走删除：第二次 read 也返回同一份探测结果
        service().delete(7L, "alice", "blog");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("删除站点 blog"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("actual='/etc/nginx/conf.d/aiops-blog.conf'"), c);
        assertTrue(c.contains("other='/etc/nginx/conf.d/aiops-blog.conf.disabled'"), c);
        assertTrue(c.contains("[ -e \"$other\" ]"), c);
        assertTrue(c.indexOf("cp -a -- \"$actual\" \"$backup/config\"") < c.indexOf("rm -- \"$actual\""), c);
        assertFalse(c.contains("aiops-*.conf"), "删除不能使用通配符，避免误删其他站点");
        assertTrue(c.contains("nginx -t"), "删除后同样要校验");
    }

    @Test
    void deletingDisabledSiteRestoresItAsDisabled() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");
        when(repo.findByHostIdAndName(anyLong(), anyString())).thenReturn(java.util.Optional.empty());

        service().delete(7L, "alice", "api");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("删除站点 api"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("actual='/etc/nginx/conf.d/aiops-api.conf.disabled'"));
        assertTrue(c.contains("mv -nT -- \"$backup/config\" \"$actual\""),
            "停用中的站点删除失败时应恢复到 .conf.disabled，不能顺手启用：" + c);
    }

    @Test
    void deleteRejectsNonManagedName() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        assertThrows(BizException.class, () -> service().delete(7L, "alice", "does-not-exist"));
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void disableRenamesConfToDisabled() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");

        service().setEnabled(7L, "alice", "blog", false);

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("停用站点 blog"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("mv -f /etc/nginx/conf.d/aiops-blog.conf"
            + " /etc/nginx/conf.d/aiops-blog.conf.disabled"), c);
        assertTrue(c.contains("nginx -t"), "改名后同样要校验");
    }

    @Test
    void reloadIsSeparateAndTestsConfigFirst() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(eq(7L), eq("alice"), anyString(), eq("WEBSITE"), anyString(), anyInt()))
            .thenReturn("@@RELOADED");
        service().reload(7L, "alice");
        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("重载 nginx"), eq("WEBSITE"), cmd.capture(),
            anyInt());
        assertTrue(cmd.getValue().startsWith("nginx -t"), "先校验再重载");
        assertTrue(cmd.getValue().contains("systemctl reload nginx")
            || cmd.getValue().contains("nginx -s reload"));
    }

    @Test
    void certificateUsesSelfSignedOpensslWithoutAcme() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@OK");
        when(repo.findByHostIdAndName(anyLong(), anyString())).thenReturn(java.util.Optional.empty());

        service().certificate(7L, "alice", "blog");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(eq(7L), eq("alice"), eq("签发自签证书 blog"), eq("WEBSITE"),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("openssl req -x509"), "只做自签");
        assertTrue(c.contains("/etc/nginx/ssl/aiops-blog"));
        assertTrue(c.contains("chmod 600 \"$work/key.pem\""), "私钥不能是 644");
        assertFalse(c.contains("certbot"), "不引入 ACME 客户端");
        assertTrue(c.contains("nginx -t"));
        String decoded = decodedConfig(c);
        // 签证书只加 ssl，不改用户设定的监听端口（blog 是 80）
        assertTrue(decoded.contains("listen 80 ssl;"), "签完证书应在原端口上加 ssl：" + decoded);
        assertTrue(decoded.contains("ssl_certificate     /etc/nginx/ssl/aiops-blog/cert.pem;"));
    }

    @Test
    void detailReadsConfigAndLogsInOneRoundTrip() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(String.join("\n",
                PROBE_OUTPUT,
                ""));
        // 第一次 read 用于 state() 探测，第二次 read 才是详情合并命令
        when(exec.read(any(), anyString(), eq("读取站点详情"), anyString(), anyString()))
            .thenReturn(String.join("\n",
                "@@CONFIG",
                "server {",
                "    listen 80;",
                "    server_name example.com;",
                "}",
                "@@LOG /var/log/nginx/aiops-blog.access.log",
                "10.0.0.1 - - \"GET /\" 200",
                "@@LOG /var/log/nginx/aiops-blog.error.log",
                "nothing",
                ""));

        WebsiteModels.Detail d = service().detail(7L, "alice", "blog");
        assertEquals("blog", d.site().name());
        assertTrue(d.config().contains("server_name example.com;"));
        assertEquals(List.of("10.0.0.1 - - \"GET /\" 200"), d.accessLog());
        assertEquals(List.of("nothing"), d.errorLog());

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).read(any(), eq("alice"), eq("读取站点详情"), eq("WEBSITE"), cmd.capture());
        assertTrue(cmd.getValue().contains("cat /etc/nginx/conf.d/aiops-blog.conf"));
        assertTrue(cmd.getValue().contains("tail -n 100"));
        // 详情 = 1 次探测 + 1 次合并读取，共两次 SSH
        verify(exec, times(2)).read(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void logsTailOnlyPlatformLogFiles() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(String.join("\n",
                "@@LOG /var/log/nginx/aiops-blog.access.log",
                "10.0.0.1 - - \"GET / HTTP/1.1\" 200",
                "@@LOG /var/log/nginx/aiops-blog.error.log",
                "2026/11/13 10:00:00 [warn] something",
                ""));
        WebsiteModels.Logs logs = service().logs(7L, "alice", "blog", 20);
        assertEquals(List.of("10.0.0.1 - - \"GET / HTTP/1.1\" 200"), logs.access());
        assertEquals(List.of("2026/11/13 10:00:00 [warn] something"), logs.error());

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).read(any(), eq("alice"), eq("读取站点日志"), eq("WEBSITE"), cmd.capture());
        assertTrue(cmd.getValue().contains("/var/log/nginx/aiops-blog.access.log"));
        assertTrue(cmd.getValue().contains("tail -n 20"));
    }

    @Test
    void logsLinesIsClamped() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn("");
        service().logs(7L, "alice", "blog", 100000);
        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).read(any(), eq("alice"), eq("读取站点日志"), eq("WEBSITE"), cmd.capture());
        assertTrue(cmd.getValue().contains("tail -n 500"), "行数要有上限，避免把大日志拉回来");
    }

    @Test
    void nameMustPassManagedArgs() {
        // 名字校验在连主机之前：非法名字连一次 SSH 都不该发出去
        assertThrows(BizException.class, () -> service().delete(7L, "alice", "../../etc/passwd"));
        assertThrows(BizException.class, () -> service().setEnabled(7L, "alice", "a;b", true));
        assertThrows(BizException.class, () -> service().logs(7L, "alice", "a/b", 10));
        verify(exec, never()).read(any(), anyString(), anyString(), anyString(), anyString());
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void writeFailureSurfacesNginxError() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(PROBE_OUTPUT);
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenThrow(new BizException(500, "nginx: [emerg] invalid port in \"listen 0;\""));
        BizException e = assertThrows(BizException.class, () -> service().create(7L, "alice",
            new WebsiteModels.Form("shop", "shop.example.com", "static", "/var/www/shop", "", 80)));
        assertTrue(e.getMessage().contains("结果未确认"));
        assertTrue(e.getMessage().contains("invalid port"), "必须把 nginx 的真实报错带出去");
    }
}
