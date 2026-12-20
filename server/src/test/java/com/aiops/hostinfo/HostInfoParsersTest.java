package com.aiops.hostinfo;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 进程与磁盘输出解析：喂字符串，不连主机。 */
class HostInfoParsersTest {

    private static final String RAW = String.join("\n",
        "@@PS",
        "    1     0 root  0.0  0.1  12345 Ss  3600 systemd /sbin/init splash",
        "   42     1 www   1.5  2.3 456789 S   1200 nginx nginx: worker process",
        "  900     1 root 12.3  0.5   8192 R      5 sshd sshd: root@pts/0",
        "@@LOAD",
        "0.12 0.34 0.56 1/234 5678",
        "@@UP",
        "12345.67 98765.43",
        "");

    private static final String DISK_RAW = String.join("\n",
        "@@DF",
        "Filesystem      Size  Used Avail Use% Mounted on",
        "/dev/sda1        97G   44G   49G  48% /",
        "tmpfs           3.9G     0  3.9G   0% /dev/shm",
        "overlay          50G   20G   30G  40% /var/lib/docker/overlay2/abc",
        "@@LSBLK",
        "sda 100G disk QEMU HARDDISK",
        "");

    /** df -PTPh：比上面多一列文件系统类型。 */
    private static final String DISK_TYPED_RAW = String.join("\n",
        "@@DF",
        "Filesystem     Type   Size  Used Avail Use% Mounted on",
        "/dev/sda1      ext4    97G   44G   49G  48% /",
        "/dev/sda2      xfs    200G   20G  180G  10% /data",
        "/dev/sdb1      btrfs  500G  100G  400G  20% /backup",
        "tmpfs          tmpfs  3.9G     0  3.9G   0% /dev/shm",
        "@@LSBLK",
        "sda 300G disk QEMU HARDDISK",
        "");

    @Test
    void parsesProcesses() {
        String ps = HostInfoParsers.section(RAW, "@@PS", "@@LOAD", "@@UP");
        List<HostInfoModels.ProcessItem> items = HostInfoParsers.processes(ps);
        assertEquals(3, items.size());
        assertEquals(1, items.get(0).pid());
        assertEquals("root", items.get(0).user());
        assertEquals("Ss", items.get(0).state());
        assertEquals(3600, items.get(0).elapsedSeconds());
        assertEquals("/sbin/init splash", items.get(0).command());
        assertEquals(1.5, items.get(1).cpuPct(), 0.001);
        assertEquals(456789, items.get(1).rssKb());
        // 带空格的命令行不被截断
        assertEquals("nginx: worker process", items.get(1).command());
    }

    @Test
    void parsesLoadAndUptime() {
        String load = HostInfoParsers.section(RAW, "@@LOAD", "@@UP");
        assertEquals("0.12 / 0.34 / 0.56", HostInfoParsers.loadAverage(load));
        String up = HostInfoParsers.section(RAW, "@@UP");
        assertEquals(12345L, HostInfoParsers.uptimeSeconds(up));
    }

    @Test
    void parsesPartitionsAndSkipsPseudoFs() {
        String df = HostInfoParsers.section(DISK_RAW, "@@DF", "@@LSBLK");
        List<HostInfoModels.DiskItem> parts = HostInfoParsers.partitions(df);
        assertEquals(1, parts.size());
        assertEquals("/dev/sda1", parts.get(0).filesystem());
        assertEquals(48, (int) parts.get(0).usePercent());
        assertEquals("/", parts.get(0).mountedOn());
        // 不带 -T 的输出拿不到类型，留空由界面显示「—」
        assertEquals("", parts.get(0).fsType());
    }

    @Test
    void parsesFileSystemTypeWhenDfSupportsIt() {
        String df = HostInfoParsers.section(DISK_TYPED_RAW, "@@DF", "@@LSBLK");
        List<HostInfoModels.DiskItem> parts = HostInfoParsers.partitions(df);
        // tmpfs 被过滤掉，剩三块真实分区
        assertEquals(3, parts.size());
        assertEquals("ext4", parts.get(0).fsType());
        assertEquals("97G", parts.get(0).size());
        assertEquals("44G", parts.get(0).used());
        assertEquals("49G", parts.get(0).avail());
        assertEquals(48, (int) parts.get(0).usePercent());
        assertEquals("/", parts.get(0).mountedOn());
        assertEquals("xfs", parts.get(1).fsType());
        assertEquals("/data", parts.get(1).mountedOn());
        assertEquals("btrfs", parts.get(2).fsType());
    }

