package com.aiops.vm;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 虚拟机写操作：命令拼接与失败原因回传。
 *
 * <p>这里不连主机，只断言拼出来的命令行。两条回归用例对应真实踩到过的坑：
 *
 * <ol>
 *   <li><b>创建命令曾经用 {@code "; "} 拼接 if/then 块</b>，生成 {@code then; ... fi}
 *       —— 这是 shell 语法错误，整条命令一行都跑不起来。当时的症状是创建虚拟机
 *       返回 502 且消息为空，查了很久才发现是分隔符的问题。</li>
 *   <li><b>关机状态下扩容拿卷名当路径</b>：{@code domblklist --details} 在域引用
 *       存储池卷时，Source 列给的是 {@code snaptest.qcow2} 而不是绝对路径，
 *       {@code qemu-img resize snaptest.qcow2} 会在服务端当前目录找不到文件。</li>
 * </ol>
 */
class VmServiceWriteTest {

    private HostService hostService;
    private SshExecutor ssh;
    private AuditQueryService audit;
    private VmService service;
    private Host host;

    @BeforeEach
    void setUp() throws Exception {
        hostService = mock(HostService.class);
        ssh = mock(SshExecutor.class);
        audit = mock(AuditQueryService.class);
        SshReadGate gate = mock(SshReadGate.class);
        SshReadGate.Permit permit = mock(SshReadGate.Permit.class);
        when(gate.acquire(anyLong())).thenReturn(permit);

        service = new VmService(hostService, ssh, gate, audit, null, null, org.mockito.Mockito.mock(com.aiops.managed.ManagedExecutor.class));

        host = new Host();
        host.setId(4L);
        host.setName("kvm");
        when(hostService.require(4L)).thenReturn(host);
        when(hostService.decryptPassword(any())).thenReturn("pw");
    }

