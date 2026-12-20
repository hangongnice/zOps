package com.aiops.metric;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 设备累计计数的解析与速率计算，和 SSH 采集解耦，单测直接喂文本。
 *
 * <p>为什么读两份文件：{@code /proc/diskstats} 里整盘和它的分区各占一行，
 * 两份都算会让磁盘 I/O 翻倍；{@code /sys/block} 下的名字恰好就是整盘，
 * 用它做白名单即可。扇区乘 512 得到字节（内核固定 512 字节扇区）。
 *
 * <p>解析是有界的：设备数与扫描行数都有上限，坏字段与负数计数一律丢弃，
 * 不会把一段畸形文本变成「0 速率」或让内存被撑爆。
 */
final class MetricDeviceParsers {

    private MetricDeviceParsers() {}

    /** 一次采集最多认多少块盘 / 多少张网卡：真实主机远少于这个数。 */
    static final int MAX_DEVICES = 64;
    /** 扫描文本的最大行数：/proc/diskstats 与 /proc/net/dev 都远小于它。 */
    static final int MAX_LINES = 1024;

    /**
     * /sys/block 的一行一个整盘名；只保留内核块设备名里的安全字符。
     * 顺带排除 loop / ram / sr 这类不是真实磁盘的设备。
     */
    static List<String> wholeDisks(List<String> lines) {
        return lines.stream()
            .limit(MAX_LINES)
            .map(String::trim)
            .filter((n) -> !n.isEmpty() && n.length() <= 32)
            .filter((n) -> n.matches("[A-Za-z0-9._-]+"))
            .filter((n) -> !n.startsWith("loop") && !n.startsWith("ram") && !n.startsWith("sr"))
            .sorted()
            .distinct()
            .limit(MAX_DEVICES)
            .toList();
    }

    /**
     * /proc/diskstats 只取整盘行。
     *
     * <p>字段：major minor name reads_completed reads_merged sectors_read ms_reading
     * writes_completed writes_merged sectors_written ...，下标 0/1/2 是主次设备号与名字。
     * 返回 设备名 → [读字节, 写字节, 读次数, 写次数]。
     */
    static Map<String, long[]> diskCounters(List<String> lines, List<String> wholeDisks) {
        Map<String, long[]> out = new TreeMap<>();
        int scanned = 0;
        for (String line : lines) {
            if (scanned++ >= MAX_LINES || out.size() >= MAX_DEVICES) {
                break;
            }
            String[] p = line.trim().split("\\s+");
            if (p.length < 10) {
                continue;
            }
            String name = p[2];
            if (!wholeDisks.contains(name)) {
                continue;
            }
            try {
                long reads = Long.parseLong(p[3]);
                long sectorsRead = Long.parseLong(p[5]);
                long writes = Long.parseLong(p[7]);
                long sectorsWritten = Long.parseLong(p[9]);
                // 负数计数说明这一行读坏了，丢掉整块盘而不是当成 0
                if (reads < 0 || sectorsRead < 0 || writes < 0 || sectorsWritten < 0
                        || sectorsRead > Long.MAX_VALUE / 512 || sectorsWritten > Long.MAX_VALUE / 512) {
                    continue;
                }
                out.put(name, new long[]{
                    sectorsRead * 512L, sectorsWritten * 512L, reads, writes});
            } catch (NumberFormatException ignored) {
                // 单行异常不影响其它盘
            }
        }
        return out;
    }

    record Network(Map<String, long[]> devices, long[] totals) {}

    private static final java.util.regex.Pattern FIELDS = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern INTERFACE = java.util.regex.Pattern.compile("[A-Za-z0-9._@:-]{1,64}");

    /** 设备明细受快照容量限制，累计值仍涵盖所有有效接口。 */
    static Network network(List<String> lines) {
        Map<String, long[]> devices = new TreeMap<>();
        long rx = 0, tx = 0;
        boolean valid = false, overflow = false;
        int scanned = 0;
        for (String line : lines) {
            scanned++;
            String[] p = FIELDS.split(line.replace(':', ' ').trim(), 11);
            if (p.length < 10 || "lo".equals(p[0])) continue;
            try {
                long received = Long.parseLong(p[1]);
                long sent = Long.parseLong(p[9]);
                if (received < 0 || sent < 0) continue;
                if (scanned <= MAX_LINES && devices.size() < MAX_DEVICES && INTERFACE.matcher(p[0]).matches()) {
                    devices.put(p[0], new long[]{received, sent});
                }
                valid = true;
                if (received > Long.MAX_VALUE - rx || sent > Long.MAX_VALUE - tx) overflow = true;
                if (!overflow) {
                    rx += received;
                    tx += sent;
                }
            } catch (NumberFormatException ignored) {
                // 两个字段均有效时才计入，避免留下半行数据。
            }
        }
        return new Network(devices, valid && !overflow ? new long[]{rx, tx} : null);
    }

    static Map<String, long[]> netCounters(List<String> lines) {
        return network(lines).devices();
    }

    /** 合计超出数据库列范围时保留明细，合计置空。 */
    static long[] diskTotals(Map<String, long[]> disks) {
        long[] totals = new long[4];
        for (long[] row : disks.values()) {
            for (int i = 0; i < totals.length; i++) {
                if (row[i] < 0 || row[i] > Long.MAX_VALUE - totals[i]) return null;
                totals[i] += row[i];
            }
        }
        return totals;
    }

    /**
     * 相邻两次累计计数算速率（单位/秒）。
     *
     * <p>以下情况返回 null，绝不返回 0 或负值：任一侧缺该设备、计数回退（重启/溢出）、
     * 间隔为 0、设备集合变化。返回 0 会被前端画成一条真实的「没有流量」平地。
     */
    static Double rate(Map<String, long[]> prev, Map<String, long[]> cur,
                       String device, int index, double seconds) {
        if (prev == null || cur == null || seconds <= 0) {
            return null;
        }
        long[] a = prev.get(device);
        long[] b = cur.get(device);
        if (a == null || b == null || a.length <= index || b.length <= index) {
            return null;
        }
        long delta = b[index] - a[index];
        if (delta < 0) {
            return null;
        }
        return roundRate(delta / seconds);
    }

    static double roundRate(double rate) {
        // 该量级下 double 已经不能表示分位小数，乘 100 再 round 会饱和到 Long.MAX_VALUE。
        return rate >= Long.MAX_VALUE / 100.0 ? rate : Math.round(rate * 100.0) / 100.0;
    }
}
