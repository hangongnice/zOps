package com.aiops.ops;

import com.aiops.common.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 文件传输路径校验的回归。
 *
 * <p>重点钉住「冗余写法绕不过黑名单」：{@code /etc//shadow}、{@code /etc/./shadow}
 * 在远端就是 {@code /etc/shadow}，但按原始字符串做前缀匹配看不到它们 ——
 * 路径策略必须先归一化（{@link RemotePathPolicy#canonical}）再匹配。
 */
class FileTransferPathTest {

    @Test
    @DisplayName("冗余斜杠的敏感路径必须被黑名单拦下（下载 /etc//shadow）")
    void doubleSlashDoesNotBypassDownloadDeny() {
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/etc//shadow"));
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/etc/./shadow"));
    }

    @Test
    @DisplayName("点段与冗余斜杠组合的敏感路径必须被拦下（下载 /etc/./ssh/config）")
    void dotSegmentDoesNotBypassDownloadDeny() {
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/etc/./ssh/config"));
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/home//deployer/.ssh/id_rsa"));
    }

    @Test
    @DisplayName("归一化后命中上传黑名单（上传 /etc//nginx/nginx.conf）")
    void doubleSlashDoesNotBypassUploadDeny() {
        assertThrows(BizException.class,
            () -> RemotePathPolicy.uploadTarget("/etc//nginx/nginx.conf"));
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/proc/./self/environ"));
    }

    @Test
    @DisplayName("普通路径归一化后原样可用，不误伤")
    void normalPathsPassThrough() {
        assertEquals("/tmp/app.log",
            RemotePathPolicy.uploadTarget("//tmp//app.log"));
        assertEquals("/var/log/messages",
            RemotePathPolicy.downloadSource("/var/./log//messages"));
    }

    @Test
    @DisplayName("canonical：压掉冗余斜杠与点段，根路径保持根")
    void canonicalNormalization() {
        assertEquals("/etc/shadow", RemotePathPolicy.canonical("/etc//shadow"));
        assertEquals("/etc/shadow", RemotePathPolicy.canonical("/etc/./shadow"));
        assertEquals("/a/b", RemotePathPolicy.canonical("/a/./b//"));
        assertEquals("/", RemotePathPolicy.canonical("/"));
        assertEquals("/", RemotePathPolicy.canonical("//./"));
        // 文件名里的 .. 是合法名字，不参与归一化（入口已拒绝独立 .. 段）
        assertEquals("/tmp/a..bak", RemotePathPolicy.canonical("/tmp/a..bak"));
    }

    @Test
    @DisplayName("denyMatches 原有语义不回归：/etc 不误伤 /etcfoo")
    void denyPrefixDoesNotOverreach() {
        assertEquals(false, RemotePathPolicy.denyMatches("/etcfoo", "/etc/"));
        assertEquals(true, RemotePathPolicy.denyMatches("/etc/passwd", "/etc/"));
        assertEquals(true, RemotePathPolicy.denyMatches("/etc", "/etc/"));
        assertEquals(true,
            RemotePathPolicy.denyMatches("/home/u/.ssh/authorized_keys", "/home/*/.ssh/"));
        assertEquals(false,
            RemotePathPolicy.denyMatches("/home/u/.sshx/file", "/home/*/.ssh/"));
    }

    /**
     * 浏览目录不该套下载黑名单。
     *
     * <p>之前 /list 用的是下载校验，导致 /proc、/sys、/dev 连展开都不行 ——
     * 但「看一眼 /proc 里有什么」是正当需求，只有下载里面的文件才需要拦。
     */
    @Test
    @DisplayName("列目录允许浏览 /proc、/sys、/dev，下载仍然拦")
    void listPathAllowsProcButDownloadDoesNot() {
        assertEquals("/proc", RemotePathPolicy.listPath("/proc"));
        assertEquals("/sys/class/net", RemotePathPolicy.listPath("/sys//class/net"));
        assertEquals("/dev", RemotePathPolicy.listPath("/dev"));

        // 下载照旧被拦
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/proc/self/environ"));
        assertThrows(BizException.class,
            () -> RemotePathPolicy.downloadSource("/dev/sda"));

        // 基础校验仍然生效
        assertThrows(BizException.class,
            () -> RemotePathPolicy.listPath("relative/path"));
        assertThrows(BizException.class,
            () -> RemotePathPolicy.listPath("/tmp/../../etc"));
    }

    /**
     * 压缩/解压要把路径拼进 shell 命令 —— 引号包裹是唯一的防线。
     *
     * <p>文件名里带 {@code ;}、反引号、{@code $()} 时，如果不转义就能拼出第二条命令。
     */
    @Test
    @DisplayName("shellQuote：含分号/反引号/单引号的路径被安全包裹")
    void shellQuoteNeutralizesInjection() {
        assertEquals("'/tmp/a b.txt'", FileTransferController.shellQuote("/tmp/a b.txt"));
        assertEquals("'/tmp/a;rm -rf /'",
            FileTransferController.shellQuote("/tmp/a;rm -rf /"));
        assertEquals("'/tmp/$(whoami)'",
            FileTransferController.shellQuote("/tmp/$(whoami)"));
        assertEquals("'/tmp/`id`'", FileTransferController.shellQuote("/tmp/`id`"));
        // 内部单引号用 '\'' 断开再接上，shell 还原后仍是原字符串
        assertEquals("'/tmp/it'\\''s'", FileTransferController.shellQuote("/tmp/it's"));
    }

    @Test
    @DisplayName("shellQuote 后的参数不会被 shell 拆成多个词")
    void shellQuoteKeepsOneArgument() {
        String q = FileTransferController.shellQuote("/tmp/my file;rm -rf /");
        assertEquals(true, q.startsWith("'") && q.endsWith("'"));
        // 关键性质：原始内容里没有裸露的单引号时，包裹后单引号必然成对
        assertEquals(2, q.chars().filter(c -> c == '\'').count());

        // 含单引号时转义成 '\''：仍然是「结束-转义-重开」的合法形态
        String q2 = FileTransferController.shellQuote("/tmp/it's");
        assertEquals("'/tmp/it'\\''s'", q2);
    }

    @org.junit.jupiter.api.Test void parentOfProtectedDirectoryCannotBeMoved() {
        for (String name : java.util.List.of("/root", "/home/fixture", "/var/lib", "/var/spool"))
            org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
                () -> com.aiops.ops.RemotePathPolicy.mutableSource(name));
        org.junit.jupiter.api.Assertions.assertEquals("/srv/demo", com.aiops.ops.RemotePathPolicy.mutableSource("/srv/demo"));
    }
}
