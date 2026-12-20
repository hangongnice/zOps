package com.aiops.managed.share;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 探测解析与「参数校验先于远端命令」。
 *
 * <p>这里断言的数字直接决定页面上的按钮能不能点：认错的最大代价不是显示难看，
 * 而是让用户以为平台能管一台根本没装 Samba 的机器，或者让一个非法参数
 * 走到 SSH 那一层。
 */
class ShareServiceProbeTest {

    private final ManagedExecutor exec = mock(ManagedExecutor.class);
    private final FileShareRepo repo = mock(FileShareRepo.class);
    private final ShareService service = new ShareService(exec, repo);

    @BeforeEach
    void stubRequire() {
        when(exec.require(anyLong(), anyString())).thenReturn(host());
    }

    private static Host host() {
        Host h = new Host();
        h.setId(7L);
        h.setName("lab-01");
        return h;
    }

    private static final String FULL_PROBE = String.join("\n",
        "@@SMB_BIN", "/usr/sbin/smbd",
        "@@SMB_ACTIVE", "active",
        "@@SMB_ENABLED", "enabled",
        "@@SMB_CONF",
        "[global]",
        "   workgroup = WORKGROUP",
        "",
        "[public]",
        "   path = /srv/public",
        "",
        "# aiops-managed begin",
        "[docs]",
        "   path = /srv/docs",
        "   read only = yes",
        "# aiops-managed end",
        "@@SMB_TESTPARM", "Load smb config files from /etc/samba/smb.conf",
        "@@WEBDAV_BIN", "/usr/bin/rclone",
        "@@WEBDAV_UNITS",
        "== FILE /etc/systemd/system/aiops-managed-webdav-media.service",
        "# aiops-managed",
        "[Service]",
        "ExecStart=/usr/bin/rclone serve webdav /srv/media --addr 0.0.0.0:8081 --read-only",
        "== ACTIVE active",
        "@@FTP_BIN", "/usr/sbin/vsftpd",
        "@@FTP_ACTIVE", "inactive",
        "@@FTP_ENABLED", "enabled",
        "@@FTP_CONF", "userlist_enable=YES", "userlist_deny=NO",
        "@@FTP_USERS", "alice", "bob",
        "@@FTP_LOGIN", "alice",
        "");

    @Test
    void statusReportsAllThreeKinds() {
        ShareModels.Status st = service.parseStatus(host(), FULL_PROBE);

        assertEquals(7L, st.hostId());
        assertEquals("lab-01", st.hostName());
        assertEquals(3, st.kinds().size());

        ShareModels.KindState smb = st.kinds().get(0);
        assertEquals("SMB", smb.kind());
        assertTrue(smb.installed());
        assertTrue(smb.running());
        assertTrue(smb.enabled());
        assertEquals(2, smb.entryCount(), "只数共享段，[global] 不算");

        ShareModels.KindState dav = st.kinds().get(1);
        assertTrue(dav.installed());
        assertTrue(dav.running(), "有一个单元 active 就算 WebDAV 在跑");
        assertEquals(1, dav.entryCount());

        ShareModels.KindState ftp = st.kinds().get(2);
        assertTrue(ftp.installed());
        assertFalse(ftp.running());
        assertEquals(2, ftp.entryCount());
    }

    @Test
    void statusReportsNotInstalledWhenBinariesMissing() {
        String empty = "@@SMB_BIN\n@@SMB_ACTIVE\n@@SMB_ENABLED\n@@SMB_CONF\n@@SMB_TESTPARM\n"
            + "@@WEBDAV_BIN\n@@WEBDAV_UNITS\n@@FTP_BIN\n@@FTP_ACTIVE\n@@FTP_ENABLED\n"
            + "@@FTP_CONF\n@@FTP_USERS\n@@FTP_LOGIN\n";
        ShareModels.Status st = service.parseStatus(host(), empty);
        for (ShareModels.KindState k : st.kinds()) {
            assertFalse(k.installed(), k.kind() + " 没装时不能报已安装");
            assertFalse(k.running());
            assertEquals(0, k.entryCount());
            assertFalse(k.note().isBlank(), "不可用时必须说明原因");
            assertFalse(k.installHint().isBlank());
        }
    }

    @Test
    void smbEntriesMarkForeignSharesUnmanaged() {
        ShareModels.Entries e = service.entriesOf(host(), FULL_PROBE, ShareKind.SMB);
        assertEquals(2, e.items().size());

        ShareModels.Entry pub = e.items().get(0);
        assertEquals("public", pub.name());
        assertFalse(pub.managed(), "标记区块外的共享只能看，不能删");
        assertTrue(pub.note().contains("主机原有"));

        ShareModels.Entry docs = e.items().get(1);
        assertTrue(docs.managed());
        assertEquals(Boolean.TRUE, docs.readonly());
    }

    @Test
    void webdavEntriesOnlyListManagedUnits() {
        ShareModels.Entries e = service.entriesOf(host(), FULL_PROBE, ShareKind.WEBDAV);
        assertEquals(1, e.items().size());
        assertEquals("media", e.items().get(0).name());
        assertEquals("/srv/media", e.items().get(0).path());
        assertTrue(e.items().get(0).managed());
        assertEquals("active", e.items().get(0).state());
        assertTrue(e.items().get(0).note().contains("8081"));
    }

