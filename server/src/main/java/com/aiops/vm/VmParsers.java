package com.aiops.vm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * virsh 文本输出的解析层。
 *
 * <p>与 SSH 解耦：这里只吃字符串，便于脱离真机做单测。解析一律「读不到就当没有」，
 * 不抛异常——某台机器的输出格式略有差异时，页面应该少显示一行，而不是整页失败。
 */
public final class VmParsers {

    private VmParsers() {}

    /** 虚拟机名会拼进命令行，只放行字母数字与 . _ -，首字符不能是符号。 */
    private static final Pattern VM_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    public static boolean isValidName(String name) {
        return name != null && VM_NAME.matcher(name).matches();
    }

    /** 取两个标记之间的内容；找不到标记时返回空串。 */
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

    /** 环境段：是否存在 virsh、libvirtd 是否运行、版本号。 */
    public static VmModels.Environment environment(String section) {
        // 标记行之后的第一个换行会留下一个空串，直接按下标取会把 YES 读成空、
        // 把 active 读成版本——表现为「装好了也说没装」。先滤掉空行再按序取。
        List<String> lines = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                lines.add(t);
            }
        }
        String has = lines.size() > 0 ? lines.get(0) : "";
        String service = lines.size() > 1 ? lines.get(1) : "";
        String version = lines.size() > 2 ? lines.get(2) : "";

        if (!"yes".equalsIgnoreCase(has)) {
            return new VmModels.Environment(false,
                "目标主机没有安装 libvirt（找不到 virsh 命令）", version, service);
        }
        if (!"active".equalsIgnoreCase(service)) {
            return new VmModels.Environment(false,
                "libvirtd 没有运行（systemctl status libvirtd 可查看原因）", version, service);
        }
        return new VmModels.Environment(true, null, version, service);
    }

    /**
     * 解析「@@VM|名字 + dominfo」逐段拼起来的列表。
     *
     * <p>以标记行里的名字为准：dominfo 偶尔会因权限问题输出到 stderr，
     * 那时仍然应该把这台虚拟机列出来（状态未知），而不是让它凭空消失。
     */
    public static List<VmModels.VmItem> vms(String section) {
        List<VmModels.VmItem> out = new ArrayList<>();
        if (section == null || section.isBlank()) {
            return out;
        }
        String[] blocks = section.split("@@VM\\|");
        for (String block : blocks) {
            if (block.isBlank()) {
                continue;
            }
            int nl = block.indexOf('\n');
            String name = (nl < 0 ? block : block.substring(0, nl)).trim();
            String body = nl < 0 ? "" : block.substring(nl + 1);
            if (name.isEmpty()) {
                continue;
            }
            Map<String, String> info = info(body);
            out.add(new VmModels.VmItem(
                name,
                info.getOrDefault("state", "未知"),
                intOf(info.get("cpu(s)"), 0),
                kbOf(info.get("max memory")),
                "enable".equalsIgnoreCase(info.getOrDefault("autostart", "disable")),
                info.getOrDefault("uuid", ""),
                info.getOrDefault("os type", "")));
        }
        return out;
    }

    /** 把 dominfo 的 "Key:   Value" 逐行收成小写键的 map。 */
    public static Map<String, String> info(String block) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String line : (block == null ? "" : block).split("\n")) {
            int i = line.indexOf(':');
            if (i <= 0) {
                continue;
            }
            String key = line.substring(0, i).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(i + 1).trim();
            if (!key.isEmpty()) {
                map.put(key, value);
            }
        }
        return map;
    }

    /** domblklist --details：Type Device Target Source。 */
    public static List<VmModels.VmDisk> disks(String section) {
        List<VmModels.VmDisk> out = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("Type") || t.startsWith("---")) {
                continue;
            }
            String[] p = t.split("\\s+");
            if (p.length >= 4) {
                out.add(new VmModels.VmDisk(p[2], p[1], p[0], p[3]));
            }
        }
        return out;
    }

    /** domiflist：Interface Type Source Model MAC。 */
    public static List<VmModels.VmNic> nics(String section) {
        List<VmModels.VmNic> out = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("Interface") || t.startsWith("---")) {
                continue;
            }
            String[] p = t.split("\\s+");
            if (p.length >= 5) {
                out.add(new VmModels.VmNic(p[0], p[1], p[2], p[3], p[4]));
            }
        }
        return out;
    }

    public static int intOf(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
    /** "2097152 KiB" → 2097152；单位不同时按 KiB 折算。 */
    public static long kbOf(String s) {
        if (s == null || s.isBlank()) {
            return 0;
        }
        String[] p = s.trim().split("\\s+");
        long value;
        try {
            value = Long.parseLong(p[0]);
        } catch (NumberFormatException e) {
            return 0;
        }
        if (p.length < 2) {
            return value;
        }
        return switch (p[1].toLowerCase(Locale.ROOT)) {
            case "mib" -> value * 1024;
            case "gib" -> value * 1024 * 1024;
            case "tib" -> value * 1024 * 1024 * 1024;
            case "b" -> value / 1024;
            default -> value;
        };
    }

    /** virsh net-list --all：Name State Autostart Persistent。 */
    public static List<VmModels.VmNetwork> networks(String section) {
        List<VmModels.VmNetwork> out = new ArrayList<>();
        for (String row : tableRows(section)) {
            String[] p = row.split("\\s+");
            if (p.length >= 4) {
                out.add(new VmModels.VmNetwork(p[0], p[1],
                    "yes".equalsIgnoreCase(p[2]), "yes".equalsIgnoreCase(p[3])));
            }
        }
        return out;
    }

    static Map<String, String> resourceRows(String section) {
        Map<String, String> rows = new LinkedHashMap<>();
        for (String line : section.lines().toList()) {
            String[] fields = line.split("\\|", 2);
            if (fields.length == 2) rows.put(fields[0], fields[1]);
        }
        return rows;
    }

    static VmModels.VmNetwork networkDetails(VmModels.VmNetwork network, String detail, String attachments) {
        String[] fields = detail.split("\\|", 2);
        var xml = VmResourceXml.read(fields[0]);
        String mode = VmResourceXml.value(xml, "forward/@mode");
        String uplink = VmResourceXml.value(xml, "forward/interface[1]/@dev");
        String bridge = VmResourceXml.value(xml, "bridge/@name");
        String type = xml == null ? "" : switch (mode) {
            case "" -> "隔离";
            case "nat" -> "NAT";
            case "bridge" -> uplink.isEmpty() ? "Bridge" : "Macvtap";
            case "private", "vepa", "passthrough" -> "Macvtap";
            default -> mode;
        };
        String ip = "ip[not(@family) or @family='ipv4'][1]";
        String gateway = VmResourceXml.value(xml, ip + "/@address");
        String cidr = VmResourceXml.cidr(gateway, VmResourceXml.value(xml, ip + "/@prefix"),
            VmResourceXml.value(xml, ip + "/@netmask"));
        String start = VmResourceXml.value(xml, ip + "/dhcp/range[1]/@start");
        String end = VmResourceXml.value(xml, ip + "/dhcp/range[1]/@end");
        Integer usedIps = fields.length == 2 && fields[1].matches("[0-9]{1,9}") ? Integer.valueOf(fields[1]) : null;
        Integer attachedVms = attachments.lines().anyMatch("@@OK"::equals)
            ? (int) attachments.lines().filter(network.name()::equals).count() : null;
        return new VmModels.VmNetwork(network.name(), network.state(), network.autostart(), network.persistent(),
            type, cidr, gateway, start, end, uplink.isEmpty() && type.equals("Bridge") ? bridge : uplink,
            VmResourceXml.networkDescription(xml), attachedVms, usedIps);
    }
    /** virsh pool-list --all：Name State Autostart。 */
    public static List<VmModels.VmStorage> storages(String section) {
        List<VmModels.VmStorage> out = new ArrayList<>();
        for (String row : tableRows(section)) {
            String[] p = row.split("\\s+");
            if (p.length >= 3) {
                out.add(new VmModels.VmStorage(p[0], p[1],
                    "yes".equalsIgnoreCase(p[2]), "", ""));
            }
        }
        return out;
    }

    /** vol-list 的每一行由远端拼成 "池名|卷名|路径"。 */
    public static List<VmModels.VmVolume> volumes(String section) {
        List<VmModels.VmVolume> out = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            String[] p = t.split("\\|", 3);
            if (p.length >= 3 && !p[0].isBlank() && !p[1].isBlank()) {
                out.add(new VmModels.VmVolume(p[0], p[1], "", p[2].trim()));
            }
        }
        return out;
    }

    /** 跳过表头与分隔线的表格行。 */
    private static List<String> tableRows(String section) {
        List<String> rows = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("---") || t.startsWith("Name")) {
                continue;
            }
            rows.add(t);
        }
        return rows;
    }

    /**
     * {@code virsh snapshot-list} 的四列：Name / Creation Time / State / Parent。
     *
     * <p>时间里带空格（2026-11-11 00:30:00 +0800），不能简单按空白切；
     * 这里按「名称 + 年份开头的时间 + 状态 + 父快照」的形状匹配，匹配不上就跳过。
     */
    private static final java.util.regex.Pattern SNAPSHOT_ROW = java.util.regex.Pattern.compile(
        "^(\\S+)\\s+(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}[^\\s]*(?:\\s+[+-]\\d{4})?)\\s+(\\S+)(?:\\s+(.*))?$");

    public static List<VmModels.VmSnapshot> snapshots(String section) {
        List<VmModels.VmSnapshot> out = new ArrayList<>();
        for (String row : tableRows(section)) {
            var m = SNAPSHOT_ROW.matcher(row);
            if (m.matches()) {
                out.add(new VmModels.VmSnapshot(m.group(1), m.group(2),
                    m.group(3), m.group(4) == null ? "" : m.group(4).trim()));
            }
        }
        return out;
    }
}
