package com.aiops.managed.appstore;

import com.aiops.common.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * compose 生成器：每个内置应用的每个版本都要能生成结构正确的文件，且注入路径全部封死。
 */
class ComposeTemplateTest {

    /** 所有应用 × 所有版本都能生成合法 compose。 */
    @Test
    @DisplayName("所有内置应用的每个版本都能生成合法 compose")
    void everyVersionOfEveryAppRenders() {
        for (AppCatalog.App app : AppCatalog.CATALOG) {
            List<AppCatalog.Version> versions = AppCatalog.versionsOf(app.key());
            assertFalse(versions.isEmpty(), app.key() + " 没有登记任何版本");
            for (AppCatalog.Version v : versions) {
                Map<String, String> env = new LinkedHashMap<>();
                for (AppCatalog.EnvField f : app.envFields()) {
                    if (f.required()) {
                        env.put(f.key(), "test-value-123456");
                    }
                }
                String yaml = ComposeTemplate.render(app, v.tag(), app.defaultPort(), env);
                String image = AppCatalog.imageOf(app, v.tag());
                assertTrue(yaml.contains("services:"), app.key());
                assertTrue(yaml.contains("image: " + image), app.key() + " / " + v.tag());
                // 默认只绑回环地址：没勾「端口外部访问」时不该出现在公网网卡上
                assertTrue(yaml.contains("'127.0.0.1:"
                    + app.defaultPort() + ":" + app.containerPort() + "'"), app.key());
                assertTrue(yaml.contains("aiops-managed"), app.key());
                assertTrue(yaml.contains("container_name: 'aiops-" + app.key() + "'"), app.key());
                assertTrue(yaml.contains("version=" + v.tag()), app.key());
            }
        }
    }

    /** key 不能与别的 key 重复，也不能是非法字符（它同时是目录名与 compose 项目名）。 */
    @Test
    @DisplayName("内置清单的 key 合法且不重复")
    void catalogKeysAreValidAndUnique() {
        List<String> keys = AppCatalog.CATALOG.stream().map(AppCatalog.App::key).toList();
        assertEquals(keys.size(), keys.stream().distinct().count());
        for (String k : keys) {
            assertTrue(k.matches("^[a-z0-9][a-z0-9-]{0,31}$"), k);
            assertFalse(AppCatalog.versionsOf(k).isEmpty(), k + " 缺版本表");
        }
        assertNotNull(AppCatalog.find("nginx"));
        assertNull(AppCatalog.find("不存在"));
    }

    /** 目录里只包含已登记的运维与部署应用，且所有条目分类与默认端口均合法。 */
    @Test
    @DisplayName("清单条目分类与默认端口均合法")
    void catalogEntriesHaveValidCategoryAndPort() {
        for (AppCatalog.App app : AppCatalog.CATALOG) {
            assertTrue(app.summary().length() >= 28, app.key()+" 缺少应用介绍");
            if (AppCatalog.NAMED_DATA.contains(app.key())) {
                assertNotNull(app.dataPath());
                String compose = ComposeTemplate.render(app, AppCatalog.versionsOf(app.key()).getFirst().tag(),
                    app.defaultPort(), requiredEnvOf(app));
                assertTrue(compose.contains("zops_data:" + app.dataPath()));
                assertTrue(compose.contains("\nvolumes:\n  zops_data: {}"));
            }
            assertNotNull(app.category(), app.key() + " 缺少分类");
            assertTrue(app.defaultPort() >= 1 && app.defaultPort() <= 65535, app.key() + " 默认端口越界");
            assertTrue(app.containerPort() >= 1 && app.containerPort() <= 65535, app.key() + " 容器端口越界");
        }
    }

    @Test
    @DisplayName("端口越界被拒")
    void portOutOfRangeRejected() {
        AppCatalog.App app = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        assertThrows(BizException.class, () -> ComposeTemplate.render(app, tag, 0, Map.of()));
        assertThrows(BizException.class, () -> ComposeTemplate.render(app, tag, 65536, Map.of()));
    }

