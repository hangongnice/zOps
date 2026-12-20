package com.aiops.container;

import com.aiops.host.Host;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docker 输出解析：全部喂字符串，不连主机、不需要目标机真的装了 docker。
 */
class ContainerParsersTest {

    private static final String RAW = String.join("\n",
        "@@PS",
        "{\"ID\":\"a1b2c3d4e5f6\",\"Names\":\"halo\",\"Image\":\"halohub/halo:2.26\","
            + "\"State\":\"running\",\"Status\":\"Up 3 days\",\"Ports\":\"0.0.0.0:8090->8090/tcp\"}",
        "{\"ID\":\"ff00ff00ff00\",\"Names\":\"mysql\",\"Image\":\"mysql:8.4.5\","
            + "\"State\":\"exited\",\"Status\":\"Exited (0) 2 hours ago\",\"Ports\":\"3306/tcp\"}",
        "@@IMG",
        "sha256:1111|halohub/halo|2.26|512MB|3 days ago",
        "sha256:2222|<none>|<none>|120MB|2 weeks ago",
        "@@VER",
        "24.0.7",
        "");

    @Test
    void splitsCompositeOutput() {
        ContainerParsers.Sections s = ContainerParsers.split(RAW);
        assertTrue(s.ps().contains("halo"));
        assertTrue(s.images().contains("halohub/halo"));
        assertEquals("24.0.7", ContainerParsers.version(s.version()));
    }

    @Test
    void parsesContainersAndImages() {
        ContainerParsers.Sections s = ContainerParsers.split(RAW);
        List<ContainerModels.ContainerItem> cs = ContainerParsers.containers(s.ps());
        assertEquals(2, cs.size());
        assertEquals("halo", cs.get(0).name());
        assertEquals("running", cs.get(0).state());
        assertEquals("0.0.0.0:8090->8090/tcp", cs.get(0).ports());

        List<ContainerModels.ImageItem> is = ContainerParsers.images(s.images());
        assertEquals(2, is.size());
        assertEquals("halohub/halo", is.get(0).repository());
        assertEquals("<none>", is.get(1).repository());
    }

    @Test
    void countsRunningAndStopped() {
        Host h = new Host();
        h.setId(22L);
        h.setName("Debian 13");
        ContainerModels.Overview o = ContainerService.buildOverview(h, RAW);
        assertTrue(o.available());
        assertEquals(2, o.total());
        assertEquals(1, o.running());
        assertEquals(1, o.stopped());
        assertEquals(2, o.images().size());
        assertEquals("24.0.7", o.dockerVersion());
    }

    @Test
    void reportsMissingDocker() {
        String raw = "@@PS\nsh: 1: docker: command not found\n@@IMG\nsh: 1: docker: command not found\n@@VER\n";
        assertEquals("目标主机上没有安装 docker",
            ContainerParsers.unavailableReason("sh: 1: docker: command not found", ""));
        Host h = new Host();
        h.setId(1L);
        h.setName("host");
        ContainerModels.Overview o = ContainerService.buildOverview(h, raw);
        assertFalse(o.available());
        assertEquals("目标主机上没有安装 docker", o.message());
    }

    @Test
    void reportsDaemonDown() {
        String text = "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. "
            + "Is the docker daemon running?";
        assertEquals("docker 守护进程没有运行",
            ContainerParsers.unavailableReason(text, ""));
        assertNull(ContainerParsers.unavailableReason("", ""));
    }

    @Test
    void rejectsContainerIdInjection() {
        assertTrue(ContainerParsers.isValidContainerId("a1b2c3d4e5f6"));
        assertTrue(ContainerParsers.isValidContainerId("A1B2C3"));   // 大写也允许
        assertFalse(ContainerParsers.isValidContainerId("a1b2; rm -rf /"));
        assertFalse(ContainerParsers.isValidContainerId("../../etc/passwd"));
        assertFalse(ContainerParsers.isValidContainerId(""));
        assertFalse(ContainerParsers.isValidContainerId(null));
    }

    @Test
    void emptyOutputIsNotCrash() {
        ContainerParsers.Sections s = ContainerParsers.split("");
        assertNotNull(s);
        assertEquals(0, ContainerParsers.containers(s.ps()).size());
        assertEquals(0, ContainerParsers.images(s.images()).size());
    }

    private static final String SETTING_RAW = String.join("\n",
        "@@VER", "24.0.7",
        "@@INFO", "driver=overlay2|root=/var/lib/docker|log=json-file"
            + "|cgroup=systemd|runtime=runc",
        "@@IPV6", "false",
        "@@MIRROR", "[\"https://mirror.example.com\"]",
        "@@DF", "Images|2.26GB|1.1GB", "Containers|32.77kB|0B",
        "@@DAEMON", "{\"log-driver\":\"json-file\",\"iptables\":false,\"live-restore\":true}",
        "@@SOCK", "srw-rw---- 1 root docker 0 Nov 13 10:00 /var/run/docker.sock",
        "@@END", "");

