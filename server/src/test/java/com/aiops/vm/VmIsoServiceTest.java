package com.aiops.vm;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 镜像库：路径校验、下载命令拼装、探测失败时不误判。
 *
 * <p>三条回归点，都是「看起来能用、实际会出事」的地方：
 * <ol>
 *   <li>下载地址不是 http/https 时 {@code file://} 会把目标机上的任意文件搬进可写目录；</li>
 *   <li>路径里带单引号会跳出 {@link ManagedArgs#quote} 的包裹，等于任意命令执行；</li>
 *   <li>SSH 抖一下不该把整页镜像标成「已删除」——探测失败按存在处理。</li>
 * </ol>
 */
class VmIsoServiceTest {

    private VmIsoRepo repo;
    private HostService hostService;
    private ManagedExecutor managed;
    private com.aiops.ssh.SshExecutor ssh;
    private VmIsoService service;
    private Host host;

    @BeforeEach
    void setUp() {
        repo = mock(VmIsoRepo.class);
        hostService = mock(HostService.class);
        managed = mock(ManagedExecutor.class);
        ssh = mock(com.aiops.ssh.SshExecutor.class);
        var gate = mock(com.aiops.ssh.SshReadGate.class);
        var permit = mock(com.aiops.ssh.SshReadGate.Permit.class);
        when(gate.acquire(anyLong())).thenReturn(permit);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service = new VmIsoService(repo, hostService, managed, ssh, gate);

        host = new Host();
        host.setId(7L);
        host.setName("kvm");
        when(hostService.require(7L)).thenReturn(host);
        when(hostService.decryptPassword(any())).thenReturn("pw");
    }

    private void probeSays(String stdout) {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new com.aiops.ssh.SshExecutor.SshExecResult(0, stdout, "", 5, false, null));
    }

    @Test
    void download_rejectsNonHttpUrl() {
        assertThrows(BizException.class, () -> service.downloadFromUrl(7L, "x", "debian",
            "file:///etc/shadow", "/opt/vm-iso/x.iso", "", "u"));
        verify(managed, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void download_rejectsQuoteInUrl() {
        assertThrows(BizException.class, () -> service.downloadFromUrl(7L, "x", "debian",
            "https://a/b'; rm -rf /; echo '", "/opt/vm-iso/x.iso", "", "u"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "iso-02", "release_2026"})
    void download_quotesBothUrlAndPath(String stem) {
        probeSays("@@0|EXISTS|1024");
        service.downloadFromUrl(7L, "x", "debian", "https://example.com/" + stem + ".iso",
            "/opt/vm-iso/" + stem + ".iso", "", "u");

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        verify(managed).write(eq(7L), eq("u"), anyString(), eq(ManagedSource.VM_ISO),
            cmd.capture(), anyInt());
        String c = cmd.getValue();
        assertTrue(c.contains("'/opt/vm-iso/" + stem + ".iso'"), c);
        assertTrue(c.contains("'https://example.com/" + stem + ".iso'"), c);
        // 目标已存在时必须先失败，不能静默覆盖别人的镜像
        assertTrue(c.contains("@@EXISTS"), c);
    }

    @Test
    void register_rejectsNonIsoPath() {
        assertThrows(BizException.class, () -> service.registerExisting(7L, "x", "debian",
            "/opt/vm-iso/x.qcow2", "", "u"));
    }

    @Test
    void register_rejectsSystemPath() {
        assertThrows(BizException.class, () -> service.registerExisting(7L, "x", "debian",
            "/etc/x.iso", "", "u"));
    }

    @Test
    void register_rejectsWhenFileMissing() {
        when(repo.findByHostIdAndPath(anyLong(), anyString())).thenReturn(Optional.empty());
        probeSays("@@0|MISSING|0");
        assertThrows(BizException.class, () -> service.registerExisting(7L, "x", "debian",
            "/opt/vm-iso/x.iso", "", "u"));
    }

    @Test
    void register_fillsSizeFromProbe() {
        when(repo.findByHostIdAndPath(anyLong(), anyString())).thenReturn(Optional.empty());
        probeSays("@@0|EXISTS|2048");
        VmIsoService.VmIsoView v = service.registerExisting(7L, "Debian 13", "debian",
            "/opt/vm-iso/x.iso", "说明", "u");
        assertEquals(2048, v.sizeBytes());
        assertEquals(VmIso.STATUS_READY, v.status());
        assertTrue(v.exists());
    }

    @ParameterizedTest
    @ValueSource(strings = {"x.iso", "sample-02.iso", "ubuntu.iso"})
    void list_keepsRecordWhenProbeFails(String file) {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setName("x");
        row.setType("debian");
        row.setSource(VmIso.SOURCE_SERVER);
        row.setPath("/opt/vm-iso/" + file);
        row.setStatus(VmIso.STATUS_READY);
        when(repo.findByHostIdOrderByCreatedAtDesc(7L)).thenReturn(List.of(row));
        // 探测失败（连接异常）：不能把记录标成「文件已删除」
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(null);

        List<VmIsoService.VmIsoView> items = service.list(7L, "u");
        assertEquals(1, items.size());
        assertFalse(items.get(0).exists());
        assertEquals("UNKNOWN", items.get(0).probeStatus());
        assertEquals(VmIso.STATUS_READY, items.get(0).status());
    }

    @Test
    void list_marksMissingWhenProbeSaysMissing() {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setName("x");
        row.setPath("/opt/vm-iso/x.iso");
        row.setStatus(VmIso.STATUS_READY);
        when(repo.findByHostIdOrderByCreatedAtDesc(7L)).thenReturn(List.of(row));
        probeSays("@@0|MISSING|0");

        List<VmIsoService.VmIsoView> items = service.list(7L, "u");
        assertFalse(items.get(0).exists());
    }

    @Test
    void deleteFile_goesThroughManagedChannel() {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setPath("/opt/vm-iso/x.iso");
        when(repo.findById(3L)).thenReturn(Optional.of(row));

        service.delete(7L, 3L, true, "u");
        verify(managed).write(eq(7L), eq("u"), contains("/opt/vm-iso/x.iso"),
            eq(ManagedSource.VM_ISO), contains("rm -f '/opt/vm-iso/x.iso'"));
        verify(repo).delete(row);
    }

    @ParameterizedTest
    @ValueSource(longs = {3L, 128L, 4294967297L})
    void deleteRecord_only_neverTouchesHost(long recordId) {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setPath("/opt/vm-iso/x.iso");
        when(repo.findById(recordId)).thenReturn(Optional.of(row));

        service.delete(7L, recordId, false, "u");
        verify(managed, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
        verify(repo).delete(row);
    }

    @Test
    void markFailed_marksRecordAndChecksHostAccess() {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setStatus(VmIso.STATUS_TRANSFERRING);
        row.setPath("/opt/vm-iso/x.iso");
        when(repo.findById(3L)).thenReturn(Optional.of(row));

        service.markFailed(7L, 3L, "上传中断", "u");

        assertEquals(VmIso.STATUS_FAILED, row.getStatus());
        assertEquals("上传中断", row.getError());
        verify(hostService).assertCanUse(host, "u");
        verify(repo).save(row);
    }

    /** 越权：没有主机权限的人不能把别人主机上的镜像记录标成失败。 */
    @Test
    void markFailed_rejectsUserWithoutHostAccess() {
        VmIso row = new VmIso();
        row.setHostId(7L);
        row.setStatus(VmIso.STATUS_TRANSFERRING);
        when(repo.findById(3L)).thenReturn(Optional.of(row));
        doThrow(new BizException(403, "无权操作这台主机"))
            .when(hostService).assertCanUse(host, "intruder");

        BizException e = assertThrows(BizException.class,
            () -> service.markFailed(7L, 3L, "上传中断", "intruder"));

        assertEquals(403, e.getCode());
        assertEquals(VmIso.STATUS_TRANSFERRING, row.getStatus());
        verify(repo, never()).save(any());
    }

    @Test void wrongRouteAndDisabledWritesNeverPersist() {
        var row = new VmIso();
        row.setHostId(7L);
        when(repo.findById(3L)).thenReturn(Optional.of(row));
        assertThrows(BizException.class, () -> service.delete(8L,3L,false,"u"));
        assertThrows(BizException.class, () -> service.markFailed(8L,3L,"test","u"));
        org.mockito.Mockito.doThrow(new BizException(403,"disabled")).when(managed).assertWritable(7L,"u");
        assertThrows(BizException.class, () -> service.registerExisting(7L,"iso","debian","/srv/test.iso","","u"));
        verify(repo, never()).save(any());
        verify(repo, never()).delete(any());
    }
}
