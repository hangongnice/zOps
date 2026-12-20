package com.aiops.managed.share;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 共享目录的额外拦截。
 *
 * <p>把 /etc 共享出去等于把整台机器的配置交给网络上的任何人，
 * 所以这里每一条「拒绝」都对应一个真实危险路径。
 */
class SharePathGuardTest {

    @Test
    void acceptsOrdinaryDataPaths() {
        assertEquals("/srv/share", SharePathGuard.requireShareable("/srv/share", "目录"));
        assertEquals("/data/team/docs", SharePathGuard.requireShareable("/data/team/docs", "目录"));
        // 末尾斜杠收敛，避免 /etc/ 这种写法绕过比较
        assertEquals("/srv/share", SharePathGuard.requireShareable("/srv/share/", "目录"));
        assertEquals("/srv/share", SharePathGuard.requireShareable("/srv//share//", "目录"));
    }

    @Test
    void rejectsSystemCriticalRoots() {
        for (String bad : new String[]{
            "/etc", "/etc/", "/etc/samba", "/etc/ssh",
            "/boot", "/boot/grub",
            "/dev", "/dev/shm",
            "/proc", "/proc/1",
            "/sys", "/sys/class",
            "/root", "/root/.ssh",
        }) {
            assertThrows(BizException.class,
                () -> SharePathGuard.requireShareable(bad, "目录"), "应拒绝：" + bad);
        }
    }

    @Test
    void rejectsOtherWholeMachineDirectories() {
        // 这些目录共享出去同样等于交出整机，配置里列了就必须挡住
        for (String bad : new String[]{
            "/bin", "/sbin", "/lib", "/lib64", "/usr", "/usr/local/bin",
            "/var/lib", "/var/lib/mysql", "/run",
        }) {
            assertThrows(BizException.class,
                () -> SharePathGuard.requireShareable(bad, "目录"), "应拒绝：" + bad);
        }
    }

    @Test
    void allowsDirectoriesThatMerelyContainForbiddenWord() {
        // 按路径分量比较而不是子串匹配：这些是正常的业务目录名
        assertEquals("/data/etc-backup",
            SharePathGuard.requireShareable("/data/etc-backup", "目录"));
        assertEquals("/srv/root-data", SharePathGuard.requireShareable("/srv/root-data", "目录"));
        assertEquals("/home/var/lib", SharePathGuard.requireShareable("/home/var/lib", "目录"));
    }

    @Test
    void rejectsRootAndTraversalAndShellMetachars() {
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("/", "目录"));
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("/srv/../../etc", "目录"));
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("/srv/share;id", "目录"));
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("/srv/share$(id)", "目录"));
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("srv/share", "目录"));
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("   ", "目录"));
    }

    @Test
    void caseVariantOfForbiddenPathIsStillRejected() {
        // 文件系统大小写不敏感时 /ETC 就是 /etc
        assertThrows(BizException.class, () -> SharePathGuard.requireShareable("/ETC/samba", "目录"));
    }
}
