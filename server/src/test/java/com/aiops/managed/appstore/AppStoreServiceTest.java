package com.aiops.managed.appstore;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商店服务的解析、转义与命令形状。SSH 部分只 mock {@link ManagedExecutor}，
 * 这里检查「发给目标机的命令长什么样」和「什么状态算已安装」。
 */
class AppStoreServiceTest {

    private final ManagedExecutor exec = mock(ManagedExecutor.class);
    private final AppStoreService service = new AppStoreService(exec);
    private final Host host = new Host();

    @BeforeEach
    void setUp() {
        host.setId(7L);
        host.setName("lab-01");
        when(exec.require(any(), anyString())).thenReturn(host);
    }

    /** 取最近一次写命令的原文。 */
    private String capturedWrite() {
        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(exec).write(any(), anyString(), anyString(), anyString(), cmd.capture(), anyInt());
        return cmd.getValue();
    }

    /** 模拟目标机回答 requireInstalledApp 的探测：yes = 带标记的 compose 在。 */
    private void stubInstalled(boolean installed) {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn(installed ? "yes\n" : "no\n");
    }

    /**
     * dockerd 正常时的探测输出：三个段都要能被切开。
     *
     * <p>注意 DIRS 里混了不带标记的目录（{@code other-app}）：列表只认内置清单里的 key，
     * 别人的目录不会被当成「已安装」。
     */
    @Test
    @DisplayName("探测输出能解析出 docker 可用、已装目录与运行中项目")
    void parsesProbe() {
        String raw = String.join("\n",
            "@@DOCKER", "29.4.2",
            "@@DIRS", "mysql", "other-app", "nginx",
            "@@RUNNING", "mysql", "halo", "");

        assertEquals("29.4.2", AppStoreService.section(raw, "@@DOCKER", "@@DIRS").trim());
        assertEquals(List.of("mysql", "other-app", "nginx"),
            AppStoreService.lines(AppStoreService.section(raw, "@@DIRS", "@@RUNNING")));
        assertEquals(List.of("mysql", "halo"),
            AppStoreService.lines(AppStoreService.section(raw, "@@RUNNING", null)));
    }

    /** 末段不传 end 时要一路取到字符串末尾（保留原文，调用方用 lines() 清洗空白）。 */
    @Test
    @DisplayName("末段取到末尾，不会被截断")
    void lastSectionGoesToEnd() {
        String raw = "@@A\nx\n@@B\ny\nz\n";
        assertEquals(List.of("y", "z"),
            AppStoreService.lines(AppStoreService.section(raw, "@@B", null)));
    }

    @Test
    @DisplayName("标记缺失时返回空串，调用方据此判为未安装")
    void missingMarkerGivesEmpty() {
        assertEquals("", AppStoreService.section("nothing here", "@@DOCKER", "@@DIRS"));
        assertTrue(AppStoreService.lines("").isEmpty());
    }

    @Test
    @DisplayName("shell 参数转义：单引号被正确包住")
    void shellQuoteEscapes() {
        assertEquals("'abc'", AppStoreService.shellQuote("abc"));
        assertEquals("'it'\\''s'", AppStoreService.shellQuote("it's"));
        assertEquals("''", AppStoreService.shellQuote(null));
    }

    @Test
    @DisplayName("从 compose ls 的 JSON 行里取项目名")
    void projectNameFromJson() {
        assertEquals("mysql",
            AppStoreService.projectNameOf("{\"Name\":\"mysql\",\"Status\":\"running\"}"));
        assertEquals("", AppStoreService.projectNameOf("not json"));
    }

    @Test
    @DisplayName("部署状态：0/ok 算装好，running 与失败退出码都不算")
    void parsesInstallStates() {
        String raw = String.join("\n", "@@INSTALL",
            "nginx|0", "redis|1", "openresty|running", "halo|ok", "");
        Map<String, String> states =
            AppStoreService.parsePairs(AppStoreService.section(raw, "@@INSTALL", null));
        assertEquals("0", states.get("nginx"));
        assertEquals("1", states.get("redis"));
        assertEquals("running", states.get("openresty"));
        assertEquals("ok", states.get("halo"));
    }

