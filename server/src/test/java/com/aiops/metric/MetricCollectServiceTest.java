package com.aiops.metric;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 指标解析的纯函数测试。
 *
 * <p>采集本身要走 SSH，没法在单测里跑；但真正容易出错的是「命令输出怎么变成数字」这一段，
 * 而它被刻意写成了静态方法 —— 喂字符串就能测，不需要 Spring、不需要目标机。
 */
class MetricCollectServiceTest {

    /** 与真实 `COLLECT_COMMAND` 输出同构的一段：Debian 12 + 单网卡。 */
    private static final String SAMPLE = String.join("\n",
        "@@CPU1",
        "cpu  1000 50 300 8000 200 0 20 0 0 0",
        "@@CPU2",
        "cpu  1100 60 340 8300 230 0 25 0 0 0",
        "@@MEM",
        "MemTotal:        8000000 kB",
        "MemAvailable:    2000000 kB",
        "@@DISK",
        "/dev/sda1 41152736 12345678 26700000 32% /",
        "@@LOAD",
        "0.75 0.60 0.50 1/234 5678",
        "@@NET",
        "   eth0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0",
        "     lo: 500 5 0 0 0 0 0 0 500 5 0 0 0 0 0 0");

    @Test
    @DisplayName("按 @@SECTION 切段，段内空行被丢弃")
    void sections_splitByMarker() {
        Map<String, List<String>> sec = MetricCollectService.sections(SAMPLE);

        assertEquals(List.of("cpu  1000 50 300 8000 200 0 20 0 0 0"), sec.get("CPU1"));
        assertEquals(2, sec.get("MEM").size());
        assertEquals(1, sec.get("DISK").size());
        assertTrue(sec.containsKey("NET"));
    }

    @Test
    @DisplayName("完整输出：五项指标都能算出来")
    void parse_fullOutput() {
        MetricCollectService.Sample s = MetricCollectService.parse(SAMPLE);

        // (100+10+40+300+30+0+5) 总增量 485，其中 idle+iowait 占 330 → 31.96%
        assertEquals(31.96, s.cpuPct());
        // 用 MemAvailable 而不是 free：8000000-2000000
        assertEquals(75.0, s.memPct());
        assertEquals(32.0, s.diskPct());
        assertEquals(0.75, s.load1());
        // lo 被排除，只有 eth0 的累计值
        assertEquals(1000L, s.netRxBytes());
        assertEquals(2000L, s.netTxBytes());
    }

    @Test
    @DisplayName("CPU：两次读数相同（增量 0）算不出来，返回 null 而不是 0")
    void cpuPct_sameReading() {
        String line = "cpu  1000 50 300 8000 200 0 20 0 0 0";

        assertNull(MetricCollectService.cpuPct(line, line));
    }

    @Test
    @DisplayName("CPU：全空闲时是 0，不是 null")
    void cpuPct_idle() {
        String a = "cpu  100 0 0 900 0 0 0 0 0 0";
        String b = "cpu  100 0 0 1000 0 0 0 0 0 0";

        assertEquals(0.0, MetricCollectService.cpuPct(a, b));
    }

    @Test
    @DisplayName("CPU：字段不足或首列不是 cpu 时返回 null")
    void cpuPct_malformed() {
        assertNull(MetricCollectService.cpuPct("cpu 1 2", "cpu 1 2 3 4 5 6"));
        assertNull(MetricCollectService.cpuPct("intr 1 2 3 4 5 6", "cpu 1 2 3 4 5 6"));
    }

    @Test
    @DisplayName("内存：缺 MemAvailable 就整体返回 null（老内核才有这种情况）")
    void memPct_missingAvailable() {
        assertNull(MetricCollectService.memPct(List.of("MemTotal: 8000000 kB")));
    }

    @Test
    @DisplayName("内存：总和为 0 时不除以零")
    void memPct_zeroTotal() {
        assertNull(MetricCollectService.memPct(List.of("MemTotal: 0 kB", "MemAvailable: 0 kB")));
    }

    @Test
    @DisplayName("磁盘：取带 % 的那一列")
    void diskPct_picksPercentToken() {
        assertEquals(87.5, MetricCollectService.diskPct("/dev/vda1 100 87 13 87.5% /"));
    }

    @Test
    @DisplayName("磁盘：报错行没有 % 时返回 null")
    void diskPct_errorLine() {
        assertNull(MetricCollectService.diskPct("df: /: Permission denied"));
    }

    @Test
    @DisplayName("网络：多网卡累加，lo 参与则不计数")
    void netBytes_sumsInterfaces() {
        long[] net = MetricCollectService.netBytes(List.of(
            "  eth0: 100 0 0 0 0 0 0 0 200 0 0 0 0 0 0 0",
            "  eth1: 300 0 0 0 0 0 0 0 400 0 0 0 0 0 0 0",
            "    lo: 999 0 0 0 0 0 0 0 999 0 0 0 0 0 0 0"));

        assertEquals(400L, net[0]);
        assertEquals(600L, net[1]);
    }

    @Test
    @DisplayName("网络：只有 lo 时返回 null，避免把本机回环当成业务流量")
    void netBytes_loopbackOnly() {
        assertNull(MetricCollectService.netBytes(List.of(
            "    lo: 999 0 0 0 0 0 0 0 999 0 0 0 0 0 0 0")));
    }

    @Test
    @DisplayName("空输出：整条采样全 null，不抛异常")
    void parse_empty() {
        MetricCollectService.Sample s = MetricCollectService.parse("");

        assertNull(s.cpuPct());
        assertNull(s.memPct());
        assertNull(s.diskPct());
        assertNull(s.load1());
        assertNull(s.netRxBytes());
        assertNull(s.netTxBytes());
    }

    @Test
    @DisplayName("缺 NET 段但其余正常：只有网络为空，其它照常")
    void parse_missingNetSection() {
        String out = SAMPLE.substring(0, SAMPLE.indexOf("@@NET"));
        MetricCollectService.Sample s = MetricCollectService.parse(out);

        assertEquals(32.0, s.diskPct());
        assertNull(s.netRxBytes());
    }

    @Test
    @DisplayName("CPU：guest/guest_nice 已包含在 user/nice 中，不能重复累加")
    void cpuPct_guestFieldsAreNotDoubleCounted() {
        // user +100, system +100, idle +200；guest/guest_nice 只是 user/nice 的子集。
        String a = "cpu  100 0 100 700 0 0 0 0 900 900";
        String b = "cpu  200 0 200 900 0 0 0 0 1000 900";

        // 正确值：total=400, idle=200 → 50%。错误地把 guest 再算一遍会得到 60%。
        assertEquals(50.0, MetricCollectService.cpuPct(a, b));
    }

    @Test
    @DisplayName("CPU：两次读数字段数不同时按较短的一方累计，仍能算出来")
    void cpuPct_fieldCountVariance() {
        String a = "cpu  100 0 100 700 0 0 0 0";
        String b = "cpu  200 0 200 900 0 0 0 0 1000 900";

        assertEquals(50.0, MetricCollectService.cpuPct(a, b));
    }

    @Test
    @DisplayName("CPU：计数器回退（重启/溢出）时返回 null，不能算出负值")
    void cpuPct_counterRollbackReturnsNull() {
        String before = "cpu  1000 0 300 8000 200 0 20 0";
        String after = "cpu  100 0 200 700 100 0 10 0";

        assertNull(MetricCollectService.cpuPct(before, after));
    }
}
