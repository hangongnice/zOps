package com.aiops.managed;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 参数校验是写通道的最后一关。
 *
 * <p>这里的每一条「拒绝」用例都对应一种真实的注入写法 —— 少一条，
 * 就等于在目标机上多一条命令注入路径。
 */
class ManagedArgsTest {

    // ---------------- 资源名 ----------------

    @Test
    void acceptsNormalNames() {
        assertEquals("site-1", ManagedArgs.name("site-1", "名称"));
        assertEquals("my_app.v2", ManagedArgs.name("my_app.v2", "名称"));
        assertEquals("A1", ManagedArgs.name("A1", "名称"));
    }

    @Test
    void rejectsNamesWithShellMetachars() {
        for (String bad : new String[]{
            "site;rm -rf /", "site|cat /etc/passwd", "site$(id)", "site`id`",
            "site name", "site/../etc", "-leading-dash", "", "a".repeat(65),
        }) {
            assertThrows(BizException.class, () -> ManagedArgs.name(bad, "名称"), "应拒绝：" + bad);
        }
    }

    // ---------------- 域名 ----------------

    @Test
    void acceptsDomains() {
        assertEquals("example.com", ManagedArgs.domain("Example.COM"));
        assertEquals("a.b.example.com", ManagedArgs.domain("a.b.example.com"));
        assertEquals("*.example.com", ManagedArgs.domain("*.example.com"));
    }

    @Test
    void rejectsBadDomains() {
        for (String bad : new String[]{
            "example", "example..com", "-example.com", "example.com/path",
            "example.com;id", "http://example.com", "",
        }) {
            assertThrows(BizException.class, () -> ManagedArgs.domain(bad), "应拒绝：" + bad);
        }
    }

    // ---------------- 路径 ----------------

    @Test
    void acceptsAbsolutePaths() {
        assertEquals("/var/www/site", ManagedArgs.absPath("/var/www/site", "目录"));
        // 重复斜杠会被收敛
        assertEquals("/var/www/site", ManagedArgs.absPath("/var//www/site", "目录"));
    }

    @Test
    void rejectsPathTraversalAndMetachars() {
        for (String bad : new String[]{
            "/var/www/../../etc", "var/www", "/var/www;id", "/var/www$(id)",
            "/var/www with space", "/var/www\necho hi", "",
        }) {
            assertThrows(BizException.class, () -> ManagedArgs.absPath(bad, "目录"), "应拒绝：" + bad);
        }
    }

    @Test
    void mountPointRejectsAtAndPlus() {
        assertEquals("/data", ManagedArgs.mountPoint("/data"));
        assertEquals("/data", ManagedArgs.mountPoint("/data/"));
        assertThrows(BizException.class, () -> ManagedArgs.mountPoint("/data+1"));
        assertThrows(BizException.class, () -> ManagedArgs.mountPoint("/data@host"));
    }

    // ---------------- 端口 ----------------

    @Test
    void portRange() {
        assertEquals(22, ManagedArgs.port(22, "端口"));
        assertEquals(65535, ManagedArgs.port(65535, "端口"));
        assertThrows(BizException.class, () -> ManagedArgs.port(0, "端口"));
        assertThrows(BizException.class, () -> ManagedArgs.port(65536, "端口"));
        assertThrows(BizException.class, () -> ManagedArgs.port(null, "端口"));
    }

    // ---------------- shell 引号 ----------------

    @Test
    void quoteNeutralizesInjection() {
        assertEquals("'hello'", ManagedArgs.quote("hello"));
        // 单引号会被转义成 '\''，整个值仍然只是一个参数
        assertEquals("'a'\\''b'", ManagedArgs.quote("a'b"));
        assertEquals("'$(id)'", ManagedArgs.quote("$(id)"));
        assertEquals("'; rm -rf /'", ManagedArgs.quote("; rm -rf /"));
    }

    @Test
    void quoteHandlesEmptyAndNull() {
        assertEquals("''", ManagedArgs.quote(""));
        assertEquals("''", ManagedArgs.quote(null));
    }

    // ---------------- 枚举 ----------------

    @Test
    void oneOfIsCaseInsensitiveAndRejects() {
        assertEquals("yes", ManagedArgs.oneOf("YES", "开关", "yes", "no"));
        assertThrows(BizException.class, () -> ManagedArgs.oneOf("maybe", "开关", "yes", "no"));
        assertThrows(BizException.class, () -> ManagedArgs.oneOf(null, "开关", "yes", "no"));
    }

    // ---------------- 块设备 ----------------

    @Test
    void blockDeviceAcceptsWholeDisksOnly() {
        assertEquals("/dev/sdb", ManagedArgs.blockDevice("/dev/sdb"));
        assertEquals("/dev/nvme0n1", ManagedArgs.blockDevice("/dev/nvme0n1"));
        assertEquals("/dev/vda", ManagedArgs.blockDevice("/dev/vda"));
        assertEquals("/dev/xvdb", ManagedArgs.blockDevice("/dev/xvdb"));
        assertEquals("/dev/mmcblk0", ManagedArgs.blockDevice("/dev/mmcblk0"));
    }

    @Test
    void blockDeviceRejectsPartitionsAndInjection() {
        for (String bad : new String[]{
            "/dev/sdb1",            // 分区名不是整盘
            "/dev/sda;mkfs /dev/sdb",
            "/dev/sda /dev/sdb",
            "/dev/../etc/passwd",
            "sdb",
            "/dev/mapper/vg0-lv0",
            "",
        }) {
            assertThrows(BizException.class, () -> ManagedArgs.blockDevice(bad), "应拒绝：" + bad);
        }
    }

    // ---------------- 单行文本 ----------------

    @Test
    void lineStripsNewlinesAndLimitsLength() {
        assertEquals("a b", ManagedArgs.line("a\nb", "说明", 10));
        assertEquals("a b", ManagedArgs.line("a\tb", "说明", 10));
        assertEquals("", ManagedArgs.line(null, "说明", 10));
        assertThrows(BizException.class, () -> ManagedArgs.line("x".repeat(11), "说明", 10));
    }
}
