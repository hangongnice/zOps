package com.aiops.managed.share;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;

import java.util.List;
import java.util.Locale;

/**
 * 共享目录的额外校验。
 *
 * <p>{@link ManagedArgs#absPath} 只保证「是个规范的绝对路径」，
 * 但把 {@code /etc} 共享出去等于把整机配置交给网络上的任何人，
 * {@code /root} 与 {@code /proc} 同理。所以这里再加一层「系统关键路径」黑名单。
 *
 * <p>为什么这一处用黑名单（而其它地方用白名单）：这些路径是**固定且封闭**的
 * 一组系统目录，不随发行版变化；同时目录名允许出现在中间层级
 * （例如 {@code /data/etc-backup} 是合法的），一刀切子串匹配会把正常目录也拦掉。
 * 因此按「路径分量逐段比较」而不是字符串前缀匹配。
 */
public final class SharePathGuard {

    private SharePathGuard() {}

    /** 不允许作为共享根的系统目录。连同它们的任意子目录一起拒绝。 */
    static final List<String> FORBIDDEN = List.of(
        "/etc", "/boot", "/dev", "/proc", "/sys", "/root",
        // 以下几条同属「共享出去就等于交出整机」的目录，一起挡住
        "/bin", "/sbin", "/lib", "/lib32", "/lib64", "/usr", "/var/lib", "/var/run", "/run");

    /**
     * 校验共享目录。
     *
     * @return 规范化后的绝对路径（重复斜杠已收敛、末尾斜杠已去掉）
     * @throws BizException 不是绝对路径、含 {@code ..}、或落在系统关键目录里
     */
    public static String requireShareable(String raw, String label) {
        String path = ManagedArgs.absPath(raw, label);
        // 末尾斜杠去掉再比，否则 /etc/ 会漏过（absPath 不处理尾斜杠）
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.length() <= 1) {
            throw new BizException(400, label + "不能是根目录 /");
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String bad : FORBIDDEN) {
            if (lower.equals(bad) || lower.startsWith(bad + "/")) {
                throw new BizException(400,
                    label + "不能是 " + bad + " 或其子目录（共享出去等于把系统配置交给网络上的任何人）");
            }
        }
        return path;
    }
}
