package com.aiops.managed.share;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 写命令的拼装。
 *
 * <p>这里检查的是「发给目标机的那行命令长什么样」：参数有没有被引号包住、
 * 校验与回滚在不在、有没有用 heredoc（拼接后终止符会失效）、
 * 主机原有共享有没有被写进托管区块。
 */
class ShareServiceCommandTest {

    private final ManagedExecutor exec = mock(ManagedExecutor.class);
    private final FileShareRepo repo = mock(FileShareRepo.class);
    private final ShareService service = new ShareService(exec, repo);

    /** 目标机上的 smb.conf：一个主机原有共享 + 一个平台建的共享。 */
    private static final String SMB_CONF = String.join("\n",
        "[global]",
        "   workgroup = WORKGROUP",
        "[public]",
        "   path = /srv/public",
        "# aiops-managed begin",
        "[docs]",
        "   path = /srv/docs",
        "   read only = yes",
        "# aiops-managed end",
        "");

    @BeforeEach
    void stub() {
        Host h = new Host();
        h.setId(7L);
        h.setName("lab-01");
        when(exec.require(anyLong(), anyString())).thenReturn(h);
        // 探测 smbd 与读 smb.conf 都走 read
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(inv -> {
                String cmd = inv.getArgument(4);
                if (cmd.contains("command -v smbd")) {
                    return "/usr/sbin/smbd\n";
                }
                if (cmd.contains("cat /etc/samba/smb.conf")) {
                    return SMB_CONF;
                }
                return "";
            });
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("@@OK");
    }

    @Test
    void smbCreateValidatesBacksUpAndRollsBack() {
        service.createEntry(7L, "alice", ShareKind.SMB,
            new ShareModels.Form("team", "/srv/team", false, "alice", null));

        String cmd = capturedWrite();
        // 三件套：备份 → testparm 校验 → 失败恢复
        assertTrue(cmd.contains("cp -a \"$conf\" \"$conf.aiops-bak\""), "必须先备份");
        assertTrue(cmd.contains("testparm -s \"$conf\""), "必须用 testparm 校验");
        assertTrue(cmd.contains("mv -f \"$conf.aiops-bak\" \"$conf\""), "校验失败必须回滚");
        // 不使用 heredoc：整条命令用 ";" 拼成一行，heredoc 终止符会失效
        assertFalse(cmd.contains("<<"), "命令里不能出现 heredoc");
        // 不自动重启
        assertFalse(cmd.contains("systemctl restart"));
        assertFalse(cmd.contains("smbcontrol"));
    }

    @Test
    void smbCreateWritesOnlyManagedSharesIntoBlock() {
        service.createEntry(7L, "alice", ShareKind.SMB,
            new ShareModels.Form("team", "/srv/team", false, "alice", null));

        String block = decodedBlock(capturedWrite());
        // 新建的共享在区块里
        assertTrue(block.contains("[team]"));
        assertTrue(block.contains("path = /srv/team"));
        assertTrue(block.contains("read only = no"));
        assertTrue(block.contains("valid users = alice"));
        // 平台原有托管项保留
        assertTrue(block.contains("[docs]"));
        // 主机原有共享绝不能进托管区块
        assertFalse(block.contains("[public]"), "主机原有共享不许被平台接管");
    }

    @Test
    void smbCreateQuotesAndSanitizesValues() {
        service.createEntry(7L, "alice", ShareKind.SMB,
            new ShareModels.Form("team", "/srv/team", true, "", null));
        String cmd = capturedWrite();
        // base64 值被单引号包住：即使内容含空格或分号也只是一个参数
        Matcher m = Pattern.compile("printf '%s' '([A-Za-z0-9+/=]*)'").matcher(cmd);
        assertTrue(m.find(), "写入应通过 base64 + 单引号，而不是裸值");
        assertTrue(cmd.contains("awk 'BEGIN{s=0}"));
    }

    @Test
    void smbDeleteRemovesOnlyManagedShare() {
        service.deleteEntry(7L, "alice", ShareKind.SMB, "docs");
        String block = decodedBlock(capturedWrite());
        // docs 被删掉，区块仍在（只是变空 → 不写任何内容）
        assertFalse(block.contains("[docs]"));
        assertFalse(block.contains("[public]"));
    }

