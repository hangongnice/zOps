package com.aiops.hostinfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 进程与磁盘命令输出的解析。静态方法，单测直接喂字符串。
 *
 * <p>输出用 {@code @@} 标记切成多段：一次 SSH 连接把需要的信息全取回来，
 * 和指标采集同一个理由——建连比命令本身贵得多。
 */
public final class HostInfoParsers {

    public static final String MARK_PS = "@@PS";
    public static final String MARK_LOAD = "@@LOAD";
    public static final String MARK_UP = "@@UP";
    public static final String MARK_DF = "@@DF";
    public static final String MARK_LSBLK = "@@LSBLK";

    /** 这些是伪文件系统，列出来只会干扰判断。 */
    private static final Set<String> SKIP_FS = Set.of(
        "tmpfs", "devtmpfs", "squashfs", "overlay", "shm", "none", "udev");

    private static final Pattern USE_PCT = Pattern.compile("(?:\\d{1,9}%|-)");
    private static final Pattern DEVICE_SIZE = Pattern.compile("\\d+(?:\\.\\d+)?[KMGTPEZY]?");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HostInfoParsers() {}

    /** 按标记切段，返回 {段名: 内容} 形式的下标查找。 */
    public static String section(String raw, String marker, String... nextMarkers) {
        if (raw == null) {
            return "";
        }
        int start = raw.indexOf(marker);
        if (start < 0) {
            return "";
        }
        int from = start + marker.length();
        int end = raw.length();
        for (String next : nextMarkers) {
            int i = raw.indexOf(next, from);
            if (i >= 0 && i < end) {
                end = i;
            }
        }
        return raw.substring(from, end);
    }

    // ------------------------------------------------------------------ 进程

    public static List<HostInfoModels.ProcessItem> processes(String section) {
        List<HostInfoModels.ProcessItem> out = new ArrayList<>();
        for (String line : lines(section)) {
            // pid ppid user pcpu pmem rss stat etimes comm args(剩余整段)
            String[] p = line.split("\\s+", 10);
            if (p.length < 9) {
                continue;
            }
            try {
                out.add(new HostInfoModels.ProcessItem(
                    Integer.parseInt(p[0]), Integer.parseInt(p[1]), p[2],
                    Double.parseDouble(p[3]), Double.parseDouble(p[4]),
                    Long.parseLong(p[5]), p[6], Long.parseLong(p[7]),
                    p.length > 9 ? p[9] : p[8]));
            } catch (NumberFormatException e) {
                // 非数据行（ps 报错、空行等）跳过
            }
        }
        return out;
    }

    /** /proc/loadavg 前三个数是 1/5/15 分钟负载。 */
    public static String loadAverage(String section) {
        String t = section == null ? "" : section.strip();
        String[] p = t.split("\\s+");
        if (p.length >= 3) {
            return p[0] + " / " + p[1] + " / " + p[2];
        }
        return "";
    }

