package com.aiops.vm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * virsh 输出解析：全部喂字符串，不连主机、不需要目标机真的装了 libvirt。
 */
class VmParsersTest {

    private static final String LIST = String.join("\n",
        "@@VM|web-01",
        "Id:             3",
        "Name:           web-01",
        "UUID:           0d5a1f1e-1111-2222-3333-444455556666",
        "OS Type:        hvm",
        "State:          running",
        "CPU(s):         4",
        "CPU time:       1820.5s",
        "Max memory:     4194304 KiB",
        "Used memory:    2097152 KiB",
        "Autostart:      enable",
        "@@VM|db-02",
        "Id:             -",
        "Name:           db-02",
        "State:          shut off",
        "CPU(s):         2",
        "Max memory:     2048 MiB",
        "Autostart:      disable",
        "");

    @Test
    void environment_reportsMissingVirsh() {
        VmModels.Environment env = VmParsers.environment("NO\nunknown\n");
        assertFalse(env.available());
        assertTrue(env.message().contains("libvirt"));
    }

    @Test
    void networkDetailsReadLegacyNetmaskAndRealAssociationCounts() {
        var overview = new VmModels.VmNetwork("default", "active", false, true);
        String xml = VmResourceXml.encode("""
            <network><forward mode="nat"/><description>研发 &amp; 测试</description>
              <ip address="192.168.122.1" netmask="255.255.255.0">
                <dhcp><range start="192.168.122.2" end="192.168.122.254"/></dhcp>
              </ip>
            </network>
            """);
        var details = VmParsers.networkDetails(overview, xml + "|3", "default\nother\ndefault\n@@OK");
        assertEquals("192.168.122.0/24", details.cidr());
        assertEquals("NAT", details.type());
        assertEquals("192.168.122.254", details.dhcpEnd());
        assertEquals("研发 & 测试", details.description());
        assertEquals(2, details.attachedVms());
        assertEquals(3, details.usedIps());
        assertNull(VmParsers.networkDetails(overview, xml + "|", "default").attachedVms());
    }

    @Test
    void environment_reportsStoppedDaemon() {
        VmModels.Environment env = VmParsers.environment("YES\ninactive\n11.0.0");
        assertFalse(env.available());
        assertTrue(env.message().contains("libvirtd"));
        assertEquals("11.0.0", env.version());
    }

    @Test
    void environment_availableWhenVirshAndDaemonReady() {
        VmModels.Environment env = VmParsers.environment("YES\nactive\n11.0.0");
        assertTrue(env.available());
        assertNull(env.message());
    }

    @Test
    void environment_ignoresLeadingBlankLineFromMarker() {
        // 真实输出是「@@ENV\nYES\nactive\n11.3.0\n」：between 之后开头带一个换行，
        // 按下标取会把 YES 读成空串，误判成「没装 libvirt」。
        VmModels.Environment env = VmParsers.environment("\nYES\nactive\n11.3.0\n");
        assertTrue(env.available(), "开头有空行时仍应判定为可用");
        assertEquals("11.3.0", env.version());
        assertEquals("active", env.service());
    }

    @Test
    void vmName_rejectsShellMetacharacters() {
        assertTrue(VmParsers.isValidName("web-01"));
        assertTrue(VmParsers.isValidName("db_02.test"));
        assertFalse(VmParsers.isValidName("web 01"));
        assertFalse(VmParsers.isValidName("web;rm -rf /"));
        assertFalse(VmParsers.isValidName("$(id)"));
        assertFalse(VmParsers.isValidName("-leading-dash"));
        assertFalse(VmParsers.isValidName(null));
    }

    @Test
    void vms_readsDominfoFields() {
        List<VmModels.VmItem> items = VmParsers.vms(LIST);
        assertEquals(2, items.size());

        VmModels.VmItem web = items.get(0);
        assertEquals("web-01", web.name());
        assertEquals("running", web.state());
        assertEquals(4, web.vcpus());
        assertEquals(4194304L, web.memoryKb());
        assertTrue(web.autostart());
        assertEquals("hvm", web.osType());

        VmModels.VmItem db = items.get(1);
        assertEquals("db-02", db.name());
        assertEquals("shut off", db.state());
        assertEquals(2, db.vcpus());
        // MiB 要折算成 KiB：2048 MiB = 2097152 KiB
        assertEquals(2097152L, db.memoryKb());
        assertFalse(db.autostart());
    }

    @Test
    void vms_keepsEntryWhenDominfoFailed() {
        // dominfo 因权限失败时只有标记行：这台虚拟机仍应出现在列表里，状态未知
        List<VmModels.VmItem> items = VmParsers.vms("@@VM|orphan\n");
        assertEquals(1, items.size());
        assertEquals("orphan", items.get(0).name());
        assertEquals("未知", items.get(0).state());
    }

    @Test
    void disks_parsesDomblklistDetails() {
        String raw = String.join("\n",
            " Type   Device   Target   Source",
            "----------------------------------",
            " file   disk     vda      /var/lib/libvirt/images/web-01.qcow2",
            " file   cdrom    hda      /var/lib/libvirt/images/debian.iso",
            "");
        List<VmModels.VmDisk> disks = VmParsers.disks(raw);
        assertEquals(2, disks.size());
        assertEquals("vda", disks.get(0).target());
        assertEquals("disk", disks.get(0).device());
        assertEquals("/var/lib/libvirt/images/web-01.qcow2", disks.get(0).source());
        assertEquals("hda", disks.get(1).target());
    }

    @Test
    void nics_parsesDomiflist() {
        String raw = String.join("\n",
            " Interface   Type      Source    Model    MAC",
            "-------------------------------------------------------",
            " vnet0       network   default   virtio   52:54:00:aa:bb:cc",
            "");
        List<VmModels.VmNic> nics = VmParsers.nics(raw);
        assertEquals(1, nics.size());
        assertEquals("vnet0", nics.get(0).iface());
        assertEquals("default", nics.get(0).source());
        assertEquals("52:54:00:aa:bb:cc", nics.get(0).mac());
    }

    @Test
    void between_handlesMissingEndMarker() {
        assertEquals("x", VmParsers.between("@@A x @@B", "@@A", "@@B").trim());
        assertEquals("tail", VmParsers.between("@@A tail", "@@A", "@@END").trim());
        assertEquals("", VmParsers.between("nothing", "@@A", "@@B"));
    }

    @Test
    void snapshots_parsesTimeWithSpacesAndParent() {
        String raw = String.join("\n",
            " Name                 Creation Time                    State      Parent",
            "--------------------------------------------------------------------------------",
            " snap-before-fix      2026-11-11 00:30:00 +0800        shutoff",
            " after-nginx          2026-11-11 01:10:00 +0800        running    snap-before-fix",
            "");
        List<VmModels.VmSnapshot> list = VmParsers.snapshots(raw);
        assertEquals(2, list.size());
        assertEquals("snap-before-fix", list.get(0).name());
        assertEquals("2026-11-11 00:30:00 +0800", list.get(0).created());
        assertEquals("shutoff", list.get(0).state());
        assertEquals("after-nginx", list.get(1).name());
        assertEquals("running", list.get(1).state());
        assertEquals("snap-before-fix", list.get(1).parent());
    }
}
