package com.aiops.metric;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 磁盘 / 网卡解析与相邻速率。
 *
 * <p>重点不是「能解析」，而是几个会悄悄出错的边界：
 * 分区与整盘重复计数、扇区乘 512、计数回退、首点无基线。
 */
class MetricDeviceParsersTest {

    private static final String STATS = String.join("\n",
        "   8       0 sda 100 0 2000 0 50 0 4000 0 0 0 0",
        "   8       1 sda1 90 0 1800 0 40 0 3600 0 0 0 0",
        " 259       0 nvme0n1 10 0 20 0 5 0 40 0 0 0 0",
        "   7       0 loop0 999 0 9990 0 999 0 9990 0 0 0 0");

    @Test
    @DisplayName("只认 /sys/block 里的整盘名：分区不重复计数，扇区乘 512")
    void diskCounters_wholeDisksOnly() {
        List<String> whole = MetricDeviceParsers.wholeDisks(List.of("sda", "nvme0n1", "loop0", "ram0"));

        Map<String, long[]> out = MetricDeviceParsers.diskCounters(List.of(STATS.split("\n")), whole);

        assertEquals(2, out.size(), "分区 sda1 与 loop0 都不能计入");
        assertFalse(out.containsKey("sda1"));
        // 2000 扇区 × 512 = 1024000 字节，读次数 100
        assertEquals(1_024_000L, out.get("sda")[0]);
        assertEquals(2_048_000L, out.get("sda")[1]);
        assertEquals(100L, out.get("sda")[2]);
        assertTrue(out.containsKey("nvme0n1"));
    }

    @Test
    @DisplayName("/sys/block 的异常名被丢弃，只留内核块设备命名")
    void wholeDisks_filtersUnsafeNames() {
        List<String> out = MetricDeviceParsers.wholeDisks(List.of(
            "sda", "bad name", "../etc", "", "dm-0", "loop0"));

        assertEquals(List.of("dm-0", "sda"), out);
    }

    @Test
    @DisplayName("网络按网卡分开统计，排除 lo")
    void netCounters_perInterface() {
        Map<String, long[]> out = MetricDeviceParsers.netCounters(List.of(
            "  eth0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0",
            "  eth1: 5 0 0 0 0 0 0 0 7 0 0 0 0 0 0 0",
            "    lo: 999 0 0 0 0 0 0 0 999 0 0 0 0 0 0 0"));

        assertEquals(2, out.size());
        assertFalse(out.containsKey("lo"));
        assertEquals(1000L, out.get("eth0")[0]);
        assertEquals(2000L, out.get("eth0")[1]);
        assertEquals(7L, out.get("eth1")[1]);
    }

    @Test
    @DisplayName("整盘合计是各盘相加")
    void diskTotals_sumsAll() {
        Map<String, long[]> disks = Map.of(
            "sda", new long[]{100, 200, 1, 2},
            "sdb", new long[]{10, 20, 3, 4});

        long[] t = MetricDeviceParsers.diskTotals(disks);

        assertEquals(110L, t[0]);
        assertEquals(220L, t[1]);
        assertEquals(4L, t[2]);
        assertEquals(6L, t[3]);
    }

    @Test
    @DisplayName("计数回退 / 缺设备 / 间隔 0 时速率是 null，不能是 0 或负值")
    void rate_returnsNullInsteadOfFakeZero() {
        Map<String, long[]> prev = Map.of("eth0", new long[]{1000, 1000});
        Map<String, long[]> same = Map.of("eth0", new long[]{1000, 2000});
        Map<String, long[]> rolled = Map.of("eth0", new long[]{500, 2000});

        assertNull(MetricDeviceParsers.rate(prev, same, "eth0", 0, 0), "间隔 0 不能算");
        assertNull(MetricDeviceParsers.rate(prev, rolled, "eth0", 0, 10), "回退不能算成负值");
        assertNull(MetricDeviceParsers.rate(prev, same, "eth1", 0, 10), "缺设备不能算");
        assertNull(MetricDeviceParsers.rate(null, same, "eth0", 1, 10));
        // 正常：增加 0 是真实的 0（设备在、计数没涨），不是 null
        assertEquals(0.0, MetricDeviceParsers.rate(prev, same, "eth0", 0, 10));
        assertEquals(100.0, MetricDeviceParsers.rate(prev, same, "eth0", 1, 10));
    }

    @Test
    @DisplayName("首点没有前一条样本，速率必须是 null 而不是 0")
    void rate_firstSampleHasNoBaseline() {
        Map<String, long[]> cur = Map.of("sda", new long[]{5000, 6000, 1, 2});

        assertNull(MetricDeviceParsers.rate(null, cur, "sda", 0, 10));
    }
}