    /** /proc/uptime 第一个数是开机秒数。 */
    public static long uptimeSeconds(String section) {
        String t = section == null ? "" : section.strip();
        int i = t.indexOf(' ');
        try {
            return (long) Double.parseDouble(i > 0 ? t.substring(0, i) : t);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ 磁盘

    public static List<HostInfoModels.DiskItem> partitions(String section) {
        List<HostInfoModels.DiskItem> out = new ArrayList<>();
        for (String line : lines(section)) {
            // 两种 df 输出都要认：
            //   df -PTPh  设备 类型 总量 已用 可用 使用率 挂载点 （7 列）
            //   df -Ph    设备 总量 已用 可用 使用率 挂载点      （6 列）
            // 用「第 5 列是不是百分比」区分：带类型时它落在第 6 列。
            String[] p = line.split("\\s+", 7);
            boolean withType = p.length == 7 && USE_PCT.matcher(p[5]).matches() && p[6].startsWith("/");
            if (!withType) {
                p = line.split("\\s+", 6);
                if (p.length != 6 || !USE_PCT.matcher(p[4]).matches() || !p[5].startsWith("/")) continue;
            }
            int i = withType ? 1 : 0;   // 类型列占位偏移
            String fs = p[0];
            String base = fs.substring(fs.lastIndexOf('/') + 1);
            if (SKIP_FS.contains(base) || SKIP_FS.contains(fs)) {
                continue;
            }
            String type = withType ? p[1] : "";
            // 类型列有时会带 "-" 这种占位，去掉
            if ("-".equals(type)) {
                type = "";
            }
            String usage = p[4 + i];
            Integer percentage = usage.equals("-") ? null : Integer.valueOf(usage.substring(0, usage.length() - 1));
            out.add(new HostInfoModels.DiskItem(
                fs, type, p[1 + i], p[2 + i], p[3 + i], percentage, p[5 + i]));
        }
        return out;
    }

    public static List<HostInfoModels.DeviceItem> devices(String section) {
        if (section != null && section.stripLeading().startsWith("{")) {
            try {
                return deviceNodes(MAPPER.readTree(section).path("blockdevices"));
            } catch (JacksonException ex) {
                return List.of();
            }
        }
        List<HostInfoModels.DeviceItem> out = new ArrayList<>();
        for (String line : lines(section)) {
            String[] p = line.split("\\s+", 4);
            if (p.length < 3 || !DEVICE_SIZE.matcher(p[1]).matches()) {
                continue;
            }
            out.add(new HostInfoModels.DeviceItem(
                p[0], p[1], p[2], p.length > 3 ? p[3] : "", "", null, null));
        }
        return out;
    }

    private static List<HostInfoModels.DeviceItem> deviceNodes(JsonNode nodes) {
        List<HostInfoModels.DeviceItem> devices = new ArrayList<>();
        if (!nodes.isArray()) return devices;
        for (JsonNode node : nodes) {
            String name = node.path("name").asText("");
            if (name.isBlank()) continue;
            devices.add(new HostInfoModels.DeviceItem(name, node.path("size").asText(""),
                node.path("type").asText(""), node.path("model").asText("").strip(), node.path("fstype").asText(""),
                mountPoints(node), deviceNodes(node.path("children"))));
        }
        return devices;
    }

    private static List<String> mountPoints(JsonNode node) {
        JsonNode points = node.path("mountpoints");
        if (points.isArray()) {
            List<String> paths = new ArrayList<>();
            for (JsonNode point : points) {
                String path = point.asText("");
                if (!path.isEmpty()) paths.add(path);
            }
            return paths;
        }
        if (!node.has("mountpoint")) return null;
        String path = node.path("mountpoint").asText("");
        return path.isEmpty() ? List.of() : List.of(path);
    }

    /** sshd -T 的输出是「key value」两列。 */
    public static List<HostInfoModels.KeyValue> keyValues(String section) {
        List<HostInfoModels.KeyValue> out = new ArrayList<>();
        for (String line : lines(section)) {
            if (line.startsWith("#") || line.contains("command not found")) {
                continue;
            }
            String[] p = line.split("\\s+", 2);
            if (p.length == 2) {
                out.add(new HostInfoModels.KeyValue(p[0], p[1]));
            }
        }
        return out;
    }

    /** 纯文本行，去掉空行与明显的「命令不存在」报错。 */
    public static List<String> textLines(String section) {
        List<String> out = new ArrayList<>();
        for (String line : lines(section)) {
            if (line.contains("command not found")
                || line.startsWith("bash:") || line.startsWith("sh:")) {
                continue;
            }
            out.add(line);
        }
        return out;
    }

    /**
     * 判断主机用的是哪套防火墙：优先 ufw，其次 nftables，最后 iptables。
     * 三者都读不到时返回 {@code none}——页面就说"没检测到已启用的防火墙"，
     * 而不是假装主机没有防火墙。
     */
    public static String firewallEngine(String ufw, String iptables, String nft) {
        String u = ufw == null ? "" : ufw;
        if (u.contains("Status:")) {
            return "ufw";
        }
        String n = nft == null ? "" : nft;
        if (!n.isBlank() && !n.contains("command not found")) {
            return "nft";
        }
        String i = iptables == null ? "" : iptables;
        for (String line : i.split("\n")) {
            String t = line.strip();
            if (t.startsWith("-A") || t.startsWith("-P")) {
                return "iptables";
            }
        }
        return "none";
    }

    private static List<String> lines(String section) {
        List<String> out = new ArrayList<>();
        if (section == null) {
            return out;
        }
        for (String line : section.split("\n")) {
            String t = line.strip();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }
}
