package com.aiops.managed.runtime;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运行环境的参数校验与命令拼装。
 *
 * <p>这里的每条「拒绝」都对应一种真实的注入写法。运行环境的写通道会跑
 * {@code apt-get install}、{@code npm install}、{@code rm -rf}，判漏一条就是
 * 目标机上的一条命令注入路径。
 */
class RuntimeServiceValidationTest {

    // ==================== 类型 ====================

    @Test
    void typeWhitelistCoversSix() {
        assertEquals(6, RuntimeService.TYPES.size());
        for (String key : new String[]{"node", "python", "java", "go", "php", "dotnet"}) {
            assertEquals(key, RuntimeService.requireType(key).key());
        }
    }

    @Test
    void unknownTypeIsRejected() {
        for (String bad : new String[]{"ruby", "NODE2", "", "node;rm -rf /", "node|id", null}) {
            assert400(() -> RuntimeService.requireType(bad), "应拒绝类型：" + bad);
        }
    }

    // ==================== 版本 ====================

    @Test
    void versionMustBeInWhitelist() {
        RuntimeService.TypeDef node = RuntimeService.requireType("node");
        assertEquals("20", RuntimeService.requireVersion(node, "20").version());
        // oneOf 不区分大小写但会归一成白名单里的写法
        assertEquals("20", RuntimeService.requireVersion(node, " 20 ").version());
    }

    @Test
    void arbitraryVersionStringsAreRejected() {
        RuntimeService.TypeDef node = RuntimeService.requireType("node");
        for (String bad : new String[]{
            "20.11.0", "latest", "lts", "18 -g", "20;id", "$(id)", "20`id`",
            "18 || true", "", null,
        }) {
            assert400(() -> RuntimeService.requireVersion(node, bad), "应拒绝版本：" + bad);
        }
    }

    @Test
    void versionNotInTypeIsRejectedEvenIfOtherTypeHasIt() {
        RuntimeService.TypeDef java = RuntimeService.requireType("java");
        assert400(() -> RuntimeService.requireVersion(java, "20"), "java 没有 20");
        RuntimeService.TypeDef go = RuntimeService.requireType("go");
        assert400(() -> RuntimeService.requireVersion(go, "17"), "go 没有 17");
    }

    // ==================== 包名 ====================

    @Test
    void npmPackageNames() {
        for (String good : new String[]{
            "lodash", "express", "@types/node", "@vue/cli", "react-dom", "socket.io", "a_b.c",
        }) {
            assertEquals(good, RuntimeService.validatePackage("node", good));
        }
        for (String bad : new String[]{
            "--registry=evil", "-g", "@types/node --registry=x", "lodash;id", "$(id)",
            "Lodash", "@@scope/x", "@SCOPE/x", "a b", "", "x".repeat(121),
            "pkg|cat", "pkg`id`", "pkg && rm -rf /",
        }) {
            assert400(() -> RuntimeService.validatePackage("node", bad), "应拒绝 npm 包：" + bad);
        }
    }

    @Test
    void pipPackageNames() {
        for (String good : new String[]{"requests", "Flask", "django-rest-framework", "a_b.c"}) {
            assertEquals(good, RuntimeService.validatePackage("python", good));
        }
        for (String bad : new String[]{
            "-r requirements.txt", "--index-url=http://evil", ".hidden", "req uests",
            "req;id", "req$(id)", "", "x".repeat(121),
        }) {
            assert400(() -> RuntimeService.validatePackage("python", bad), "应拒绝 pip 包：" + bad);
        }
    }

    @Test
    void goModulePaths() {
        assertEquals("github.com/gin-gonic/gin",
            RuntimeService.validatePackage("go", "github.com/gin-gonic/gin"));
        for (String bad : new String[]{
            "-u", "github.com/../etc/passwd", "../x", "github.com/a b", "github.com/a;id",
            "", "/absolute",
        }) {
            assert400(() -> RuntimeService.validatePackage("go", bad), "应拒绝 go 模块：" + bad);
        }
    }

    @Test
    void composerPackageNames() {
        assertEquals("monolog/monolog", RuntimeService.validatePackage("php", "monolog/monolog"));
        for (String bad : new String[]{
            "monolog", "Monolog/monolog", "a/b/c", "monolog/../x", "--dev", "",
        }) {
            assert400(() -> RuntimeService.validatePackage("php", bad), "应拒绝 composer 包：" + bad);
        }
    }

    @Test
    void unknownTypeCannotInstallPackages() {
        assert400(() -> RuntimeService.validatePackage("ruby", "rails"), "未知类型不支持依赖");
    }