    @Test
    void smbDeleteOfForeignShareIsRejectedWithoutWrite() {
        com.aiops.common.BizException e = org.junit.jupiter.api.Assertions.assertThrows(
            com.aiops.common.BizException.class,
            () -> service.deleteEntry(7L, "alice", ShareKind.SMB, "public"));
        assertTrue(e.getMessage().contains("主机原有"));
        verify(exec, org.mockito.Mockito.never())
            .write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void webdavCreateWritesMarkedUnitAndDaemonReload() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(inv -> {
                String cmd = inv.getArgument(4);
                if (cmd.contains("command -v rclone")) {
                    return "/usr/bin/rclone\n";
                }
                return "";
            });
        service.createEntry(7L, "alice", ShareKind.WEBDAV,
            new ShareModels.Form("media", "/srv/media", true, "", 8081));

        String cmd = capturedWrite();
        assertTrue(cmd.contains("systemctl daemon-reload"));
        assertTrue(cmd.contains("aiops-managed-webdav-media.service"));
        assertTrue(cmd.contains("base64 -d"));
        assertFalse(cmd.contains("<<"));
        // 不自动启动：建完只是登记，启动由用户点按钮
        assertFalse(cmd.contains("systemctl start"));
        String unit = decodedUnit(cmd);
        assertTrue(unit.startsWith("# aiops-managed\n"));
        assertTrue(unit.contains("--addr 0.0.0.0:8081"));
        assertTrue(unit.contains("--read-only"));
    }

    @Test
    void webdavCreatePortIsValidated() {
        org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
            () -> service.createEntry(7L, "alice", ShareKind.WEBDAV,
                new ShareModels.Form("media", "/srv/media", true, "", 70000)));
        verify(exec, org.mockito.Mockito.never())
            .write(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void serviceStartUsesWhitelistedActionOnly() {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenReturn("");
        service.service(7L, "alice", ShareKind.SMB, "restart");
        String cmd = capturedWrite();
        // smbd 在 RHEL 上叫 smb：两个单元都试，命中一个就算成功
        assertTrue(cmd.contains("for u in smbd smb; do"));
        assertTrue(cmd.contains("systemctl restart \"$u\""));
        assertTrue(cmd.endsWith("echo '@@OK'"));
    }

    /**
     * 回归：命令拼装不能用 "; " 把 shell 块结构串起来。
     *
     * <p>实测 {@code do;} / {@code then;} 在 sh 与 bash 上都是语法错误
     * （"syntax error near unexpected token `;'"），整条命令根本跑不起来。
     * 这类错误本地跑单测看不出来 —— 只有真的连上主机才会暴露。
     */
    @ParameterizedTest
    @ValueSource(strings = {"team", "docs2", "test03"})
    void commandsDoNotContainBrokenBlockSeparators(String name) {
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenAnswer(
            inv -> {
                String cmd = inv.getArgument(4);
                if (cmd.contains("command -v smbd")) {
                    return "/usr/sbin/smbd\n";
                }
                return cmd.contains("cat /etc/samba/smb.conf") ? SMB_CONF : "";
            });

        service.createEntry(7L, "alice", ShareKind.SMB,
            new ShareModels.Form(name, "/srv/" + name, true, "", null));
        service.deleteEntry(7L, "alice", ShareKind.SMB, "docs");
        service.service(7L, "alice", ShareKind.SMB, "start");
        service.service(7L, "alice", ShareKind.FTP, "stop");

        org.mockito.ArgumentCaptor<String> cap =
            org.mockito.ArgumentCaptor.forClass(String.class);
        verify(exec, org.mockito.Mockito.atLeastOnce())
            .write(anyLong(), anyString(), anyString(), anyString(), cap.capture());
        for (String cmd : cap.getAllValues()) {
            assertFalse(cmd.matches("(?s).*\\b(do|then|else);.*"),
                "命令里出现了 do; / then; / else;，shell 会直接语法错误：\n" + cmd);
        }
    }

    // ---------------- 辅助 ----------------

    private String capturedWrite() {
        org.mockito.ArgumentCaptor<String> cap =
            org.mockito.ArgumentCaptor.forClass(String.class);
        verify(exec).write(anyLong(), anyString(), anyString(), anyString(), cap.capture());
        return cap.getValue();
    }

    /** 从命令里取出 base64 段并解码，得到要写进文件的内容。 */
    private static String decodedBlock(String cmd) {
        Matcher m = Pattern.compile("printf '%s' '([A-Za-z0-9+/=]*)' \\| base64 -d")
            .matcher(cmd);
        if (!m.find()) {
            return "";
        }
        return new String(Base64.getDecoder().decode(m.group(1)), StandardCharsets.UTF_8);
    }

    /** WebDAV 场景同理：命令里只有一次 base64 写入。 */
    private static String decodedUnit(String cmd) {
        return decodedBlock(cmd);
    }
}