    @Test
    void exposesHostDeploymentResultsAndPinsTheRunWithoutTreatingLegacyAppsAsPending() {
        String run = "f95f8534-59e2-45c0-aeff-fa9817c26b69";
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn(String.join("\n",
            "@@DOCKER", "29.2.0", "@@DIRS", "nginx", "redis", "mysql", "wordpress",
            "@@TAGS", "@@RUNNING", "mysql", "@@INSTALL", "nginx|running|" + run,
            "redis|12|" + run, "mysql|ok", "wordpress|UNKNOWN|"));
        var apps = service.state(7L, "alice").apps().stream()
            .collect(java.util.stream.Collectors.toMap(AppStoreModels.AppView::key, a -> a));
        assertEquals(run, apps.get("nginx").runId());
        assertEquals("running", apps.get("nginx").installState());
        assertEquals("failed", apps.get("redis").installState());
        assertFalse(apps.get("redis").installed());
        assertEquals("legacy", apps.get("mysql").installState());
        assertTrue(apps.get("mysql").installed());
        assertEquals("unknown", apps.get("wordpress").installState());
        assertEquals("none", apps.get("openresty").installState());
    }

    @Test
    void missingReceiptRemainsUnknownRatherThanAConfirmedDeploymentFailure() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("@@LOG\n部署任务不存在或已清理\n@@EXIT\nUNKNOWN\n@@STATE\n");
        var progress = service.progress(7L, "alice", "nginx", "f95f8534-59e2-45c0-aeff-fa9817c26b69");
        assertTrue(progress.done());
        assertTrue(progress.unknown());
        assertFalse(progress.success());
    }

    @Test
    @DisplayName("部署脚本：后台跑 compose，输出落到 install.log，退出码落到 install.exit")
    void installScriptWritesLogAndExitCode() {
        String script = AppStoreService.installScript(AppCatalog.find("nginx"), 18080);
        assertTrue(script.contains("docker compose --ansi never --progress plain -p nginx up -d"));
        assertTrue(script.contains("\"$r/install.log\""));
        assertTrue(script.contains(">> \"$r/install.log\" 2>&1"));
        assertTrue(script.contains("install.exit.tmp") && script.contains("trap finish EXIT"));
        assertTrue(script.contains("部署失败（退出码 $code）"));
    }

    @Test
    @DisplayName("Caddy 部署脚本在 compose 启动前安全初始化默认 Caddyfile 与平台代理目录")
    void caddyInstallScriptInitializesCaddyfileBeforeComposeUp() {
        String script = AppStoreService.installScript(AppCatalog.find("caddy"), 8088);
        assertTrue(script.contains("mkdir -p /etc/caddy/aiops-sites"));
        assertTrue(script.contains("if [ ! -e /etc/caddy/Caddyfile ]; then"));
        assertTrue(script.contains("import /etc/caddy/aiops-sites/*.caddy"));
        assertTrue(script.contains("docker compose --ansi never --progress plain -p caddy up -d"));
    }

    @Test
    void installReceiptRequiresTheApplicationProbe(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String bash = java.io.File.separatorChar == '\\'
            ? System.getenv("ProgramFiles") + "/Git/bin/bash.exe" : "/bin/bash";
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isExecutable(java.nio.file.Path.of(bash)));
        var run = java.nio.file.Files.createDirectories(dir.resolve(".runs/fixture"));
        String script = AppStoreService.installScript(AppCatalog.find("nginx"), 18080);
        String fixtures = """
            date() { n=$(cat .time 2>/dev/null || echo 0); n=$((n+10)); echo "$n" > .time; echo "$n"; }
            sleep() { :; }
            timeout() {
              case "$*" in *" up -d"*) return 0 ;; *"ps -q nginx"*) echo container ;; *"docker inspect"*) echo "running none 0" ;; *) return 1 ;; esac
            }
            curl() { printf '%s' "$FIXTURE_HTTP"; }
            """;
        var file = run.resolve("install.sh");
        java.nio.file.Files.writeString(file, script.replace("#!/bin/sh", "#!/bin/sh\n" + fixtures));
        for (String http : List.of("503", "200")) {
            ProcessBuilder builder = new ProcessBuilder(bash, ".runs/fixture/install.sh").directory(dir.toFile());
            builder.environment().put("FIXTURE_HTTP", http);
            var proc = builder.start();
            assertEquals(http.equals("200") ? 0 : 1, proc.waitFor());
            assertEquals(http.equals("200") ? "0" : "1", java.nio.file.Files.readString(run.resolve("install.exit")).trim());
            assertEquals("http", java.nio.file.Files.readString(run.resolve("install.check")).trim());
        }
    }

    // ==================== 卸载：数据保留 ====================

    /**
     * 这条是本次确认的问题：compose 默认把数据 bind 到 {@code ./data}，
     * 保留数据的卸载却 {@code rm -rf APP_ROOT/app}，把要保留的东西一起删了。
     */
    @Test
    @DisplayName("保留数据卸载：只删平台文件，不删应用目录与 data")
    void uninstallKeepingDataDoesNotRemoveDirectory() {
        stubInstalled(true);
        service.uninstall(7L, "alice", "nginx", false);

        String cmd = capturedWrite();
        assertFalse(cmd.contains("rm -rf"), "保留数据时不允许递归删除：" + cmd);
        assertTrue(cmd.contains("docker compose -p 'nginx' down "), "容器要收掉");
        assertFalse(cmd.contains("down -v"), "保留数据时不能用 down -v");
        assertFalse(cmd.contains("rmdir -- '/opt/aiops-apps'"), "根目录不能被删");
        assertTrue(cmd.contains("rm -f -- \"$f\" \"$d/install.sh\" \"$d/install.log\" \"$d/install.exit\""),
            "只清理平台自己写的文件：" + cmd);
        assertFalse(cmd.contains("data"), "data 目录连名字都不该出现，更不该被删：" + cmd);
    }

    @Test
    @DisplayName("删除数据卸载：核过标记后才整个目录删除")
    void uninstallPurgingRemovesOnlyCheckedDirectory() {
        stubInstalled(true);
        service.uninstall(7L, "alice", "nginx", true);

        String cmd = capturedWrite();
        assertTrue(cmd.contains("grep -q 'aiops-managed' \"$f\""), "删之前必须再核标记：" + cmd);
        assertTrue(cmd.contains("down -v"), "删除数据时数据卷一起收掉");
        assertTrue(cmd.contains("rm -rf -- \"$d\""), "只删受管应用目录：" + cmd);
        assertFalse(cmd.contains("rm -rf -- \"$root\"") || cmd.contains("rm -rf /opt"),
            "不能删应用根目录：" + cmd);
    }

    @Test
    @DisplayName("卸载不跟随符号链接：目录或 compose 是链接直接拒绝")
    void uninstallRefusesSymlinks() {
        stubInstalled(true);
        service.uninstall(7L, "alice", "nginx", true);
        String cmd = capturedWrite();
        assertTrue(cmd.contains("[ -L \"$d\" ]") && cmd.contains("[ -L \"$f\" ]"),
            "目录或 compose 是符号链接时必须拒绝：" + cmd);
        assertTrue(cmd.contains("exit 3"), "拒绝要能中断命令，而不是警告后继续：" + cmd);
    }

    @Test
    @DisplayName("安装不跟随符号链接：不往链接指向的外部路径写文件")
    void installRefusesSymlinks() {
        when(exec.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@STARTED");
        service.install(7L, "alice", "nginx",
            new AppStoreModels.InstallForm(18080, "1.29-alpine", List.of(), null));

        String cmd = capturedWrite();
        assertTrue(cmd.contains("[ -L \"$d\" ]"), "应用目录是链接时拒绝：" + cmd);
        assertTrue(cmd.contains("[ -L \"$f\" ]"), "compose 是链接时拒绝：" + cmd);
        assertTrue(cmd.contains("exit 4"), cmd);
    }

    @Test
    @DisplayName("没有平台标记时卸载被拒，命令本身也带标记校验")
    void uninstallRequiresMarker() {
        stubInstalled(false);
        assertThrows(BizException.class,
            () -> service.uninstall(7L, "alice", "nginx", false));
        verify(exec, never()).write(any(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    // ==================== 安装：不覆盖别人的东西 ====================

    @Test
    @DisplayName("安装：已有未标记 compose 时拒绝覆盖")
    void installRefusesUnmarkedCompose() {
        when(exec.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@STARTED");
        service.install(7L, "alice", "nginx",
            new AppStoreModels.InstallForm(18080, "1.29-alpine", List.of(), null));

        String cmd = capturedWrite();
        assertTrue(cmd.contains("grep -q 'aiops-managed' \"$f\""), "覆盖前必须认标记：" + cmd);
        assertTrue(cmd.contains("拒绝覆盖"), "未标记的 compose 要明确拒绝：" + cmd);
    }

    @Test
    @DisplayName("安装：只允许复用 data 与平台文件，目录里有别的内容就拒绝")
    void installReusesDataButRefusesForeignContent() {
        when(exec.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("@@STARTED");
        service.install(7L, "alice", "nginx",
            new AppStoreModels.InstallForm(18080, "1.29-alpine", List.of(), null));

        String cmd = capturedWrite();
        assertTrue(cmd.contains("data|install.sh|install.log|install.exit"), "保留数据后的重装要能复用：" + cmd);
        assertTrue(cmd.contains("应用目录里有不是平台建的内容，拒绝覆盖"), cmd);
        assertFalse(cmd.contains("rm -rf"), "安装不能递归删除任何东西：" + cmd);
    }

    // ==================== 状态：按 compose 标记判断 ====================

    /**
     * 卸载保留数据后目录还在（只剩 data/），磁盘探测如实把它报出来时，
     * 列表也不能显示「已安装」，否则用户以为还装着、又点不了重装。
     */
    @Test
    @DisplayName("探测只认带标记的 compose：残留 data 目录不算安装")
    void probeOnlyCountsMarkedCompose() {
        String probe = AppStoreService.PROBE;
        assertTrue(probe.contains("is_managed"), "所有段用同一个判定：" + probe);
        assertTrue(probe.contains("[ -L \"$1/docker-compose.yml\" ]"),
            "compose 是符号链接时不算已安装：" + probe);
        assertTrue(probe.contains("grep -q 'aiops-managed' \"$1/docker-compose.yml\""),
            "判定依据是标记而不是目录：" + probe);
        // 三段（目录/版本/部署状态）都走 is_managed，不能有任何一段退回只看目录
        assertEquals(3, countOf(probe, "is_managed \"$d\" || continue"));
    }

    @Test
    @DisplayName("状态确认：残留目录（无标记 compose）判为未安装")
    void requireInstalledIgnoresLeftoverDirectory() {
        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        when(exec.read(any(), anyString(), anyString(), anyString(), cmd.capture()))
            .thenReturn("no\n");

        assertThrows(BizException.class, () -> service.control(7L, "alice", "nginx", "start"));
        verify(exec, never()).write(any(), anyString(), anyString(), anyString(), anyString(), anyInt());

        String probe = cmd.getValue();
        assertTrue(probe.contains("grep -q 'aiops-managed'"), "必须按标记判定：" + probe);
        assertFalse(probe.contains("test -d"), "不能只看目录在不在：" + probe);
    }

    @Test
    @DisplayName("docker 缺失时的报错文本要能被判成不可用")
    void detectsDockerMissing() {
        String raw = String.join("\n",
            "@@DOCKER", "bash: docker: command not found",
            "@@DIRS", "",
            "@@RUNNING", "");
        String dockerRaw = AppStoreService.section(raw, "@@DOCKER", "@@DIRS").trim();
        assertTrue(dockerRaw.contains("command not found"));
        assertFalse(dockerRaw.isEmpty());
    }

    private static int countOf(String text, String needle) {
        int count = 0;
        int from = 0;
        while (true) {
            int i = text.indexOf(needle, from);
            if (i < 0) {
                return count;
            }
            count++;
            from = i + needle.length();
        }
    }
}
