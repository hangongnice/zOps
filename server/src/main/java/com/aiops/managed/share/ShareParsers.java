package com.aiops.managed.share;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 文件共享的配置文本解析与拼装。
 *
 * <p>解析目标机上的 smb.conf、systemd 单元与 vsftpd 名单；拼装要写回去的托管区块。
 * 全部是纯函数，不碰 SSH —— 配置拼错会直接改坏目标机的共享，这里必须能单测。
 *
 * <p>拼装只输出平台自己的托管区块，**不复述主机上其它段落的原文**：
 * 删除或新增共享时都是「整块重建」，主机原有配置由目标机上的 awk 原样保留。
 */
final class ShareParsers {

    private ShareParsers() {}

    /** SMB 文件里的托管区块开始行。只认这一行起、结束行止的内容。 */
    static final String SMB_BEGIN = "# aiops-managed begin";
    static final String SMB_END = "# aiops-managed end";

    /** 一个 smb.conf 共享段（[global] 除外）。 */
    record SmbShare(String name, String path, boolean readonly, String account, boolean managed) {}

    /** 一个平台托管的 WebDAV systemd 单元。 */
    record WebdavUnit(String name, String path, int port, boolean readonly, boolean active) {}

    // ---------------- smb.conf ----------------

    /**
     * 解析 smb.conf 的所有共享段。
     *
     * <p>readonly 的默认值与 Samba 一致（默认只读）：只有明确写
     * {@code read only = no} 或 {@code writeable = yes} 才算可写。
     * managed 由「段头是否落在托管标记区块内」决定，不由数据库决定 ——
     * 判断「能不能删」必须以目标机上的真实配置为准。
     */
    static List<SmbShare> parseSmb(String conf) {
        List<SmbShare> out = new ArrayList<>();
        boolean inManaged = false;
        String name = null;
        String path = "";
        boolean readonly = true;
        String account = "";
        boolean managed = false;

        for (String raw : (conf == null ? "" : conf).split("\n")) {
            String line = raw.trim();
            if (SMB_BEGIN.equals(line)) {
                inManaged = true;
                continue;
            }
            if (SMB_END.equals(line)) {
                inManaged = false;
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                if (name != null) {
                    out.add(new SmbShare(name, path, readonly, account, managed));
                }
                name = line.substring(1, line.length() - 1).trim();
                path = "";
                // 新段默认只读：主机上没写这一项时按 Samba 的默认值处理
                readonly = true;
                account = "";
                managed = inManaged;
                continue;
            }
            if (name == null || line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(eq + 1).trim();
            switch (key) {
                case "path" -> path = value;
                case "read only", "readonly" -> readonly = !isNo(value);
                case "writeable", "writable", "write ok" -> readonly = !isYes(value);
                case "valid users" -> account = value;
                default -> { }
            }
        }
        if (name != null) {
            out.add(new SmbShare(name, path, readonly, account, managed));
        }
        out.removeIf(s -> "global".equalsIgnoreCase(s.name()));
        return out;
    }

    /**
     * 拼装托管区块。共享列表为空时返回空串（= 把区块整个删掉）。
     *
     * <p>输出里的名字、路径、账号都已过 {@code ManagedArgs} 白名单校验，
     * 且都被限制为不含换行的单行值。
     */
    static String buildSmbBlock(List<SmbShare> shares) {
        if (shares == null || shares.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(SMB_BEGIN).append('\n');
        sb.append("# 本区块由智维平台生成；删除后平台将无法再管理这些共享\n");
        for (SmbShare s : shares) {
            sb.append('[').append(s.name()).append("]\n");
            sb.append("   path = ").append(s.path()).append('\n');
            sb.append("   read only = ").append(s.readonly() ? "yes" : "no").append('\n');
            sb.append("   browseable = yes\n");
            if (s.account() != null && !s.account().isBlank()) {
                sb.append("   valid users = ").append(s.account().trim()).append('\n');
            }
        }
        sb.append(SMB_END).append('\n');
        return sb.toString();
    }

    // ---------------- WebDAV systemd 单元 ----------------

    /**
     * 解析探测输出里的 WebDAV 单元列表。
     *
     * <p>只收带 {@code # aiops-managed} 首行标记的单元：平台上没建过的
     * rclone / nginx 服务一律不展示，免得用户以为能从平台停掉它们。
     */
    static List<WebdavUnit> parseWebdavUnits(String raw) {
        List<WebdavUnit> out = new ArrayList<>();
        String currentName = null;
        String active = "";
        StringBuilder body = new StringBuilder();

        for (String line : (raw == null ? "" : raw).split("\n")) {
            String s = line.trim();
            if (s.startsWith("== FILE ")) {
                currentName = unitNameOf(s.substring("== FILE ".length()).trim());
                active = "";
                body.setLength(0);
                continue;
            }
            if (s.startsWith("== ACTIVE ")) {
                active = s.substring("== ACTIVE ".length()).trim();
                if (currentName != null) {
                    WebdavUnit unit = toWebdavUnit(currentName, body.toString(), active);
                    if (unit != null) {
                        out.add(unit);
                    }
                }
                currentName = null;
                body.setLength(0);
                continue;
            }
            if (currentName != null) {
                body.append(line).append('\n');
            }
        }
        return out;
    }

    /** 由单元文件名反推共享名：/etc/systemd/system/aiops-managed-webdav-<name>.service */
    private static String unitNameOf(String path) {
        String base = path.substring(path.lastIndexOf('/') + 1);
        String prefix = "aiops-managed-webdav-";
        if (!base.startsWith(prefix) || !base.endsWith(".service")) {
            return null;
        }
        return base.substring(prefix.length(), base.length() - ".service".length());
    }

    private static WebdavUnit toWebdavUnit(String name, String body, String active) {
        boolean marked = false;
        String path = "";
        int port = 0;
        boolean readonly = false;
        for (String raw : body.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("# aiops-managed")) {
                marked = true;
                continue;
            }
            if (!line.startsWith("ExecStart=")) {
                continue;
            }
            String[] parts = line.substring("ExecStart=".length()).trim().split("\\s+");
            for (int i = 0; i < parts.length; i++) {
                // "serve webdav" 之后的第一个非选项参数就是目录
                if (i >= 2 && "serve".equals(parts[i - 2]) && "webdav".equals(parts[i - 1])
                    && !parts[i].startsWith("-")) {
                    path = unquote(parts[i]);
                }
                if ("--read-only".equals(parts[i])) {
                    readonly = true;
                }
                if ("--addr".equals(parts[i]) && i + 1 < parts.length) {
                    String addr = unquote(parts[i + 1]);
                    int colon = addr.lastIndexOf(':');
                    if (colon >= 0) {
                        try {
                            port = Integer.parseInt(addr.substring(colon + 1));
                        } catch (NumberFormatException ignored) {
                            port = 0;
                        }
                    }
                }
                if (parts[i].startsWith("--addr=")) {
                    String addr = unquote(parts[i].substring("--addr=".length()));
                    int colon = addr.lastIndexOf(':');
                    if (colon >= 0) {
                        try {
                            port = Integer.parseInt(addr.substring(colon + 1));
                        } catch (NumberFormatException ignored) {
                            port = 0;
                        }
                    }
                }
            }
        }
        if (!marked) {
            return null;
        }
        return new WebdavUnit(name, path, port, readonly, "active".equals(active));
    }

    /**
     * 拼装一个 WebDAV 单元。
     *
     * <p>刻意不带任何认证参数：口令写进 systemd 单元会同时出现在审计的命令原文里，
     * 而审计的脱敏规则只认 password/passwd 这类键名，认不出 {@code --pass}。
     * 与其冒把口令落库的风险，不如不支持认证 —— 页面会明确提示这是无认证服务，
     * 默认只读，并建议用防火墙限制来源。
     */
    static String buildWebdavUnit(String name, String path, int port, boolean readonly,
                                  String rcloneBin) {
        String bin = rcloneBin == null || !rcloneBin.matches("^/[A-Za-z0-9._/-]+$")
            ? "/usr/bin/rclone" : rcloneBin;
        return "# aiops-managed\n"
            + "[Unit]\n"
            + "Description=aiops-managed WebDAV: " + name + "\n"
            + "After=network-online.target\n"
            + "Wants=network-online.target\n"
            + "\n"
            + "[Service]\n"
            + "Type=simple\n"
            + "ExecStart=" + bin + " serve webdav " + path
            + " --addr 0.0.0.0:" + port
            + (readonly ? " --read-only" : "")
            + "\n"
            + "Restart=on-failure\n"
            + "\n"
            + "[Install]\n"
            + "WantedBy=multi-user.target\n";
    }

    // ---------------- vsftpd ----------------

    /**
     * 解析 vsftpd 的开关：只取页面要解释语义的几项，其余原样忽略。
     */
    static boolean ftpUserlistEnabled(String conf) {
        return flag(conf, "userlist_enable", false);
    }

    /** true = 名单是拒绝名单（userlist_deny=YES，vsftpd 的默认值）；false = 允许名单。 */
    static boolean ftpUserlistDeny(String conf) {
        return flag(conf, "userlist_deny", true);
    }

    private static boolean flag(String conf, String key, boolean defaultValue) {
        for (String line : (conf == null ? "" : conf).split("\n")) {
            String s = line.trim();
            int eq = s.indexOf('=');
            if (eq > 0 && s.substring(0, eq).trim().equalsIgnoreCase(key)) {
                return isYes(s.substring(eq + 1).trim());
            }
        }
        return defaultValue;
    }

    /** 把一行一个账号的输出拆成列表，去空行、去注释。 */
    static List<String> lines(String raw) {
        List<String> out = new ArrayList<>();
        for (String line : (raw == null ? "" : raw).split("\n")) {
            String s = line.trim();
            if (!s.isEmpty() && !s.startsWith("#")) {
                out.add(s);
            }
        }
        return out;
    }

    // ---------------- 小工具 ----------------

    private static boolean isYes(String v) {
        String s = v.trim().toLowerCase(Locale.ROOT);
        return "yes".equals(s) || "true".equals(s) || "1".equals(s) || "on".equals(s);
    }

    private static boolean isNo(String v) {
        String s = v.trim().toLowerCase(Locale.ROOT);
        return "no".equals(s) || "false".equals(s) || "0".equals(s) || "off".equals(s);
    }

    private static String unquote(String v) {
        String s = v.trim();
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
            || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /** 从探测输出里截取 @@SECTION 之间的内容；找不到返回空串。 */
    static String section(String raw, String start, String end) {
        if (raw == null) {
            return "";
        }
        int from = raw.indexOf(start);
        if (from < 0) {
            return "";
        }
        from += start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        if (to < 0) {
            to = raw.length();
        }
        return raw.substring(from, to);
    }
}
