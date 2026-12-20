package com.aiops.managed.disk;

import com.aiops.audit.AuditQueryService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * lsblk 解析与「哪些盘允许动」的判断。
 *
 * <p>这组用例守的是毁数据的边界：已经有分区表的盘必须被拒绝，
 * 否则「建分区」会把别人的分区定义整个覆盖掉。
 */
class DiskManagedParseTest {

    private final DiskManagedService service = new DiskManagedService(
        new ManagedExecutor(mock(HostService.class), mock(SshExecutor.class),
            mock(SshReadGate.class), mock(AuditQueryService.class),
            mock(com.aiops.repo.UserRepositories.UserRepo.class)));

    private static Host host() {
        Host h = new Host();
        h.setId(3L);
        h.setName("靶机");
        return h;
    }

    private static final String LSBLK = """
        {"blockdevices":[
          {"name":"sda","size":53687091200,"type":"disk","fstype":null,
           "mountpoint":null,"pttype":"gpt","model":"Virtual Disk",
           "children":[
             {"name":"sda1","size":1073741824,"type":"part","fstype":"ext4","mountpoint":"/boot"},
             {"name":"sda2","size":52613349376,"type":"part","fstype":"ext4","mountpoint":"/"}
           ]},
          {"name":"sdb","size":10737418240,"type":"disk","fstype":null,
           "mountpoint":null,"pttype":null,"model":"Virtual Disk","children":null},
          {"name":"loop0","size":65536,"type":"loop","fstype":"squashfs",
           "mountpoint":"/snap/core","pttype":null,"model":null,"children":null}
        ]}
        """;

    @Test
    void parsesDisksAndChildren() {
        List<DiskManagedService.DiskInfo> disks = LsblkParser.parse(LSBLK);
        // loop 设备不算整盘
        assertEquals(2, disks.size());

        DiskManagedService.DiskInfo sda = disks.get(0);
        assertEquals("sda", sda.name());
        assertEquals("gpt", sda.pttype());
        assertEquals(2, sda.children().size());
        assertEquals("ext4", sda.children().get(1).fstype());
        assertEquals("/", sda.children().get(1).mountPoint());

        DiskManagedService.DiskInfo sdb = disks.get(1);
        assertEquals("sdb", sdb.name());
        assertTrue(sdb.pttype().isBlank(), "空盘没有分区表");
        assertTrue(sdb.children().isEmpty());
    }

    @Test
    void parseStateFindsBlankDiskAndReportsTools() {
        String raw = String.join("\n",
            "@@TOOLS", "/usr/sbin/lsblk", "/usr/sbin/sgdisk", "no-parted", "/usr/sbin/mkfs.ext4",
            "@@LSBLK", LSBLK,
            "@@FSTAB", "12:# aiops-managed /dev/sdb /data",
            "@@DIFF", "/dev/sda1 1073741824 200000000 800000000 20% /boot",
            "");

        DiskManagedService.DiskState state = service.parse(host(), raw);

        assertEquals("sgdisk", state.sgdiskPath());
        assertTrue(state.partedPath().isBlank(), "没装 parted 要如实反映");
        assertTrue(state.hasMkfs(), "mkfs 可用只用于提示，不开放调用");
        assertEquals(2, state.disks().size());
        assertEquals(1, state.managedFstab().size());
        assertEquals("/boot", state.mounts().get(0).mountPoint());
    }

    @Test
    void parseRejectsGarbageInsteadOfHalfParsing() {
        assertTrue(LsblkParser.parse("").isEmpty());
        assertTrue(LsblkParser.parse("{}").isEmpty());
        assertTrue(LsblkParser.parse("not json at all").isEmpty());
        // 半截 JSON 也不能拿来拼分区操作
        assertTrue(LsblkParser.parse("{\"blockdevices\":[{\"name\":\"sda\"").isEmpty());
    }

    @Test
    void nullFieldsBecomeEmptyStrings() {
        String raw = "{\"blockdevices\":[{\"name\":\"sdc\",\"size\":1024,\"type\":\"disk\"}]}";
        List<DiskManagedService.DiskInfo> disks = LsblkParser.parse(raw);
        assertEquals(1, disks.size());
        assertEquals("", disks.get(0).pttype());
        assertEquals("", disks.get(0).model());
        assertEquals(1024L, disks.get(0).sizeBytes());
    }

    @Test
    void existingPartitionTableIsDetectable() {
        // 这个断言是 createPartition 拒绝逻辑的数据前提：
        // 只要 pttype 非空，服务层就会抛 409，不去覆盖分区表
        List<DiskManagedService.DiskInfo> disks = LsblkParser.parse(LSBLK);
        DiskManagedService.DiskInfo used = disks.stream()
            .filter(d -> "sda".equals(d.name())).findFirst().orElseThrow();
        assertFalse(used.pttype().isBlank());
    }
}
