package com.aiops.alert;

import com.aiops.metric.HostMetric;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阈值判定的纯函数测试。
 *
 * <p>这里只测「哪一条规则该不该报」的算术部分：取样、比较符、边界。
 * 落库、合并、通知那一段依赖仓储与消息服务，属于集成测试的范围。
 */
class AlertEngineRulesTest {

    private static HostMetric metric(double cpu, double mem, double disk, double load) {
        HostMetric m = new HostMetric();
        m.setCpuPct(cpu);
        m.setMemPct(mem);
        m.setDiskPct(disk);
        m.setLoad1(load);
        return m;
    }

    private static AlertRule rule(String comparator, double threshold) {
        AlertRule r = new AlertRule();
        r.setComparator(comparator);
        r.setThreshold(threshold);
        return r;
    }

    @Test
    @DisplayName("valueOf：按指标名取对应的值，未知指标返回 null")
    void valueOf_picksField() {
        HostMetric m = metric(12.5, 60.0, 88.0, 1.5);

        assertEquals(12.5, AlertEngine.valueOf(AlertRule.METRIC_CPU, m));
        assertEquals(60.0, AlertEngine.valueOf(AlertRule.METRIC_MEM, m));
        assertEquals(88.0, AlertEngine.valueOf(AlertRule.METRIC_DISK, m));
        assertEquals(1.5, AlertEngine.valueOf(AlertRule.METRIC_LOAD, m));
        assertNull(AlertEngine.valueOf("gpu", m));
    }

    @Test
    @DisplayName("gt：严格大于，等于阈值不算越线")
    void breached_gt() {
        AlertRule r = rule(AlertRule.OP_GT, 85);

        assertTrue(AlertEngine.breached(r, 85.01));
        assertFalse(AlertEngine.breached(r, 85));
        assertFalse(AlertEngine.breached(r, 84.99));
    }

    @Test
    @DisplayName("ge：等于阈值就算越线")
    void breached_ge() {
        AlertRule r = rule(AlertRule.OP_GE, 85);

        assertTrue(AlertEngine.breached(r, 85));
        assertFalse(AlertEngine.breached(r, 84.99));
    }

    @Test
    @DisplayName("lt / le：用于「可用内存低于 x」这类反向规则")
    void breached_lowerBounds() {
        assertTrue(AlertEngine.breached(rule(AlertRule.OP_LT, 10), 9.9));
        assertFalse(AlertEngine.breached(rule(AlertRule.OP_LT, 10), 10));
        assertTrue(AlertEngine.breached(rule(AlertRule.OP_LE, 10), 10));
    }

    @Test
    @DisplayName("阈值或比较符缺失时按 gt 0 处理，不会抛 NPE")
    void breached_nullTolerant() {
        AlertRule r = new AlertRule();
        r.setThreshold(null);
        r.setComparator("gt");

        assertTrue(AlertEngine.breached(r, 1));
        assertFalse(AlertEngine.breached(r, 0));
    }

    @Test
    @DisplayName("metricText：告警文案里的指标中文名")
    void metricText_labels() {
        assertEquals("CPU 使用率", AlertEngine.metricText(AlertRule.METRIC_CPU));
        assertEquals("内存使用率", AlertEngine.metricText(AlertRule.METRIC_MEM));
        assertEquals("磁盘使用率", AlertEngine.metricText(AlertRule.METRIC_DISK));
        assertEquals("1 分钟负载", AlertEngine.metricText(AlertRule.METRIC_LOAD));
    }
}
