package com.aiops.ops;

import com.aiops.common.BizException;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 远端文件路径的准入规则。
 *
 * <p>所有规则都先归一化（压掉冗余斜杠和 {@code .} 段）再匹配，否则
 * {@code /etc//shadow}、{@code /etc/./shadow} 这类 POSIX 等价写法能绕过前缀黑名单。
 * 上传/压缩输出/解压目标共用写规则，下载/压缩源/解压包共用读规则；
 * 列目录只做基础校验，浏览 {@code /proc} 是正当需求。
 */
public final class RemotePathPolicy {

    /**
     * 不允许写入的系统路径：上传是「覆盖写」，打中这些位置等于直接改机器。
     * 条目里的 {@code *} 匹配单个路径段（如 {@code /home/<用户>/.ssh/}）。
     */
    private static final List<String> WRITE_DENY_PREFIXES = List.of(
        "/etc/", "/boot/", "/bin/", "/sbin/", "/lib/", "/lib64/",
        "/usr/bin/", "/usr/sbin/", "/usr/lib/", "/usr/lib64/",
        "/usr/local/bin/", "/usr/local/sbin/", "/usr/local/lib/",
        "/root/.ssh/", "/home/*/.ssh/",
        "/root/.zshrc", "/home/*/.zshrc", "/root/.bashrc", "/root/.profile", "/root/.bash_profile",
        "/home/*/.bashrc", "/home/*/.profile", "/home/*/.bash_profile",
        "/var/spool/cron/", "/var/spool/at/",
        "/var/lib/postgresql/", "/root/.kube/", "/home/*/.kube/",
        "/var/lib/mysql/", "/proc/", "/sys/", "/dev/", "/var/tmp/.aiops-trash/");

    /** 下载屏蔽：口令文件、私钥、认证配置、数据库目录、内核伪文件系统。 */
    private static final List<String> READ_DENY_PREFIXES = List.of(
        "/etc/shadow", "/etc/gshadow", "/etc/sudoers",
        "/etc/ssh/", "/root/.ssh/", "/home/*/.ssh/",
        // 数据库与缓存服务的配置里带明文口令
        "/etc/my.cnf", "/etc/mysql/", "/etc/postgresql/", "/etc/redis.conf",
        // 云凭据与包管理器令牌：泄露等于拿到第三方账号
        "/root/.aws/", "/root/.netrc", "/root/.npmrc", "/root/.pypirc",
        "/root/.git-credentials", "/root/.docker/config.json",
        "/home/*/.aws/", "/home/*/.netrc", "/home/*/.npmrc",
        "/home/*/.pypirc", "/home/*/.git-credentials", "/home/*/.docker/config.json",
        "/var/lib/postgresql/", "/root/.kube/", "/home/*/.kube/",
        "/var/lib/mysql/", "/proc/", "/sys/", "/dev/", "/var/tmp/.aiops-trash/");

    /**
     * 允许作为压缩源的目录白名单。
     *
     * <p>下载黑名单是文件级的，而压缩源可以是目录：{@code tar -czf /tmp/a.tar.gz /etc}
     * 会把整个 /etc（含 shadow 与私钥）打进一个包，下载端只看包路径就绕过去了。
     */
    private static final List<String> ARCHIVE_SOURCE_PREFIXES = List.of(
        "/home/", "/opt/", "/srv/", "/var/www/", "/var/log/", "/var/tmp/",
        "/data/", "/tmp/", "/mnt/", "/media/");

    /**
     * 备注不接受的路径：内核伪文件系统与运行时目录里的路径每次开机都变，
     * 给它们写备注只会留下一堆指向不存在路径的垃圾。
     */
    private static final List<String> REMARK_DENY_PREFIXES = List.of(
        "/proc/", "/sys/", "/dev/", "/run/");

    /** 备注 / 收藏的路径上限，与库表 VARCHAR(1024) 一致。 */
    private static final int MAX_MARK_PATH = 1024;

    private RemotePathPolicy() {
    }

    /** 文件备注的路径：浏览级校验，再拒绝给内核伪文件系统写备注。 */
    public static String remarkPath(String raw) {
        String path = markPath(raw);
        for (String deny : REMARK_DENY_PREFIXES) {
            if (denyMatches(path, deny)) {
                throw new BizException(400, "不能给 " + deny + " 下的路径写备注");
            }
        }
        return path;
    }

    /** 收藏的路径：只要求绝对路径与长度上限 —— 收藏只是书签，不写目标机。 */
    public static String favoritePath(String raw) {
        return markPath(raw);
    }

    private static String markPath(String raw) {
        String path = listPath(raw);
        if (path.length() > MAX_MARK_PATH) {
            throw new BizException(400, "路径过长（上限 " + MAX_MARK_PATH + " 字符）");
        }
        return path;
    }

    /** 浏览目录：只做基础安全校验，不套读写黑名单。 */
    public static String listPath(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(400, "请填写远端路径");
        }
        String path = raw.trim();
        if (!path.startsWith("/")) {
            throw new BizException(400, "请填写绝对路径，例如 /var/log");
        }
        rejectTraversal(path);
        return canonical(path);
    }

    /** 上传目标（旧的单文件上传与分片上传共用写规则）。 */
    public static String uploadTarget(String raw) {
        return writePath(raw);
    }

    /** 下载源。 */
    public static String downloadSource(String raw) {
        return readPath(raw);
    }

    /** 压缩输出包也属于写入。 */
    public static String compressOutput(String raw) {
        return writePath(raw);
    }

    /** 压缩源读规则之外再要求落在数据目录白名单内。 */
    public static String compressSource(String raw) {
        String path = readPath(raw);
        if (!archiveSourceAllowed(path)) {
            throw new BizException(400,
                "出于安全考虑，只能压缩数据目录下的内容：" + path
                    + "（允许 /home、/opt、/srv、/var/www、/var/log、/data 等目录）");
        }
        return path;
    }

    /** 解压的压缩包按读取规则处理。 */
    public static String extractArchive(String raw) {
        return readPath(raw);
    }

    /**
     * 解压目标按写入规则处理；{@code /} 已被写规则拒绝，这里不再重复判断。
     */
    public static String extractTarget(String raw) {
        return writePath(raw);
    }

    /** 列表页标记：该路径既不能写入也不能读取（前端据此置灰）。 */
    public static boolean isRestricted(String path) {
        return WRITE_DENY_PREFIXES.stream().anyMatch(d -> denyMatches(path, d))
            || READ_DENY_PREFIXES.stream().anyMatch(d -> denyMatches(path, d));
    }

    public static String mutableSource(String raw) {
        String path = readPath(writePath(raw));
        String[] parts = path.substring(1).split("/");
        for (var rules : List.of(WRITE_DENY_PREFIXES, READ_DENY_PREFIXES)) {
            for (String rule : rules) {
                String[] target = rule.substring(1).split("/");
                if (parts.length >= target.length) continue;
                int i = 0;
                while (i < parts.length && ("*".equals(target[i]) || target[i].equals(parts[i]))) i++;
                if (i == parts.length) throw new BizException(400, "不能移动或删除包含受保护路径的目录");
            }
        }
        return path;
    }

    private static String writePath(String raw) {
        String path = requireAbsolute(raw, "请填写绝对路径，例如 /tmp/app.log");
        if ("/".equals(path)) {
            throw new BizException(400, "不能直接写入根目录");
        }
        for (String deny : WRITE_DENY_PREFIXES) {
            if (denyMatches(path, deny)) {
                throw new BizException(400, "出于安全考虑，不能上传到 " + deny + " 下");
            }
        }
        return path;
    }

    private static String readPath(String raw) {
        String path = requireAbsolute(raw, "请填写绝对路径，例如 /tmp/app.log");
        for (String deny : READ_DENY_PREFIXES) {
            if (denyMatches(path, deny)) {
                throw new BizException(400, "出于安全考虑，不能下载 " + deny + " 下的文件");
            }
        }
        return path;
    }

    private static String requireAbsolute(String raw, String hint) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(400, "请填写远端路径");
        }
        String path = raw.trim();
        if (!path.startsWith("/")) {
            throw new BizException(400, hint);
        }
        rejectTraversal(path);
        return canonical(path);
    }

    /** 只把独立路径段的 {@code ..} 当目录穿越；文件名里的 a..bak 是合法名字。 */
    private static void rejectTraversal(String path) {
        if (path.indexOf('\0') >= 0
            || Arrays.stream(path.split("/")).anyMatch(".."::equals)) {
            throw new BizException(400, "路径里不能包含 .. 或空字符");
        }
    }

    /**
     * 压掉冗余斜杠与 {@code .} 段：{@code /etc//shadow}、{@code /etc/./shadow}
     * 归一为 {@code /etc/shadow}（POSIX 等价路径）。{@code ..} 已在入口整体拒绝，
     * 所以这里只做纯语法归一，不解析符号链接。
     */
    static String canonical(String path) {
        StringBuilder sb = new StringBuilder(path.length());
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            sb.append('/').append(seg);
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /**
     * 前缀匹配；条目里的 * 匹配单个路径段（例如 /home/用户目录/.ssh/）。
     *
     * <p>黑名单条目统一先剥掉尾斜杠再比较：不带通配的条目按「等于自身 或 以其开头加斜杠」
     * 匹配（/etc 不会误伤 /etcfoo）；带通配的条目允许后面跟「/任意」。
     */
    static boolean denyMatches(String path, String deny) {
        String d = deny.endsWith("/") ? deny.substring(0, deny.length() - 1) : deny;
        if (!d.contains("*")) {
            return path.equals(d) || path.startsWith(d + "/");
        }
        String regex = Pattern.quote(d).replace("*", "\\E[^/]+\\Q") + "(/.*)?";
        return path.matches(regex);
    }

    /** 压缩源是否落在允许的数据目录内（同时接受目录本身与其子路径）。 */
    static boolean archiveSourceAllowed(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        for (String prefix : ARCHIVE_SOURCE_PREFIXES) {
            String bare = prefix.substring(0, prefix.length() - 1);
            if (path.equals(bare) || path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
