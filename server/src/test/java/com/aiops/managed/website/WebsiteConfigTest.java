package com.aiops.managed.website;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * nginx 配置生成与参数校验。
 *
 * <p>这是本模块唯一不能出错的地方：配置写错，同一台机器上的所有站点一起挂。
 * 所以这里对生成结果逐行断言，而不是"包含某个子串就算过"。
 */
class WebsiteConfigTest {

    private static WebsiteConfig.Spec staticSpec() {
        return new WebsiteConfig.Spec("blog", List.of("example.com", "www.example.com"),
            "static", "/var/www/blog", "", 80, false);
    }

    private static WebsiteConfig.Spec proxySpec() {
        return new WebsiteConfig.Spec("api", List.of("api.example.com"),
            "proxy", "", "127.0.0.1:8080", 80, false);
    }

    @Test
    void buildsStaticSiteConfigExactly() {
        String cfg = WebsiteConfig.build(staticSpec());
        String[] lines = cfg.split("\n");

        assertTrue(lines[0].startsWith("# aiops-managed"), "首行必须是平台标记，供人工识别归属");
        assertEquals("server {", lines[1]);
        assertEquals("    listen 80;", lines[2]);
        assertEquals("    server_name example.com www.example.com;", lines[3]);
        assertTrue(cfg.contains("access_log /var/log/nginx/aiops-blog.access.log;"));
        assertTrue(cfg.contains("error_log  /var/log/nginx/aiops-blog.error.log;"));
        assertTrue(cfg.contains("    root  /var/www/blog;"));
        assertTrue(cfg.contains("index index.html index.htm;"));
        assertTrue(cfg.contains("try_files $uri $uri/ =404;"));
        assertFalse(cfg.contains("proxy_pass"), "静态站点不应出现反代指令");
        assertFalse(cfg.contains("ssl_certificate"), "未启用证书时不应出现 ssl 指令");
        assertTrue(cfg.endsWith("}\n"), "配置必须以一个闭合大括号加换行结束");
        assertEquals(1, cfg.split("server \\{", -1).length - 1, "只能有一个 server 块");
    }

    @Test
    void buildsProxyConfigWithForwardedHeaders() {
        String cfg = WebsiteConfig.build(proxySpec());
        assertTrue(cfg.contains("proxy_pass http://127.0.0.1:8080;"));
        assertTrue(cfg.contains("proxy_http_version 1.1;"));
        assertTrue(cfg.contains("proxy_set_header Host $host;"));
        assertTrue(cfg.contains("proxy_set_header X-Real-IP $remote_addr;"));
        assertTrue(cfg.contains("proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;"));
        assertTrue(cfg.contains("proxy_set_header X-Forwarded-Proto $scheme;"));
        assertFalse(cfg.contains("root  "), "反代站点不应写 root");
    }

    @Test
    void sslConfigPointsAtPlatformCertDir() {
        WebsiteConfig.Spec spec = new WebsiteConfig.Spec("blog", List.of("example.com"),
            "static", "/var/www/blog", "", 443, true);
        String cfg = WebsiteConfig.build(spec);
        assertTrue(cfg.contains("listen 443 ssl;"));
        assertTrue(cfg.contains("ssl_certificate     /etc/nginx/ssl/aiops-blog/cert.pem;"));
        assertTrue(cfg.contains("ssl_certificate_key /etc/nginx/ssl/aiops-blog/key.pem;"));
        assertTrue(cfg.contains("ssl_protocols TLSv1.2 TLSv1.3;"));
    }

    @Test
    void configNeverTouchesMainNginxConf() {
        for (WebsiteConfig.Spec spec : List.of(staticSpec(), proxySpec())) {
            String path = WebsiteConfig.configPath(spec.name());
            assertTrue(path.startsWith("/etc/nginx/conf.d/aiops-"), "只允许写 conf.d 下的托管文件：" + path);
            assertFalse(path.contains("nginx.conf"), "绝不能指向主配置");
        }
    }

    // ---------------- 路径越权 ----------------

    @Test
    void rejectsForbiddenSiteRoots() {
        for (String bad : new String[]{
            "/", "/etc", "/etc/nginx", "/etc/nginx/conf.d", "/boot", "/boot/grub",
            "/dev", "/dev/shm", "/proc", "/proc/1", "/sys", "/sys/class", "/root",
            "/root/.ssh", "/etc/../etc", "var/www", "/var/www;id", "/var/www$(id)",
        }) {
            assertThrows(BizException.class, () -> WebsiteConfig.siteRoot(bad), "应拒绝根目录：" + bad);
        }
    }

    @Test
    void acceptsNormalSiteRoots() {
        assertEquals("/var/www/blog", WebsiteConfig.siteRoot("/var/www/blog"));
        assertEquals("/var/www/blog", WebsiteConfig.siteRoot("/var/www/blog/"));
        assertEquals("/data/site", WebsiteConfig.siteRoot("/data/site"));
        // /etcetera 不是 /etc 的子目录，不能被前缀匹配误伤
        assertEquals("/etcetera", WebsiteConfig.siteRoot("/etcetera"));
        assertEquals("/rootfs/www", WebsiteConfig.siteRoot("/rootfs/www"));
    }

    // ---------------- 上游地址 / SSRF ----------------

