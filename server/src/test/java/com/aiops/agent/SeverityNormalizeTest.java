package com.aiops.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 严重度归一：只有模型明确说了「无异常」才允许返回 none。
 *
 * <p>缺失、空值、不认识的枚举一律 unknown —— 不能把「没拿到结论」显示成健康。
 */
class SeverityNormalizeTest {

    @Test
    void missingOrUnknownFallsBackToUnknown() {
        assertEquals("unknown", AgentLoop.normalizeSeverity(null));
        assertEquals("unknown", AgentLoop.normalizeSeverity(""));
        assertEquals("unknown", AgentLoop.normalizeSeverity("   "));
        assertEquals("unknown", AgentLoop.normalizeSeverity("unknown"));
        assertEquals("unknown", AgentLoop.normalizeSeverity("无法确定"));
        assertEquals("unknown", AgentLoop.normalizeSeverity("尚未取得日志"));
    }

    @Test
    void explicitNoneStaysNone() {
        assertEquals("none", AgentLoop.normalizeSeverity("none"));
        assertEquals("none", AgentLoop.normalizeSeverity("无"));
        assertEquals("none", AgentLoop.normalizeSeverity("无异常"));
        assertEquals("none", AgentLoop.normalizeSeverity("正常"));
    }

    @Test
    void recognisedAliasesMapToTheirLevel() {
        assertEquals("high", AgentLoop.normalizeSeverity("high"));
        assertEquals("high", AgentLoop.normalizeSeverity("高危"));
        assertEquals("high", AgentLoop.normalizeSeverity("严重"));
        assertEquals("medium", AgentLoop.normalizeSeverity("medium"));
        assertEquals("medium", AgentLoop.normalizeSeverity("mid"));
        assertEquals("medium", AgentLoop.normalizeSeverity("中危"));
        assertEquals("low", AgentLoop.normalizeSeverity("low"));
        assertEquals("low", AgentLoop.normalizeSeverity("低危"));
    }

    @Test
    void takesFirstTokenOnly() {
        assertEquals("high", AgentLoop.normalizeSeverity("high 磁盘占用 98%"));
        assertEquals("none", AgentLoop.normalizeSeverity("none 一切正常"));
    }
}