    private void ok(String stdout) {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, stdout, "", 10, false, null));
    }

    private String lastCommand() {
        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(ssh, org.mockito.Mockito.atLeastOnce())
            .exec(any(), anyString(), cmd.capture(), anyInt());
        return cmd.getAllValues().get(cmd.getAllValues().size() - 1);
    }

    // ---------- 创建：分隔符与错误回传 ----------

    @Test
    void deletionFailurePreservesTheSpecificLibvirtReason() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(1, "", "cannot delete inactive domain with 2 snapshots", 5, false, null));
        BizException failure = assertThrows(BizException.class, () -> service.remove(4L, "v1", false, "u"));
        assertTrue(failure.getMessage().contains("删除虚拟机失败"));
        assertTrue(failure.getMessage().contains("2 snapshots"));
        assertFalse(lastCommand().contains("--remove-all-storage"));
    }

    @Test
    void startupFailureKeepsTheActualCauseAfterLongQemuArguments() {
        String output = "error: Failed to start domain 'v1' " + "qemu-blockdev-arguments ".repeat(60)
            + ": Could not open '/var/lib/libvirt/images/v1.qcow2': Permission denied";
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1, output, "", 5, false, null));
        BizException failure = assertThrows(BizException.class,
            () -> service.operate(4L, "v1", "start", "u"));
        assertTrue(failure.getMessage().contains("Failed to start domain"));
        assertTrue(failure.getMessage().contains("Permission denied"));
        assertTrue(failure.getMessage().length() < 1400);
    }

    @Test
    void detailConnectionFailureNeverBecomesAnUnknownVmWithZeroResources() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(null, "", "", 10000, false, "连接超时"));
        BizException failure = assertThrows(BizException.class, () -> service.detail(4L, "v1", "u"));
        assertEquals(502, failure.getCode());
        assertTrue(failure.getMessage().contains("连接超时"));
    }

    @Test
    void missingDomainNeverBecomesASuccessfulPlaceholderDetail() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1,
                "@@INFO\nerror: failed to get domain 'gone'\n@@DISK\n@@NIC\n", "", 5, false, null));
        BizException failure = assertThrows(BizException.class, () -> service.detail(4L, "gone", "u"));
        assertEquals(404, failure.getCode());
    }

    @Test
    void malformedSuccessfulOutputIsNotPresentedAsValidVmConfiguration() {
        ok("@@INFO\n@@DISK\n@@NIC\n");
        BizException failure = assertThrows(BizException.class, () -> service.detail(4L, "v1", "u"));
        assertEquals(502, failure.getCode());
        assertTrue(failure.getMessage().contains("UUID"));
    }

    @Test
    void validDetailStillReturnsObservedIdentityAndResources() {
        ok("@@INFO\nName: v1\nUUID: 0b8acabc-4c1c-41b6-94ce-1153145cb5b0\n"
            + "State: shut off\nCPU(s): 1\nMax memory: 524288 KiB\n@@DISK\n@@NIC\n");
        var detail = service.detail(4L, "v1", "u");
        assertEquals("0b8acabc-4c1c-41b6-94ce-1153145cb5b0", detail.item().uuid());
        assertEquals(1, detail.item().vcpus());
        assertEquals(524288, detail.item().memoryKb());
    }

    @Test
    void overviewReadsMeasuredHostCapacity() {
        ok("@@ENV\nYES\nactive\n11.3.0\n@@LIST\n@@END\nCPU(s): 8\nMemAvailable: 6758400 kB\n@@CAPACITY_END");
        var overview = service.overview(4L, "u");
        assertEquals(8, overview.hostCpuCount());
        assertEquals(6758400L, overview.hostAvailableMemoryKb());
    }

    @Test
    void incompleteOrFailedEnumerationNeverReachesQuotaReconciliation() {
        VmQuotaService quota = mock(VmQuotaService.class);
        service.setVmQuota(quota);
        String partial = "@@ENV\nYES\nactive\n11.3.0\n@@LIST\n";
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(1, partial, "libvirt unavailable", 5, false, null),
            new SshExecutor.SshExecResult(0, partial + "@@VM|one", "", 5, false, null));
        for (int i = 0; i < 2; i++) {
            assertEquals(502, assertThrows(BizException.class, () -> service.overview(4L, "u")).getCode());
        }
        org.mockito.Mockito.verifyNoInteractions(quota);
        assertTrue(VmService.OVERVIEW_COMMAND.contains("names=$(virsh list --all --name) || exit 1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"v1", "dev-02", "vm_test"})
    void createCommandUsesNewlinesNotSemicolons(String name) {
        ok("@@DEFINED");

        service.create(4L, new VmService.CreateVmRequest(name, 2, 1024, 5, ""), "u");
        String cmd = lastCommand();

        // if/then 块之间必须是换行；出现 "then;" 就是语法错误
        assertFalse(cmd.contains("then;"),
            "有 `then;` 说明又用 \"; \" 拼了 if 块，整条命令会语法错误：\n" + cmd);
        assertFalse(cmd.contains("; fi"),
            "`fi` 前不应有分号：\n" + cmd);
        assertTrue(cmd.contains("\n"), "多行结构必须以换行分隔");
        // 结构性断言：每个 then 后面直接跟换行
        assertTrue(cmd.matches("(?s).*\\bthen\\s*\\n.*"), "then 后必须换行：\n" + cmd);
    }

    @Test
    void createFailureSurfacesStderrWhenStdoutIsEmpty() {
        // shell 语法错误 / 权限拒绝这类失败，内容都在 stderr
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(2, "", "bash: syntax error near `then'", 5, false, null));

        BizException e = assertThrows(BizException.class,
            () -> service.create(4L, new VmService.CreateVmRequest("v1", 2, 512, 1, ""), "u"));

        assertTrue(e.getMessage().contains("syntax error"),
            "失败原因必须带回给用户，不能是空消息。实际：" + e.getMessage());
    }

    @Test
    void createFailureMapsKnownMarkers() {
        when(ssh.exec(any(), any(), any(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1, "@@VM_EXISTS", "", 5, false, null));
        BizException e = assertThrows(BizException.class,
            () -> service.create(4L, new VmService.CreateVmRequest("v1", 1, 512, 1, ""), "u"));
        assertTrue(e.getMessage().contains("同名虚拟机已存在"), e.getMessage());
    }

    @Test
    void createRejectsUnsafeName() {
        assertThrows(BizException.class, () -> service.create(4L,
            new VmService.CreateVmRequest("a; rm -rf /", 1, 512, 1, ""), "u"));
    }

    @Test
    void createUsesSelectedNetworkPoolAndBothCdroms() {
        ok("@@DEFINED\nerror: requested network is inactive\n@@START_FAIL");
        String result = service.create(4L, new VmService.CreateVmRequest("v1", 2, 2048, 20, null,
            List.of("/images/setup.iso", "/data/vm pool/drivers & tools.iso"), "windows", "sata", "lan", "ssd",
            true, true, "开发 & 测试"), "u");
        String cmd = lastCommand();
        assertTrue(cmd.contains("virsh net-info lan"));
        assertTrue(cmd.contains("virsh vol-create-as ssd v1.qcow2 20G"));
        assertTrue(cmd.contains("virsh vol-delete --pool ssd v1.qcow2"));
        var encoded = java.util.regex.Pattern.compile("'([A-Za-z0-9+/=]{100,})' \"\\$TMPF\"")
            .matcher(cmd);
        assertTrue(encoded.find());
        var xml = VmResourceXml.read(encoded.group(1));
        assertEquals("lan", VmResourceXml.value(xml, "devices/interface/source/@network"));
        assertEquals("ssd", VmResourceXml.value(xml, "devices/disk[@device='disk']/source/@pool"));
        assertEquals("sata", VmResourceXml.value(xml, "devices/disk[@device='disk']/target/@bus"));
        assertEquals("/data/vm pool/drivers & tools.iso", VmResourceXml.value(xml, "devices/disk[@device='cdrom'][2]/source/@file"));
        assertEquals("开发 & 测试", VmResourceXml.value(xml, "description"));
        assertTrue(result.contains("虚拟机已创建") && result.contains("启动失败"));
    }

    @Test
    void natRejectsGatewayInsideLeaseRangeBeforeSsh() {
        var request = new VmService.CreateNetworkRequest("test-net", "nat", "10.12.0.0/24", "10.12.0.10",
            "10.12.0.2", "10.12.0.254", "", true, null);
        var error = assertThrows(BizException.class, () -> service.createNetwork(4L, request, "u"));
        assertTrue(error.getMessage().contains("不能包含网关"));
        org.mockito.Mockito.verifyNoInteractions(ssh);
    }

    @Test
    void resourceCreationUsesPersistentLibvirtDefinitionsAndScopedRollback() {
        ok("");
        service.createPool(4L, new VmService.CreatePoolRequest("ssd", "/data/vm pool", true, ""), "u");
        String cmd = lastCommand();
        assertTrue(cmd.contains("realpath -e -- '/data/vm pool'"));
        assertTrue(cmd.contains("virsh pool-define \"$TMPF\""));
        assertTrue(cmd.contains("virsh pool-autostart"));
        assertTrue(cmd.contains("virsh pool-undefine"));
        assertFalse(cmd.contains("virsh pool-delete"));
    }

    @Test
    void networkDeleteRequiresAttachmentScanBeforeMutation() {
        ok("");
        service.deleteNetwork(4L, "lab", "u");
        String cmd = lastCommand();
        assertTrue(cmd.contains("domiflist \"$vm\" --inactive"));
        assertTrue(cmd.contains("grep -Fxq -- lab"));
        assertTrue(cmd.indexOf("该网络仍有关联虚拟机") < cmd.indexOf("net-destroy"));
    }

    // ---------- 扩容：卷名必须解析成绝对路径 ----------

    @ParameterizedTest
    @ValueSource(strings = {"disk1.qcow2", "dev-02.qcow2", "snapshot_1.qcow2"})
    void resizeResolvesBareVolumeNameToAbsolutePath(String file) {
        // 第一步 domblklist 返回卷名（关机态的典型输出）
        // 第二步 vol-path 解析出真实路径
        // 第三步 qemu-img resize 成功
        when(ssh.exec(any(), any(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0,
                " Type     Device   Target   Source\n"
                    + "---------------------------------\n"
                    + " volume   disk     vda      " + file + "\n", "", 5, false, null),
            new SshExecutor.SshExecResult(0, "/var/lib/libvirt/images/" + file + "\n", "", 5, false, null),
            new SshExecutor.SshExecResult(0, "Image resized.\n", "", 5, false, null),
            new SshExecutor.SshExecResult(0, "shut off\n", "", 5, false, null));

        service.resizeDisk(4L, "renamed", "vda", 8, "u");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(ssh, org.mockito.Mockito.atLeast(3))
            .exec(any(), anyString(), cmd.capture(), anyInt());
        List<String> all = cmd.getAllValues();
        String resize = all.stream().filter(c -> c.contains("qemu-img resize"))
            .findFirst().orElseThrow();

        assertTrue(resize.contains("/var/lib/libvirt/images/" + file),
            "qemu-img 必须拿到绝对路径，否则会在服务端当前目录找不到文件：" + resize);
        assertFalse(resize.contains("qemu-img resize " + file),
            "不能把裸卷名直接交给 qemu-img：" + resize);
    }

    @Test
    void resizeAcceptsAlreadyAbsolutePath() {
        when(ssh.exec(any(), any(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0,
                " Type   Device   Target   Source\n"
                    + " file   disk     vda      /var/lib/libvirt/images/a.qcow2\n", "", 5, false, null),
            new SshExecutor.SshExecResult(0, "shut off\n", "", 5, false, null));

        service.resizeDisk(4L, "v1", "vda", 4, "u");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(ssh, org.mockito.Mockito.atLeastOnce())
            .exec(any(), anyString(), cmd.capture(), anyInt());
        String resize = cmd.getAllValues().stream()
            .filter(c -> c.contains("qemu-img resize")).findFirst().orElseThrow();
        assertTrue(resize.contains("/var/lib/libvirt/images/a.qcow2"), resize);
        // 已经是绝对路径就不该再多跑一次 vol-path
        assertTrue(cmd.getAllValues().stream().noneMatch(c -> c.contains("vol-path")),
            "绝对路径不需要反查存储池");
    }

    @Test
    void resizeFailsLoudlyWhenVolumePathCannotBeResolved() {
        when(ssh.exec(any(), any(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0,
                " Type   Device   Target   Source\n"
                    + " volume disk     vda      lost.qcow2\n", "", 5, false, null),
            new SshExecutor.SshExecResult(0, "", "", 5, false, null));

        BizException e = assertThrows(BizException.class,
            () -> service.resizeDisk(4L, "v1", "vda", 4, "u"));
        assertTrue(e.getMessage().contains("无法解析"), e.getMessage());
    }

    @Test
    void resizeRejectsUnknownDiskTarget() {
        when(ssh.exec(any(), any(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0,
                " Type   Device   Target   Source\n"
                    + " file   disk     vda      /a.qcow2\n", "", 5, false, null));

        BizException e = assertThrows(BizException.class,
            () -> service.resizeDisk(4L, "v1", "vdz", 4, "u"));
        assertEquals(404, e.getCode());
    }

    // ---------- 扩容边界：超限必须拒绝，不能悄悄截断 ----------

    @Test
    void resizeRejectsBelowOneGbWithoutTouchingHost() {
        BizException e = assertThrows(BizException.class,
            () -> service.resizeDisk(4L, "v1", "vda", 0, "u"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("1~4096"), e.getMessage());
        // 没上机就拒绝：不该有任何 SSH 交互
        verify(ssh, org.mockito.Mockito.never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void resizeRejectsAboveFourThousandNinetySixWithoutTruncating() {
        for (int gb : new int[]{4097, 5000, 9999}) {
            BizException e = assertThrows(BizException.class,
                () -> service.resizeDisk(4L, "v1", "vda", gb, "u"),
                "超出上限的 " + gb + " GB 必须被拒绝");
            assertEquals(400, e.getCode());
            assertTrue(e.getMessage().contains("1~4096"), e.getMessage());
        }
        verify(ssh, org.mockito.Mockito.never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    void resizePassesBoundaryValuesThroughUnchanged() {
        for (int gb : new int[]{1, VmService.MAX_DISK_GB}) {
            org.mockito.Mockito.clearInvocations(ssh);
            when(ssh.exec(any(), any(), anyString(), anyInt())).thenReturn(
                new SshExecutor.SshExecResult(0,
                    " Type   Device   Target   Source\n"
                        + " file   disk     vda      /var/lib/libvirt/images/a.qcow2\n", "", 5, false, null),
                new SshExecutor.SshExecResult(0, "shut off\n", "", 5, false, null));

            service.resizeDisk(4L, "v1", "vda", gb, "u");

            ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
            verify(ssh, org.mockito.Mockito.atLeastOnce())
                .exec(any(), anyString(), cmd.capture(), anyInt());
            String resize = cmd.getAllValues().stream()
                .filter(c -> c.contains("qemu-img resize")).findFirst().orElseThrow();
            assertTrue(resize.contains(" " + gb + "G"),
                "边界值 " + gb + " GB 必须原样下发：" + resize);
        }
    }
}
