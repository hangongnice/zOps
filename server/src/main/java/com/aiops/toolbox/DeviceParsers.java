package com.aiops.toolbox;

import java.net.Inet6Address;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 主机配置命令输出的解析与输入校验。
 *
 * <p>写操作的值最终会拼进 shell 命令，所以先在这里做白名单校验——校验不过就拒绝，
 * 不指望调用方记得转义。
 */
public final class DeviceParsers {

    private DeviceParsers() {}

    /** RFC 1123 主机名：字母数字开头，其余可含点与短横线。 */
    private static final Pattern HOSTNAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]{0,62}");

    /** 时区名形如 Asia/Shanghai、UTC、Etc/GMT+8。 */
    private static final Pattern TIMEZONE = Pattern.compile("[A-Za-z][A-Za-z0-9_+/-]{0,63}");

    public static boolean isValidHostname(String name) {
        return name != null && HOSTNAME.matcher(name).matches() && !name.contains("..");
    }

    public static boolean isValidTimeZone(String tz) {
        return tz != null && TIMEZONE.matcher(tz).matches()
            && !tz.contains("..") && !tz.startsWith("/") && !tz.endsWith("/");
    }

    /** IPv4 或 IPv6 字面量。只用于 DNS 这类"必须是地址"的输入。 */
    private static final Pattern IPV4 =
        Pattern.compile("((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");
    private static final Pattern IPV6_CHARACTERS = Pattern.compile("[0-9A-Fa-f:.]+");

    public static boolean isIpLiteral(String s) {
        if (s == null) return false;
        if (IPV4.matcher(s).matches()) return true;
        if (s.indexOf(':') < 0 || !IPV6_CHARACTERS.matcher(s).matches()) return false;
        try {
            Inet6Address.ofLiteral(s);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 取两个标记之间的内容；找不到起始标记时返回空串。 */
    public static String between(String raw, String from, String to) {
        if (raw == null) {
            return "";
        }
        int a = raw.indexOf(from);
        if (a < 0) {
            return "";
        }
        a += from.length();
        int b = raw.indexOf(to, a);
        return b < 0 ? raw.substring(a) : raw.substring(a, b);
    }

    public static DeviceModels.DeviceInfo device(String raw) {
        List<String> dns = new ArrayList<>();
        for (String line : between(raw, "@@DNS", "@@HOSTS").split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) {
                dns.add(t);
            }
        }
        String hosts = between(raw, "@@HOSTS", "@@HOSTNAME");
        // 去掉起止处多余的空行，页面直接展示
        hosts = hosts.replaceAll("^\\s*\\n", "").replaceAll("\\n\\s*$", "");

        return new DeviceModels.DeviceInfo(
            dns,
            hosts,
            between(raw, "@@HOSTNAME", "@@SWAP").trim(),
            longOf(between(raw, "@@SWAP", "@@NTP").trim()),
            between(raw, "@@NTP", "@@TZ").trim(),
            between(raw, "@@TZ", "@@TIME").trim(),
            between(raw, "@@TIME", "@@END").trim());
    }

    static long longOf(String s) {
        try {
            return s == null || s.isBlank() ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
