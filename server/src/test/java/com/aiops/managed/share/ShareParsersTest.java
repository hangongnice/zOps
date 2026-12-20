package com.aiops.managed.share;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置解析与拼装。
 *
 * <p>这些全是纯函数，但每一条都决定「删的时候删对没删对」：
 * 归属标记认错会删掉主机原有共享，读写属性认错会让只读目录变成可写，
 * WebDAV 端口解析错会给 unit 写出错误地址。所以逐项断言。
 */
class ShareParsersTest {

    // ==================== smb.conf 解析 ====================

    private static final String SMB_CONF = String.join("\n",
        "[global]",
        "   workgroup = WORKGROUP",
        "   server string = lab",
        "",
        ";; 主机自带的共享",
        "[public]",
        "   path = /srv/public",
        "   read only = no",
        "   valid users = alice bob",
        "",
        "# aiops-managed begin",
        "# 本区块由智维平台生成；删除后平台将无法再管理这些共享",
        "[docs]",
        "   path = /srv/docs",
        "   read only = yes",
        "   browseable = yes",
        "   valid users = alice",
        "[upload]",
        "   path = /data/upload",
        "   read only = no",
        "# aiops-managed end",
        "",
        "[scratch]",
        "   path = /tmp/scratch",
        "");

    @Test
    void parseSmbKeepsManagedFlagOnlyInsideMarkerBlock() {
        List<ShareParsers.SmbShare> shares = ShareParsers.parseSmb(SMB_CONF);

        // [global] 不是共享，必须被排除
        assertEquals(4, shares.size());
        assertEquals("public", shares.get(0).name());
        assertFalse(shares.get(0).managed(), "标记区块之外的共享属于主机原有");
        assertEquals("docs", shares.get(1).name());
        assertTrue(shares.get(1).managed());
        assertEquals("upload", shares.get(2).name());
        assertTrue(shares.get(2).managed());
        assertEquals("scratch", shares.get(3).name());
        assertFalse(shares.get(3).managed());
    }

    @Test
    void parseSmbReadonlyFollowsSambaDefaults() {
        List<ShareParsers.SmbShare> shares = ShareParsers.parseSmb(SMB_CONF);
        // 没写 read only 的默认是只读（Samba 的默认值）
        assertTrue(shares.get(0).readonly() ^ true, "public 写了 read only = no，应为可写");
        assertFalse(shares.get(0).readonly());
        assertTrue(shares.get(1).readonly());
        assertFalse(shares.get(2).readonly());
        assertTrue(shares.get(3).readonly(), "没写这一项时按只读处理");
    }

    @Test
    void parseSmbAcceptsWritableSpelling() {
        String conf = String.join("\n",
            "[a]", "   path = /srv/a", "   writable = yes",
            "[b]", "   path = /srv/b", "   writeable = no",
            "");
        List<ShareParsers.SmbShare> shares = ShareParsers.parseSmb(conf);
        assertFalse(shares.get(0).readonly(), "writable = yes 表示可写");
        assertTrue(shares.get(1).readonly());
    }

    @Test
    void parseSmbHandlesEmptyAndGarbage() {
        assertTrue(ShareParsers.parseSmb(null).isEmpty());
        assertTrue(ShareParsers.parseSmb("").isEmpty());
        assertTrue(ShareParsers.parseSmb("这不是配置\n随便几行\n").isEmpty());
    }

    // ==================== smb.conf 拼装 ====================