    @Test
    void acceptsPrivateUpstreams() {
        assertEquals("127.0.0.1:8080", WebsiteConfig.upstream("127.0.0.1:8080"));
        assertEquals("10.0.0.5:80", WebsiteConfig.upstream("10.0.0.5:80"));
        assertEquals("172.16.3.9:3000", WebsiteConfig.upstream("172.16.3.9:3000"));
        assertEquals("172.31.255.254:65535", WebsiteConfig.upstream("172.31.255.254:65535"));
        assertEquals("192.168.1.10:9000", WebsiteConfig.upstream("192.168.1.10:9000"));
        assertEquals("localhost:8080", WebsiteConfig.upstream("LOCALHOST:8080"));
        assertEquals("redis:6379", WebsiteConfig.upstream("redis:6379"));
        assertEquals("db.internal:5432", WebsiteConfig.upstream("db.internal:5432"));
        assertEquals("app.lan:80", WebsiteConfig.upstream("app.lan:80"));
    }

    @Test
    void rejectsPublicAndNonHttpUpstreams() {
        for (String bad : new String[]{
            "8.8.8.8:53",                 // 公网 IP
            "1.1.1.1:80",
            "172.32.0.1:80",              // 172.16-31 之外
            "172.15.0.1:80",
            "example.com:80",             // 公网域名无法保证指向内网
            "www.baidu.com:443",
            "file:///etc/passwd",         // 非 http 协议
            "http://127.0.0.1:8080",      // 带协议
            "127.0.0.1:8080/admin",       // 带路径
            "127.0.0.1",                  // 没有端口
            "127.0.0.1:",                 // 端口为空
            ":8080",                      // 没有主机
            "127.0.0.1:0",
            "127.0.0.1:70000",
            "127.0.0.1:abc",
            "user@127.0.0.1:80",
            "127.0.0.1:80 8.8.8.8:80",
            "",
        }) {
            assertThrows(BizException.class, () -> WebsiteConfig.upstream(bad), "应拒绝上游：" + bad);
        }
    }

    @Test
    void privateIpv4Boundaries() {
        assertTrue(WebsiteConfig.isPrivateIpv4("127.0.0.1"));
        assertTrue(WebsiteConfig.isPrivateIpv4("10.255.255.255"));
        assertTrue(WebsiteConfig.isPrivateIpv4("172.16.0.1"));
        assertTrue(WebsiteConfig.isPrivateIpv4("172.31.0.1"));
        assertTrue(WebsiteConfig.isPrivateIpv4("192.168.0.1"));
        assertFalse(WebsiteConfig.isPrivateIpv4("172.15.0.1"));
        assertFalse(WebsiteConfig.isPrivateIpv4("172.32.0.1"));
        assertFalse(WebsiteConfig.isPrivateIpv4("11.0.0.1"));
        assertFalse(WebsiteConfig.isPrivateIpv4("192.169.0.1"));
        assertFalse(WebsiteConfig.isPrivateIpv4("8.8.8.8"));
        assertFalse(WebsiteConfig.isPrivateIpv4("999.1.1.1"));
    }

    // ---------------- 域名 ----------------

    @Test
    void parsesDomainList() {
        assertEquals(List.of("a.com", "b.com"),
            WebsiteConfig.domains("A.com, B.com"));
        assertEquals(List.of("a.com", "b.com"),
            WebsiteConfig.domains("a.com，b.com"), "中文逗号也要能分隔");
        assertEquals(List.of("a.com"), WebsiteConfig.domains("a.com，a.com"), "重复域名去重");
        assertEquals(List.of("*.example.com"), WebsiteConfig.domains("*.example.com"));
    }

    @Test
    void rejectsBadDomainLists() {
        assertThrows(BizException.class, () -> WebsiteConfig.domains(""));
        assertThrows(BizException.class, () -> WebsiteConfig.domains(null));
        assertThrows(BizException.class, () -> WebsiteConfig.domains("a.com, not a domain"));
        assertThrows(BizException.class, () -> WebsiteConfig.domains("a.com;id"));
        assertThrows(BizException.class,
            () -> WebsiteConfig.domains("a.com,b.com,c.com,d.com,e.com,f.com,g.com,h.com,i.com,j.com,k.com"));
    }

    @Test
    void siteTypeIsWhitelisted() {
        assertEquals("static", WebsiteConfig.siteType("STATIC"));
        assertEquals("proxy", WebsiteConfig.siteType("proxy"));
        assertThrows(BizException.class, () -> WebsiteConfig.siteType("php"));
        assertThrows(BizException.class, () -> WebsiteConfig.siteType(null));
    }

    // ---------------- 解析 ----------------

    @Test
    void parsesGeneratedConfigBack() {
        String cfg = WebsiteConfig.build(proxySpec());
        WebsiteConfig.Parsed p = WebsiteConfig.parse("api", cfg, true);
        assertEquals("api", p.name());
        assertEquals(List.of("api.example.com"), p.domains());
        assertEquals("proxy", p.type());
        assertEquals("127.0.0.1:8080", p.upstream());
        assertEquals(80, p.port());
        assertFalse(p.ssl());
        assertTrue(p.enabled());
    }

    @Test
    void parsesSslAndStaticConfig() {
        WebsiteConfig.Spec spec = new WebsiteConfig.Spec("blog", List.of("example.com"),
            "static", "/var/www/blog", "", 443, true);
        WebsiteConfig.Parsed p = WebsiteConfig.parse("blog", WebsiteConfig.build(spec), false);
        assertEquals(List.of("example.com"), p.domains());
        assertEquals("static", p.type());
        assertEquals("/var/www/blog", p.rootPath());
        assertEquals(443, p.port());
        assertTrue(p.ssl());
        assertFalse(p.enabled());
    }

    @Test
    void parseSurvivesHandEditedFile() {
        // 手工改坏的配置：解析不出来也不能抛异常，名称与启停状态仍以文件为准
        WebsiteConfig.Parsed p = WebsiteConfig.parse("weird", "这不是 nginx 配置\n", true);
        assertEquals("weird", p.name());
        assertTrue(p.domains().isEmpty());
        assertEquals(80, p.port());
    }
}