    /** 关键：tag 必须命中目录，否则等于让前端指定任意镜像。 */
    @Test
    @DisplayName("未登记的版本被拒 —— 否则等于可指定任意镜像")
    void unknownTagRejected() {
        AppCatalog.App app = AppCatalog.find("nginx");
        BizException e = assertThrows(BizException.class,
            () -> ComposeTemplate.render(app, "evil-image:latest", 8080, Map.of()));
        assertTrue(e.getMessage().contains("没有版本"));
    }

    @Test
    @DisplayName("nginx 把宿主 conf.d / 日志 / 证书目录挂进容器 —— 网站页才按主机路径管得着")
    void nginxSharesHostConfigDirWithContainer() {
        AppCatalog.App app = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        String yaml = ComposeTemplate.render(app, tag, 8080, Map.of());
        assertTrue(yaml.contains("'/etc/nginx/conf.d:/etc/nginx/conf.d'"), yaml);
        assertTrue(yaml.contains("'/var/log/nginx:/var/log/nginx'"), yaml);
        assertTrue(yaml.contains("'/etc/nginx/ssl:/etc/nginx/ssl'"), yaml);
    }

    @Test
    @DisplayName("caddy 把宿主 /etc/caddy 挂进容器并持久化 /data —— Caddy 页按主机路径管得着")
    void caddySharesHostConfigDirWithContainer() {
        AppCatalog.App app = AppCatalog.find("caddy");
        assertNotNull(app);
        String tag = AppCatalog.versionsOf("caddy").get(0).tag();
        String yaml = ComposeTemplate.render(app, tag, 8088, Map.of());
        assertTrue(yaml.contains("image: caddy:" + tag), yaml);
        assertTrue(yaml.contains("'./data:/data'"), yaml);
        assertTrue(yaml.contains("'/etc/caddy:/etc/caddy'"), yaml);
    }

    @Test
    @DisplayName("必填环境变量不能为空")
    void requiredEnvMustBeFilled() {
        AppCatalog.App mysql = AppCatalog.find("mysql");
        String tag = AppCatalog.versionsOf("mysql").get(0).tag();
        BizException e = assertThrows(BizException.class,
            () -> ComposeTemplate.render(mysql, tag, 3306, Map.of()));
        assertTrue(e.getMessage().contains("不能为空"));
    }

    @Test
    @DisplayName("目录里没声明的环境变量直接拒绝，不静默丢弃")
    void unknownEnvKeyRejected() {
        AppCatalog.App mysql = AppCatalog.find("mysql");
        String tag = AppCatalog.versionsOf("mysql").get(0).tag();
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_ROOT_PASSWORD", "secret123");
        env.put("EVIL_KEY", "x");
        BizException e = assertThrows(BizException.class,
            () -> ComposeTemplate.render(mysql, tag, 3306, env));
        assertTrue(e.getMessage().contains("不接受环境变量"));
    }

    /** 值里的换行会把 YAML 一行拆成两行，等于能往文件里注入新键。 */
    @Test
    @DisplayName("环境变量里的换行被拒")
    void newlineInValueRejected() {
        AppCatalog.App mysql = AppCatalog.find("mysql");
        String tag = AppCatalog.versionsOf("mysql").get(0).tag();
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_ROOT_PASSWORD", "abc\n    privileged: true");
        BizException e = assertThrows(BizException.class,
            () -> ComposeTemplate.render(mysql, tag, 3306, env));
        assertTrue(e.getMessage().contains("换行"));
    }

    @Test
    @DisplayName("值里的引号与特殊字符被 YAML 转义")
    void specialCharsAreQuoted() {
        assertEquals("'it''s ok'", ComposeTemplate.yamlString("it's ok"));
        assertEquals("'a: b # c {d}'", ComposeTemplate.yamlString("a: b # c {d}"));
        assertEquals("''", ComposeTemplate.yamlString(null));
    }

