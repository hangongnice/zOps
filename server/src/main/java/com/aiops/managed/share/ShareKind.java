package com.aiops.managed.share;

import com.aiops.common.BizException;

import java.util.Locale;

/**
 * 文件共享的三种类型。
 *
 * <p>kind 是路由路径的一部分，必须在这里收敛成枚举：路由里的字符串会被拼进
 * systemd 单元名与审计说明，不能直接透传到命令里。
 */
public enum ShareKind {
    SMB("SMB", "SMB / Samba", "smbd", "apt install samba samba-common-bin"),
    WEBDAV("WEBDAV", "WebDAV", "aiops-managed-webdav.service", "apt install rclone"),
    FTP("FTP", "FTP / vsftpd", "vsftpd", "apt install vsftpd");

    private final String code;
    private final String label;
    private final String unit;
    private final String installHint;

    ShareKind(String code, String label, String unit, String installHint) {
        this.code = code;
        this.label = label;
        this.unit = unit;
        this.installHint = installHint;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    /** systemd 单元名。SMB 在 Debian 是 smbd、RHEL 是 smb，执行时另行兜底。 */
    public String unit() {
        return unit;
    }

    String installHint(String manager) {
        return "dnf".equals(manager) || "yum".equals(manager) ? manager + " install " + packages(manager) : installHint;
    }

    String binary() {
        return switch (this) { case SMB -> "smbd"; case WEBDAV -> "rclone"; case FTP -> "vsftpd"; };
    }

    String packages(String manager) {
        return switch (this) {
            case SMB -> "apt-get".equals(manager) ? "samba samba-common-bin" : "samba samba-common-tools";
            case WEBDAV -> "rclone";
            case FTP -> "vsftpd";
        };
    }

    /** 路径参数 → 枚举。认不出就 400，不做猜测。 */
    public static ShareKind parse(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        return switch (v) {
            case "SMB", "SAMBA" -> SMB;
            case "WEBDAV", "DAV" -> WEBDAV;
            case "FTP" -> FTP;
            default -> throw new BizException(400, "共享类型只能是 SMB / WEBDAV / FTP");
        };
    }
}