    @Test
    void missingTypeColumnShowsDashNotGarbage() {
        // 有的 df 用 "-" 占位（比如某些 BSD / busybox）
        String df = "/dev/sda1 - 97G 44G 49G 48% /\n";
        List<HostInfoModels.DiskItem> parts = HostInfoParsers.partitions(df);
        assertEquals(1, parts.size());
        assertEquals("", parts.get(0).fsType());
        assertEquals("97G", parts.get(0).size());
        assertEquals(48, (int) parts.get(0).usePercent());
    }

    @Test
    void parsesDevices() {
        String lsblk = HostInfoParsers.section(DISK_RAW, "@@LSBLK");
        List<HostInfoModels.DeviceItem> d = HostInfoParsers.devices(lsblk);
        assertEquals(1, d.size());
        assertEquals("sda", d.get(0).name());
        assertEquals("100G", d.get(0).size());
        assertEquals("QEMU HARDDISK", d.get(0).model());
        assertNull(d.get(0).children());
        assertNull(d.get(0).mountPoints());
    }

    @Test
    void preservesNestedVolumesMultipleMountsAndUnmountedPartitions() {
        var disks = HostInfoParsers.devices("""
            {"blockdevices":[{"name":"vda","type":"disk","size":"80G","model":"QEMU disk","mountpoints":[null],
              "children":[{"name":"vda1","type":"part","size":"64G","mountpoints":[null],
                "children":[{"name":"vg-root","type":"lvm","size":"60G","fstype":"ext4","mountpoints":["/","/srv/work files"]}]},
                {"name":"vda2","type":"part","size":null,"mountpoints":[null]}]}]}
            """);
        var children = disks.getFirst().children();
        var volume = children.getFirst().children().getFirst();
        assertEquals("vg-root", volume.name());
        assertEquals("ext4", volume.fsType());
        assertEquals(List.of("/", "/srv/work files"), volume.mountPoints());
        assertEquals(List.of(), children.getLast().mountPoints());
        assertEquals(List.of(), children.getLast().children());
        assertEquals("", children.getLast().size());
    }

    @Test
    void handlesOlderSingleMountColumnAndMissingLayout() {
        var devices = HostInfoParsers.devices("""
            {"blockdevices":[{"name":"sda","type":"disk","mountpoint":"/work"},
              {"name":"sdb","type":"disk","mountpoint":null},{"name":"sr0","type":"rom"}]}
            """);
        assertEquals(List.of("/work"), devices.get(0).mountPoints());
        assertEquals(List.of(), devices.get(1).mountPoints());
        assertNull(devices.get(2).mountPoints());
        assertTrue(HostInfoParsers.devices("sh: lsblk: command not found").isEmpty());
        assertTrue(HostInfoParsers.devices("{\"blockdevices\": [").isEmpty());
    }

    @Test
    void preservesMountPathsAndSeparatesUnknownUsageFromMeasuredZero() {
        var parts = HostInfoParsers.partitions("""
            /dev/vda1 ext4 10G 0 10G 0% /work files
            /dev/vdb1 - - - - /srv/my  folder
            nfs:/data nfs4 - - - - /srv/network data
            """);
        assertEquals(3, parts.size());
        assertEquals("/work files", parts.getFirst().mountedOn());
        assertEquals(0, (int) parts.getFirst().usePercent());
        assertNull(parts.get(1).usePercent());
        assertEquals("/srv/my  folder", parts.get(1).mountedOn());
        assertNull(parts.getLast().usePercent());
    }

    @Test
    void skipsLocalizedDfHeader() {
        // 中文环境的 df 表头是「文件系统」，不能只按英文 "Filesystem" 判断
        String df = "文件系统        容量  已用  可用 已用% 挂载点\n"
            + "/dev/sda1        93G   10G   83G   10% /\n";
        List<HostInfoModels.DiskItem> parts = HostInfoParsers.partitions(df);
        assertEquals(1, parts.size());
        assertEquals("/dev/sda1", parts.get(0).filesystem());
        assertEquals(10, (int) parts.get(0).usePercent());
    }

    @Test
    void skipsLocalizedDfHeaderWithTypeColumn() {
        String df = "文件系统       类型   容量  已用  可用 已用% 挂载点\n"
            + "/dev/sda1      ext4   93G   10G   83G   10% /\n";
        List<HostInfoModels.DiskItem> parts = HostInfoParsers.partitions(df);
        assertEquals(1, parts.size());
        assertEquals("ext4", parts.get(0).fsType());
        assertEquals(10, (int) parts.get(0).usePercent());
        assertEquals("/", parts.get(0).mountedOn());
    }

    @Test
    void toleratesGarbage() {
        assertTrue(HostInfoParsers.processes("ps: command not found").isEmpty());
        assertTrue(HostInfoParsers.partitions("").isEmpty());
        assertEquals(0, HostInfoParsers.uptimeSeconds("not-a-number"));
    }
}