    @Test
    @DisplayName("可选环境变量留空时用默认值")
    void optionalEnvUsesDefault() {
        AppCatalog.App mysql = AppCatalog.find("mysql");
        String tag = AppCatalog.versionsOf("mysql").get(0).tag();
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MYSQL_ROOT_PASSWORD", "secret123");
        String yaml = ComposeTemplate.render(mysql, tag, 3306, env);
        assertTrue(yaml.contains("MYSQL_ROOT_PASSWORD: 'secret123'"), yaml);
    }

    @Test
    @DisplayName("应用目录与 compose 文件路径固定")
    void pathsAreStable() {
        assertEquals("/opt/aiops-apps/mysql", ComposeTemplate.dirOf("mysql"));
        assertEquals("/opt/aiops-apps/mysql/docker-compose.yml",
            ComposeTemplate.composeFileOf("mysql"));
    }

    /** 仓库名写死在 REPO 表里：用户只能选 tag，不能选镜像。 */
    @Test
    @DisplayName("镜像仓库名来自目录，不由用户输入决定")
    void imageRepoComesFromCatalog() {
        assertEquals("node:22-alpine",
            AppCatalog.imageOf(AppCatalog.find("nodejs"), "22-alpine"));
        assertEquals("openresty/openresty:1.27-alpine",
            AppCatalog.imageOf(AppCatalog.find("openresty"), "1.27-alpine"));
        assertEquals("redis:7-alpine",
            AppCatalog.imageOf(AppCatalog.find("redis"), "7-alpine"));
    }

    @Test
    @DisplayName("内置目录保留原应用并覆盖扩充的服务")
    void catalogMatchesAgreedList() {
        List<String> expected = List.of(
            "nginx", "caddy", "openresty", "wordpress",
            "mysql", "redis",
            "nodejs", "python", "golang", "dotnet", "java", "php",
            "jumpserver", "qlpanel", "dataease",
            "zabbix-proxy",
            "ollama", "deepseek-harness", "hermes-agent", "openclaw",
            "frps", "frpc",
            "openlist", "postgres", "mariadb", "mongo", "influxdb", "memcached", "httpd", "adminer", "phpmyadmin", "uptime-kuma", "gitea", "registry", "rabbitmq", "ddns-go",
            "jenkins", "n8n", "grafana", "prometheus", "beszel", "ntfy", "open-webui", "qdrant", "meilisearch", "nextcloud", "memos", "nocodb", "drawio", "excalidraw", "stirling-pdf", "it-tools");
        assertEquals(expected, AppCatalog.CATALOG.stream().map(AppCatalog.App::key).toList());
    }

    // ==================== 高级设置 ====================

    private static Map<String, String> requiredEnvOf(AppCatalog.App app) {
        Map<String, String> env = new LinkedHashMap<>();
        for (AppCatalog.EnvField f : app.envFields()) {
            if (f.required()) {
                env.put(f.key(), "test-value-123456");
            }
        }
        return env;
    }

