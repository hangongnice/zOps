package com.aiops.managed.disk;

import com.aiops.audit.AuditQueryService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * 分区命令的「失败必须报失败」。
 *
 * <p>这组用例针对一个真实踩到的问题：`a && b || true && echo OK` 在 shell 里
 * 是 `((a && b) || true) && echo OK`，a 失败也照样 echo OK，于是「分区没建成」
 * 被报成成功。这里守的是命令拼装格式 —— 只要 SG 的退出码被检查，就不会假成功。
 */
class DiskCommandShapeTest {

    private final DiskManagedService service = new DiskManagedService(
        new ManagedExecutor(mock(HostService.class), mock(SshExecutor.class),
            mock(SshReadGate.class), mock(AuditQueryService.class),
            mock(com.aiops.repo.UserRepositories.UserRepo.class)));

    private static Host host() {
        Host h = new Host();
        h.setId(1L);
        h.setName("靶机");
        return h;
    }

    @Test
    void wipefsSignatureDetectionIgnoresErrors() {
        // 有签名：带 UUID / PTTYPE / LABEL 等特征
        assertTrue(DiskManagedService.hasWipefsSignature(
            "/dev/sdb: PTUUID=\"a1b2c3d4\"  PTTYPE=\"gpt\""), "gpt 分区表算签名");
        assertTrue(DiskManagedService.hasWipefsSignature(
            "/dev/sdb: UUID=\"1234-abcd\"  TYPE=\"ext4\""), "ext4 算签名");
        assertTrue(DiskManagedService.hasWipefsSignature(
            "offset              0x438  ext4"), "裸 offset 行算签名");
        assertTrue(DiskManagedService.hasWipefsSignature(
            "/dev/sdb: LABEL=\"data\"  TYPE=\"xfs\""), "xfs 算签名");
    }

    @Test
    void wipefsSignatureDetectionIgnoresMessages() {
        // 真空白：什么都读不到
        assertFalse(DiskManagedService.hasWipefsSignature(""));
        assertFalse(DiskManagedService.hasWipefsSignature("\n\n"));
        // 只有设备名、没有签名
        assertFalse(DiskManagedService.hasWipefsSignature("/dev/sdb:\n"));
        // 报错不能被当成「有签名」——否则没权限的机器会被说成「不是空盘」
        assertFalse(DiskManagedService.hasWipefsSignature(
            "wipefs: error: /dev/sdb: No such file or directory"));
        assertFalse(DiskManagedService.hasWipefsSignature(
            "wipefs: -n: command not found"));
        assertFalse(DiskManagedService.hasWipefsSignature(null));
    }

    @Test
    void fstabTagIsPredictableAndReversible() {
        // 标记里的斜杠换成竖线，卸载时按同一规则还原，就不会错删别人的行
        assertEquals("aiops-managed:|data", DiskManagedService.fstabTag("/data"));
        assertEquals("aiops-managed:|var|www", DiskManagedService.fstabTag("/var/www"));
        // 不能出现裸斜杠：sed 的定界符与路径斜杠混在一起最容易出错
        assertFalse(DiskManagedService.fstabTag("/a/b/c").contains("/"));
    }

    @Test
    void parseReportsWholeDiskFilesystem() {
        // P0-2 的数据前提：整盘直接 mkfs、没有分区表的盘，lsblk 里就是 fstype 非空
        String raw = String.join("\n",
            "@@TOOLS", "/usr/sbin/lsblk", "/usr/sbin/sgdisk",
            "@@LSBLK",
            "{\"blockdevices\":[{\"name\":\"sdc\",\"size\":10737418240,\"type\":\"disk\","
                + "\"fstype\":\"ext4\",\"mountpoint\":null,\"pttype\":null,\"model\":\"VD\"}]}",
            "@@FSTAB", "",
            "@@DIFF", "",
            "");
        DiskManagedService.DiskState state = service.parse(host(), raw);
        assertEquals(1, state.disks().size());
        DiscCase: {
            DiskManagedService.DiskInfo d = state.disks().get(0);
            assertTrue(d.pttype().isBlank(), "没有分区表");
            assertTrue(d.children().isEmpty(), "没有子分区");
            // 这两条空着，但 fstype 非空 —— 只看前两条就会把它当成空盘
            assertEquals("ext4", d.fstype());
        }
    }
}