    @Test
    void buildSmbBlockWrapsInMarkersAndIncludesSafetyDefaults() {
        String block = ShareParsers.buildSmbBlock(List.of(
            new ShareParsers.SmbShare("docs", "/srv/docs", true, "alice", true),
            new ShareParsers.SmbShare("drop", "/data/drop", false, "", true)));

        assertTrue(block.startsWith(ShareParsers.SMB_BEGIN + "\n"));
        assertTrue(block.endsWith(ShareParsers.SMB_END + "\n"));
        // 结束标记必须是最后一行：拼回去时才会被 awk 准确识别
        assertEquals(3, block.lines().filter(l -> l.startsWith("#")).count(),
            "两行标记 + 一行说明，说明行不允许再出现别的 # 开头行");
        assertTrue(block.contains("[docs]\n   path = /srv/docs\n   read only = yes\n"));
        // 有账号才写 valid users：空账号写出来会让共享对所有人关闭
        assertTrue(block.contains("valid users = alice\n"));
        assertFalse(block.contains("valid users = \n"));
        assertTrue(block.contains("[drop]\n   path = /data/drop\n   read only = no\n"));
    }

    @Test
    void buildSmbBlockIsEmptyWhenNoSharesLeft() {
        // 空区块必须返回空串：留在文件里的空标记块会让下一次 grep 计数失衡
        assertEquals("", ShareParsers.buildSmbBlock(List.of()));
        assertEquals("", ShareParsers.buildSmbBlock(null));
    }

    @Test
    void buildSmbBlockRoundTripsThroughParser() {
        String block = ShareParsers.buildSmbBlock(List.of(
            new ShareParsers.SmbShare("docs", "/srv/docs", true, "alice", true)));
        List<ShareParsers.SmbShare> parsed = ShareParsers.parseSmb(block);
        assertEquals(1, parsed.size());
        assertEquals("docs", parsed.get(0).name());
        assertEquals("/srv/docs", parsed.get(0).path());
        assertTrue(parsed.get(0).readonly());
        assertEquals("alice", parsed.get(0).account());
        assertTrue(parsed.get(0).managed());
    }

    // ==================== WebDAV 单元 ====================

    @Test
    void parseWebdavUnitsOnlyAcceptsMarkedUnits() {
        String raw = String.join("\n",
            "== FILE /etc/systemd/system/aiops-managed-webdav-docs.service",
            "# aiops-managed",
            "[Unit]",
            "Description=aiops-managed WebDAV: docs",
            "",
            "[Service]",
            "ExecStart=/usr/bin/rclone serve webdav /srv/docs --addr 0.0.0.0:8080 --read-only",
            "== ACTIVE active",
            "== FILE /etc/systemd/system/nginx-dav.service",
            "[Service]",
            "ExecStart=/usr/sbin/nginx",
            "== ACTIVE active",
            "");

        List<ShareParsers.WebdavUnit> units = ShareParsers.parseWebdavUnits(raw);
        assertEquals(1, units.size(), "没有 aiops-managed 首行标记的单元不归平台管");
        ShareParsers.WebdavUnit u = units.get(0);
        assertEquals("docs", u.name());
        assertEquals("/srv/docs", u.path());
        assertEquals(8080, u.port());
        assertTrue(u.readonly());
        assertTrue(u.active());
    }

    @Test
    void parseWebdavUnitHandlesAddrEqualsForm() {
        String raw = String.join("\n",
            "== FILE /etc/systemd/system/aiops-managed-webdav-media.service",
            "# aiops-managed",
            "ExecStart=/usr/bin/rclone serve webdav /srv/media --addr=127.0.0.1:9000",
            "== ACTIVE inactive",
            "");
        List<ShareParsers.WebdavUnit> units = ShareParsers.parseWebdavUnits(raw);
        assertEquals(1, units.size());
        assertEquals("/srv/media", units.get(0).path());
        assertEquals(9000, units.get(0).port());
        assertFalse(units.get(0).readonly());
        assertFalse(units.get(0).active());
    }

    @Test
    void parseWebdavUnitsIgnoresForeignFiles() {
        String raw = String.join("\n",
            "== FILE /etc/systemd/system/aiops-managed-webdav-a.service",
            "# aiops-managed",
            "ExecStart=/usr/bin/rclone serve webdav /srv/a --addr 0.0.0.0:1234",
            "== ACTIVE active",
            "");
        // 文件名前缀对不上（例如 aiops-managed-webdav-a.service.bak）时不能当成共享
        assertTrue(ShareParsers.parseWebdavUnits(raw).size() == 1);
        assertTrue(ShareParsers.parseWebdavUnits(
            raw.replace("aiops-managed-webdav-a.service", "webdav-a.service")).isEmpty());
    }