    @Test
    @DisplayName("未勾选端口外部访问时，端口只绑 127.0.0.1")
    void portBindsLoopbackByDefault() {
        AppCatalog.App nginx = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        String locked = ComposeTemplate.render(nginx, tag, 8080, Map.of());
        assertTrue(locked.contains("'127.0.0.1:8080:80'"), locked);

        String open = ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "unless-stopped", 0, 0, "M"));
        assertTrue(open.contains("'8080:80'"), open);
        assertFalse(open.contains("127.0.0.1:8080"), open);
    }

    @Test
    @DisplayName("容器名可自定义，非法字符被拒")
    void containerNameIsValidated() {
        AppCatalog.App nginx = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        String yaml = ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced("my-web", true, "unless-stopped", 0, 0, "M"));
        assertTrue(yaml.contains("container_name: 'my-web'"), yaml);

        // 空格、分号、引号都不该进来：容器名会进 compose，也会被 docker 当标识
        for (String bad : List.of("my web", "web;rm", "web'x", "-leading")) {
            assertThrows(BizException.class, () -> ComposeTemplate.render(nginx, tag, 8080, Map.of(),
                new AppAdvanced(bad, true, "unless-stopped", 0, 0, "M")), bad);
        }
    }

    @Test
    @DisplayName("重启策略只接受 Docker 认的四种值")
    void restartPolicyIsWhitelisted() {
        AppCatalog.App nginx = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        for (String p : AppAdvanced.POLICIES) {
            String yaml = ComposeTemplate.render(nginx, tag, 8080, Map.of(),
                new AppAdvanced(null, true, p, 0, 0, "M"));
            assertTrue(yaml.contains("restart: " + p), p);
        }
        assertThrows(BizException.class, () -> ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "sometimes", 0, 0, "M")));
    }

    @Test
    @DisplayName("CPU 与内存上限写进 deploy.resources.limits，且都有上限校验")
    void resourceLimitsAreRendered() {
        AppCatalog.App nginx = AppCatalog.find("nginx");
        String tag = AppCatalog.versionsOf("nginx").get(0).tag();
        String yaml = ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "unless-stopped", 1.5, 2, "G"));
        assertTrue(yaml.contains("deploy:"), yaml);
        assertTrue(yaml.contains("limits:"), yaml);
        assertTrue(yaml.contains("cpus: '1.5'"), yaml);
        // 2G 归一成 2048M，避免 compose 对小数单位处理不一致
        assertTrue(yaml.contains("memory: '2048M'"), yaml);

        // 全 0 表示不限制：不该出现空的 limits 段
        String unlimited = ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "unless-stopped", 0, 0, "M"));
        assertFalse(unlimited.contains("deploy:"), unlimited);

        assertThrows(BizException.class, () -> ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "unless-stopped", 999, 0, "M")));
        assertThrows(BizException.class, () -> ComposeTemplate.render(nginx, tag, 8080, Map.of(),
            new AppAdvanced(null, true, "unless-stopped", 0, 512, "G")));
    }

    @Test
    @DisplayName("内存单位只认 M 与 G，其余按 M 处理")
    void memoryUnitIsNormalized() {
        assertEquals("512M", new AppAdvanced(null, true, "always", 0, 512, "M").memorySpec());
        assertEquals("1024M", new AppAdvanced(null, true, "always", 0, 1, "G").memorySpec());
        assertEquals("256M", new AppAdvanced(null, true, "always", 0, 256, "KB").memorySpec());
        assertNull(new AppAdvanced(null, true, "always", 0, 0, "M").memorySpec());
    }

    @Test
    @DisplayName("CPU 数值去掉多余的尾随零")
    void cpuSpecTrimsTrailingZeros() {
        assertEquals("2", new AppAdvanced(null, true, "always", 2, 0, "M").cpusSpec());
        assertEquals("1.5", new AppAdvanced(null, true, "always", 1.5, 0, "M").cpusSpec());
        assertNull(new AppAdvanced(null, true, "always", 0, 0, "M").cpusSpec());
    }

    @Test void serviceChecksUseTheConfiguredHostPortAndReadinessPath() {
        Map.of("prometheus", "/-/ready", "grafana", "/api/health", "qdrant", "/readyz",
                "meilisearch", "/health").forEach((key, path) ->
            assertTrue(AppStoreService.installScript(AppCatalog.find(key), 23001).contains("127.0.0.1:23001" + path)));
        assertTrue(ComposeTemplate.render(AppCatalog.find("ntfy"), AppCatalog.versionsOf("ntfy").getFirst().tag(),
            8091, Map.of()).contains("command: 'serve'"));
        assertThrows(BizException.class, () -> ComposeTemplate.render(AppCatalog.find("meilisearch"),
            AppCatalog.versionsOf("meilisearch").getFirst().tag(), 7700, Map.of("MEILI_MASTER_KEY", "short")));
    }
}