    // ==================== 命令拼装 ====================

    @Test
    void installCommandUsesProbedPackageManager() {
        assertEquals(
            "export DEBIAN_FRONTEND=noninteractive; apt-get update -qq"
                + " && apt-get install -y --no-install-recommends nodejs && echo '@@OK'",
            RuntimeService.installCommand(RuntimeService.PackageManager.APT, "nodejs"));

        assertEquals("dnf install -y java-21-openjdk && echo '@@OK'",
            RuntimeService.installCommand(RuntimeService.PackageManager.DNF, "java-21-openjdk"));

        // dnf module 流：包名带冒号必须走 module install
        assertEquals("dnf module install -y nodejs:20 && echo '@@OK'",
            RuntimeService.installCommand(RuntimeService.PackageManager.DNF, "nodejs:20"));

        assertEquals("yum install -y golang && echo '@@OK'",
            RuntimeService.installCommand(RuntimeService.PackageManager.YUM, "golang"));
    }

    @Test
    void noPackageManagerIsAnExplicitError() {
        BizException e = assertThrows(BizException.class, () ->
            RuntimeService.installCommand(RuntimeService.PackageManager.NONE, "nodejs"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("apt"));
    }

    @Test
    void depsCommandQuotesPackageAndPath() {
        String cmd = RuntimeService.depsCommand("node", "/opt/aiops/runtimes/web", "lodash");
        assertTrue(cmd.contains("cd '/opt/aiops/runtimes/web'"), cmd);
        assertTrue(cmd.contains("npm install --no-audit --no-fund 'lodash'"), cmd);
        assertTrue(cmd.endsWith("echo '@@OK'"), cmd);

        String pip = RuntimeService.depsCommand("python", "/opt/aiops/runtimes/py", "requests");
        assertTrue(pip.contains("'/opt/aiops/runtimes/py/bin/pip' install 'requests'"), pip);

        String go = RuntimeService.depsCommand("go", "/opt/aiops/runtimes/g", "github.com/x/y");
        assertTrue(go.contains("go get 'github.com/x/y'"), go);

        String php = RuntimeService.depsCommand("php", "/opt/aiops/runtimes/p", "monolog/monolog");
        assertTrue(php.contains("composer require --no-interaction 'monolog/monolog'"), php);
    }

    @Test
    void depsCommandRejectsUnknownType() {
        assert400(() -> RuntimeService.depsCommand("ruby", "/opt/aiops/runtimes/x", "rails"), "未知类型不支持依赖");
    }

    @Test
    void createInstanceCommandWritesMarkerAndRefusesForeignDir() {
        RuntimeService.TypeDef node = RuntimeService.requireType("node");
        String cmd = RuntimeService.createInstanceCommand(node, "web-1", "20", "alice");
        assertTrue(cmd.contains("'/'") || cmd.contains("/opt/aiops/runtimes/web-1"), cmd);
        assertTrue(cmd.contains(".aiops-managed"), cmd);
        // 非空且没有平台标记的目录必须被拒绝
        assertTrue(cmd.contains("@@DIR_NOT_EMPTY"), cmd);
        assertTrue(cmd.contains("mkdir -p '/opt/aiops/runtimes/web-1'"), cmd);
        assertTrue(cmd.endsWith("echo '@@OK'"), cmd);
    }

    @Test
    void pythonInstanceGetsVenvInItsOwnDirectory() {
        RuntimeService.TypeDef py = RuntimeService.requireType("python");
        String cmd = RuntimeService.createInstanceCommand(py, "pyapp", "3.11", "alice");
        assertTrue(cmd.contains("python3 -m venv '/opt/aiops/runtimes/pyapp'"), cmd);
        // 依赖装进实例目录，不碰系统 Python
        assertTrue(cmd.contains("/opt/aiops/runtimes/pyapp/bin/python"), cmd);
    }

    // ==================== 探测结果解析 ====================

    @Test
    void parseReadsAllFiveRuntimes() {
        String raw = """
            @@PM
            /usr/bin/apt-get
            @@OS
            Ubuntu 22.04.4 LTS
            @@TOOLS
            /usr/bin/npm
            @@NODE
            /usr/bin/node
            v20.11.1
            @@PYTHON
            /usr/bin/python3
            Python 3.10.12
            @@JAVA
            /usr/bin/java
            openjdk version "17.0.2" 2022-01-18
            @@GO
            @@PHP
            /usr/bin/php
            PHP 8.1.2-1ubuntu2.14 (cli) (built: Aug 18 2023)
            """;
        RuntimeService.RuntimeState s = new RuntimeService(null, null).parse(host(1L, "web-01"), raw);

        assertEquals("apt", s.packageManager());
        assertEquals("Ubuntu 22.04.4 LTS", s.osName());
        assertTrue(s.hasNpm());
        assertFalse(s.hasComposer());

        assertEquals(6, s.types().size());
        RuntimeService.TypeState node = type(s, "node");
        assertTrue(node.installed());
        assertEquals("/usr/bin/node", node.path());
        assertEquals("20.11.1", node.version());

        assertEquals("3.10.12", type(s, "python").version());
        // java -version 的输出带引号，要摘出来
        assertEquals("17.0.2", type(s, "java").version());

        RuntimeService.TypeState go = type(s, "go");
        assertFalse(go.installed());
        assertEquals("", go.version());

        // 8.1.2-1ubuntu2.14 → 只取 8.1.2
        assertEquals("8.1.2", type(s, "php").version());
    }

    @Test
    void parseMarksUnsupportedDistroWithoutSilentlyFailing() {
        // 只有 yum 的老 CentOS：python 3.12 没有对应包，但 node 有
        String raw = """
            @@PM
            /usr/bin/yum
            @@OS
            CentOS Linux 7 (Core)
            @@TOOLS
            @@NODE
            @@PYTHON
            @@JAVA
            @@GO
            @@PHP
            """;
        RuntimeService.RuntimeState s = new RuntimeService(null, null).parse(host(1L, "old"), raw);
        assertEquals("yum", s.packageManager());
        RuntimeService.TypeState py = type(s, "python");
        assertFalse(py.installed());
        // yum 下 python3.12 存在（表里给了 yum 列），所以可装；go 的 yum 列也有
        assertFalse(py.installableVersions().isEmpty());
    }

    @Test
    void parseNoPackageManagerMeansNothingInstallable() {
        String raw = """
            @@PM
            @@OS
            Alpine Linux v3.19
            @@TOOLS
            @@NODE
            @@PYTHON
            @@JAVA
            @@GO
            @@PHP
            """;
        RuntimeService.RuntimeState s = new RuntimeService(null, null).parse(host(1L, "alpine"), raw);
        assertEquals("none", s.packageManager());
        assertEquals("无", s.packageManagerLabel());
        for (RuntimeService.TypeState t : s.types()) {
            assertTrue(t.installableVersions().isEmpty(), t.type());
            assertTrue(t.note().contains("apt"), t.note());
        }
    }

    @Test
    void probeCommandOnlyUsesReadOnlyCommands() {
        String cmd = RuntimeService.probeCommand();
        // 探测走只读通道，命令里只允许「查询 + 重定向」；出现任何写动作都说明拼装出了问题
        for (String dangerous : new String[]{
            "install", "rm ", "sed -i", "tee ", "mkdir", "chmod", "chown", "> /",
        }) {
            assertFalse(cmd.contains(dangerous), "探测命令不该含：" + dangerous + "\n" + cmd);
        }
        assertTrue(cmd.contains("command -v node"));
        assertTrue(cmd.contains("command -v python3"));
        assertTrue(cmd.contains("command -v java"));
        assertTrue(cmd.contains("command -v go"));
        assertTrue(cmd.contains("command -v php"));
    }

    // ==================== 版本比较 ====================

    @Test
    void sameMajorAcceptsPatchLevelInstalls() {
        assertTrue(RuntimeService.sameMajor("20.11.1", "20"));
        assertTrue(RuntimeService.sameMajor("3.11.9", "3.11"));
        assertTrue(RuntimeService.sameMajor("20", "20"));
        assertFalse(RuntimeService.sameMajor("20.11.1", "22"));
        // 不能把 200 当成 20
        assertFalse(RuntimeService.sameMajor("200.1.0", "20"));
        assertFalse(RuntimeService.sameMajor("", "20"));
        assertFalse(RuntimeService.sameMajor(null, "20"));
    }

    // ==================== 辅助 ====================

    private static RuntimeService.TypeState type(RuntimeService.RuntimeState s, String key) {
        return s.types().stream().filter(t -> t.type().equals(key)).findFirst().orElseThrow();
    }

    private static Host host(Long id, String name) {
        Host h = new Host();
        h.setId(id);
        h.setName(name);
        h.setHost("10.0.0." + id);
        h.setPort(22);
        return h;
    }

    private static void assert400(Runnable action, String msg) {
        BizException e = assertThrows(BizException.class, action::run, msg);
        assertEquals(400, e.getCode(), msg + "：" + e.getMessage());
    }
}