    @Test
    void buildWebdavUnitHasNoCredentialsAndKeepsReadonly() {
        String unit = ShareParsers.buildWebdavUnit("docs", "/srv/docs", 8080, true,
            "/usr/bin/rclone");
        assertTrue(unit.startsWith("# aiops-managed\n"));
        assertTrue(unit.contains("ExecStart=/usr/bin/rclone serve webdav /srv/docs --addr 0.0.0.0:8080 --read-only"));
        assertTrue(unit.contains("WantedBy=multi-user.target"));
        // 不带任何凭据参数：口令写进 unit 会同时出现在审计的命令原文里
        assertFalse(unit.toLowerCase().contains("--pass"));
        assertFalse(unit.toLowerCase().contains("--user"));
        assertFalse(unit.toLowerCase().contains("password"));
    }

    @Test
    void buildWebdavUnitRejectsSuspiciousBinaryPath() {
        String unit = ShareParsers.buildWebdavUnit("docs", "/srv/docs", 8080, false,
            "/usr/bin/rclone; rm -rf /");
        assertTrue(unit.contains("ExecStart=/usr/bin/rclone serve webdav"));
        assertFalse(unit.contains("rm -rf"));
    }

    @Test
    void buildWebdavUnitOmitsFlagWhenWritable() {
        String unit = ShareParsers.buildWebdavUnit("docs", "/srv/docs", 8080, false,
            "/usr/bin/rclone");
        assertFalse(unit.contains("--read-only"));
    }

    // ==================== vsftpd ====================

    @Test
    void ftpUserlistSemanticsFollowVsftpdDefaults() {
        // vsftpd 的默认：名单开启时是「拒绝名单」
        assertFalse(ShareParsers.ftpUserlistEnabled(""));
        assertTrue(ShareParsers.ftpUserlistDeny(""));
        assertTrue(ShareParsers.ftpUserlistEnabled("userlist_enable=YES\n"));
        assertFalse(ShareParsers.ftpUserlistDeny("userlist_enable=YES\nuserlist_deny=NO\n"));
        assertFalse(ShareParsers.ftpUserlistEnabled("userlist_enable=NO\n"));
    }

    @Test
    void ftpUserlistIgnoresCommentedOutLines() {
        assertFalse(ShareParsers.ftpUserlistEnabled("# userlist_enable=YES\n"));
        assertTrue(ShareParsers.ftpUserlistDeny("  # userlist_deny=NO\n"));
    }

    @Test
    void linesStripsCommentsAndBlanks() {
        assertEquals(List.of("alice", "bob"), ShareParsers.lines("\n# 注释\nalice\n\n bob \n"));
        assertEquals(List.of(), ShareParsers.lines(null));
    }

    // ==================== 段落截取 ====================

    @Test
    void sectionStopsAtNextMarker() {
        String raw = "@@A\nline1\n@@B\nline2\n";
        assertEquals("\nline1\n", ShareParsers.section(raw, "@@A", "@@B"));
        assertEquals("\nline2\n", ShareParsers.section(raw, "@@B", null));
        assertEquals("", ShareParsers.section(raw, "@@MISSING", "@@B"));
    }

    // ==================== kind 解析 ====================

    @Test
    void kindParseIsCaseInsensitiveAndRejectsOthers() {
        assertEquals(ShareKind.SMB, ShareKind.parse("smb"));
        assertEquals(ShareKind.SMB, ShareKind.parse("Samba"));
        assertEquals(ShareKind.WEBDAV, ShareKind.parse("webdav"));
        assertEquals(ShareKind.FTP, ShareKind.parse(" FTP "));
        BizException e = assertThrows(BizException.class, () -> ShareKind.parse("nfs"));
        assertTrue(e.getMessage().contains("SMB"));
    }
}