    @Test
    void ftpEntriesExplainWhitelistVersusBlacklist() {
        ShareModels.Entries e = service.entriesOf(host(), FULL_PROBE, ShareKind.FTP);
        // userlist_deny=NO → 是允许名单
        assertTrue(e.mode().contains("允许名单"));
        assertEquals(2, e.items().size());
        assertEquals("alice", e.items().get(0).name());
        assertTrue(e.items().get(0).note().contains("有同名登录账号"));
        assertTrue(e.items().get(1).note().contains("无同名账号"));
        // FTP 是只读展示：任何一条都不标 managed
        assertTrue(e.items().stream().noneMatch(ShareModels.Entry::managed));
    }

    @Test
    void entriesReportTheProbedServiceState() {
        assertTrue(service.entriesOf(host(), FULL_PROBE, ShareKind.SMB).running());
        assertTrue(service.entriesOf(host(), FULL_PROBE, ShareKind.WEBDAV).running());
        assertFalse(service.entriesOf(host(), FULL_PROBE, ShareKind.FTP).running());
        String ftpRunning = FULL_PROBE.replace("@@FTP_ACTIVE\ninactive", "@@FTP_ACTIVE\nactive");
        assertTrue(service.entriesOf(host(), ftpRunning, ShareKind.FTP).running());
    }

    @Test
    void ftpCreateIsAlwaysRejected() {
        BizException e = assertThrows(BizException.class, () -> service.createEntry(7L, "alice",
            ShareKind.FTP, new ShareModels.Form("carol", "/srv/carol", false, "", null)));
        assertTrue(e.getMessage().contains("新建账号") || e.getMessage().contains("user_list"));
        // 拒绝必须是本地的：不能往目标机写任何东西
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void invalidNameIsRejectedBeforeAnyRemoteCommand() {
        for (String bad : new String[]{"a b", "../x", "a;id", ""}) {
            assertThrows(BizException.class, () -> service.createEntry(7L, "alice",
                ShareKind.SMB, new ShareModels.Form(bad, "/srv/x", true, "", null)));
        }
        // 名字不合法时连「读现有配置」都不该发生
        verify(exec, never()).read(any(Host.class), anyString(), anyString(), anyString(), anyString());
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void forbiddenPathRejectedBeforeAnyRemoteCommand() {
        for (String bad : new String[]{"/etc", "/etc/samba", "/root", "/proc/1"}) {
            assertThrows(BizException.class, () -> service.createEntry(7L, "alice",
                ShareKind.SMB, new ShareModels.Form("docs", bad, true, "", null)));
        }
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void serviceActionIsWhitelisted() {
        assertThrows(BizException.class, () -> service.service(7L, "alice", ShareKind.SMB, "poweroff"));
        assertThrows(BizException.class, () -> service.service(7L, "alice", ShareKind.SMB, "disable"));
        verify(exec, never()).write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void webdavHasNoKindWideServiceSwitch() {
        BizException e = assertThrows(BizException.class,
            () -> service.service(7L, "alice", ShareKind.WEBDAV, "restart"));
        assertTrue(e.getMessage().contains("独立单元"));
    }

    @Test
    void entriesExposeServiceNamePerKind() {
        ShareModels.Status st = service.parseStatus(host(), FULL_PROBE);
        assertTrue(st.kinds().get(0).serviceName().contains("smbd"));
        assertTrue(st.kinds().get(2).serviceName().contains("vsftpd"));
    }

    @Test
    void managedOnlySkipsForeignShares() {
        // 主机原有共享绝不能被写进托管区块（写进去就等于平台接管了它）
        var all = ShareParsers.parseSmb(FULL_PROBE);
        var managed = ShareService.managedOnly(all);
        assertEquals(1, managed.size());
        assertEquals("docs", managed.get(0).name());
    }

    /**
     * 同名共享同时出现在主机原有段落与托管区块时，只认平台建的那个。
     *
     * <p>如果按名字取第一个，可能删掉主机原有共享 —— 那等于平台篡改别人的配置。
     */
    @Test
    void deleteTargetsManagedShareEvenWhenNamesCollide() {
        String conf = String.join("\n",
            "[global]",
            "[team]",
            "   path = /srv/host-team",
            "# aiops-managed begin",
            "[team]",
            "   path = /srv/aiops-team",
            "# aiops-managed end",
            "");
        when(exec.read(any(Host.class), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(inv -> {
                String cmd = inv.getArgument(4);
                if (cmd.contains("command -v smbd")) {
                    return "/usr/sbin/smbd\n";
                }
                return cmd.contains("cat /etc/samba/smb.conf") ? conf : "";
            });
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("@@OK");

        service.deleteEntry(7L, "alice", ShareKind.SMB, "team");

        org.mockito.ArgumentCaptor<String> cap =
            org.mockito.ArgumentCaptor.forClass(String.class);
        verify(exec).write(anyLong(), anyString(), anyString(), anyString(), cap.capture());
        String b64 = cap.getValue();
        // 托管区块被清空 → 写入的 base64 是空串（不写任何内容）
        org.junit.jupiter.api.Assertions.assertFalse(b64.contains("W3RlYW1d"),
            "被删的应该是托管区块里的 [team]，主机原有 [team] 不受影响");
    }
}