    @Test
    void parsesDaemonSetting() {
        ContainerModels.DaemonSetting s = ContainerService.parseSetting(SETTING_RAW);
        assertTrue(s.available());
        assertEquals("24.0.7", s.version());
        assertEquals("overlay2", s.storageDriver());
        assertEquals("/var/lib/docker", s.dataRoot());
        assertEquals("json-file", s.loggingDriver());
        assertEquals("systemd", s.cgroupDriver());
        assertEquals("false", s.ipv6());
        assertEquals("runc", s.defaultRuntime());
        assertEquals(List.of("https://mirror.example.com"), s.mirrors());
        assertEquals(2, s.disk().size());
        assertEquals("Images", s.disk().get(0).type());
        assertNotNull(s.daemonJson());
        assertNull(s.daemonJsonReason());
        assertEquals(Boolean.FALSE, s.iptables());
        assertEquals(Boolean.TRUE, s.liveRestore());
        assertEquals("/var/run/docker.sock", s.socketPath());
        assertTrue(s.socketExists());
    }

    /** daemon.json 没写这两个键时必须返回 null，不能假装成 false —— 默认值两者相反。 */
    @Test
    void daemonSwitchMissingMeansUnset() {
        String raw = SETTING_RAW.replace(
            "{\"log-driver\":\"json-file\",\"iptables\":false,\"live-restore\":true}",
            "{\"log-driver\":\"json-file\"}");
        ContainerModels.DaemonSetting s = ContainerService.parseSetting(raw);
        assertNull(s.iptables());
        assertNull(s.liveRestore());
    }

    @Test
    void socketMissingIsReportedAsAbsent() {
        String raw = SETTING_RAW.replace(
            "srw-rw---- 1 root docker 0 Nov 13 10:00 /var/run/docker.sock",
            "ls: cannot access '/var/run/docker.sock': No such file or directory");
        ContainerModels.DaemonSetting s = ContainerService.parseSetting(raw);
        assertFalse(s.socketExists());
        assertNull(s.socketPath());
    }

    /**
     * docker compose ls 只支持 table / json，老代码写的 Go 模板必然解析失败。
     * 这里锁住 JSON 路径：一个项目都解析不出来就是把命令改回去了。
     */
    @Test
    void parsesComposeProjectsFromJson() {
        String json = "[{\"Name\":\"jms\",\"Status\":\"running(3)\","
            + "\"ConfigFiles\":\"/opt/jms/docker-compose.yml\"},"
            + "{\"Name\":\"halo\",\"Status\":\"exited(1)\","
            + "\"ConfigFiles\":\"/opt/halo/docker-compose.yml,/opt/halo/override.yml\"}]";
        List<ContainerModels.ComposeItem> items = ContainerParsers.composeProjects(json);
        assertEquals(2, items.size());
        assertEquals("jms", items.get(0).name());
        assertEquals("running(3)", items.get(0).status());
        assertEquals("/opt/jms/docker-compose.yml", items.get(0).configFiles());
        assertEquals("/opt/halo/docker-compose.yml,/opt/halo/override.yml", items.get(1).configFiles());
    }

    /** 命令报错时这一段是报错文本而不是 JSON，不能当成一个项目名。 */
    @Test
    void composeErrorTextYieldsNoProjects() {
        assertTrue(ContainerParsers.composeProjects(
            "format value \"{{.Name}}|{{.Status}}\" could not be parsed: parsing failed").isEmpty());
        assertTrue(ContainerParsers.composeProjects("").isEmpty());
    }

    @Test
    void daemonJsonPermissionDeniedKeepsReason() {
        String raw = SETTING_RAW.replace(
            "{\"log-driver\":\"json-file\",\"iptables\":false,\"live-restore\":true}",
            "cat: /etc/docker/daemon.json: Permission denied");
        ContainerModels.DaemonSetting s = ContainerService.parseSetting(raw);
        assertNull(s.daemonJson());
        assertNotNull(s.daemonJsonReason());
        assertTrue(s.daemonJsonReason().contains("Permission denied"));
    }

    @Test
    void settingUnavailableWhenDockerMissing() {
        String raw = String.join("\n",
            "@@VER", "bash: docker: command not found",
            "@@INFO", "", "@@IPV6", "Error: No such object: bridge",
            "@@MIRROR", "", "@@DF", "",
            "@@DAEMON", "cat: /etc/docker/daemon.json: No such file or directory",
            "@@END", "");
        ContainerModels.DaemonSetting s = ContainerService.parseSetting(raw);
        assertFalse(s.available());
        assertEquals("-", s.ipv6());
    }
}
