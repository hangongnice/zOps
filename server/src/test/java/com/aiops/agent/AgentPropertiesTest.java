package com.aiops.agent;

import com.aiops.config.AppProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 熔断参数的单元测试。
 *
 * <p>这些上限是 Agent 的硬性约束，默认值被误改可能导致反复空转、上下文超限，
 * 因此需要固定默认值。
 *
 * <p>轮次默认不限制（0，见 {@link AppProperties.Agent} 的类注释），
 * 本测试固定当前默认值，并重点校验仍在兜底的时长上限。
 */
class AgentPropertiesTest {

    @Test
    void defaults_matchDocumentedSafeguards() {
        AppProperties.Agent p = new AppProperties.Agent();

        // 轮次默认不限制。改这个值之前请先想清楚：系统提示词要求"一次只查一件事"，
        // 复杂故障的"发现→定位→修复→复查"闭环很容易超过十几轮，硬截断会给出一个
        // 证据链没走完的结论 —— 那在运维场景里比"停下来问人"更危险。
        assertEquals(0, p.getMaxRounds(), "轮次默认值应为 0（不限制）");
        assertTrue(p.isRoundsUnlimited(), "轮次默认应处于不限制状态");

        // 轮次放开之后，时长成了唯一能拦住"跑飞一整夜"的东西。这道闸不能被关掉，
        // 否则一次失控会持续消耗资源。
        assertEquals(1800, p.getMaxTotalSeconds(), "总时长上限默认值应为 1800 秒（30 分钟）");
        assertFalse(p.isDurationUnlimited(), "时长上限默认不能被关掉");
        assertTrue(p.getMaxTotalSeconds() > 0, "时长上限必须是正数");

        assertEquals(60, p.getMaxHistoryMessages(), "历史消息上限默认值应为 60");
        assertTrue(p.getMaxHistoryMessages() > 0, "历史消息上限必须是正数");

        // 三道闸里至少还有一道在兜底。
        //
        // 断言至少一道闸处于生效状态，并把轮次也算进去：
        // 轮次闸本身可能开启（maxRounds > 0 即限制），真正要防的是三道全关。
        boolean roundsActive = p.getMaxRounds() > 0;
        boolean durationActive = p.getMaxTotalSeconds() > 0;
        boolean historyActive = p.getMaxHistoryMessages() > 0;
        assertTrue(roundsActive || durationActive || historyActive,
            "三道闸（轮次/时长/上下文）不能全部关掉 —— 全关就没有任何刹车了");
    }

    @Test
    void setters_roundTripAllFields() {
        AppProperties.Agent p = new AppProperties.Agent();

        p.setMaxRounds(3);
        p.setMaxTotalSeconds(30);
        p.setMaxHistoryMessages(10);

        assertEquals(3, p.getMaxRounds());
        assertEquals(30, p.getMaxTotalSeconds());
        assertEquals(10, p.getMaxHistoryMessages());
    }

    @Test
    void setters_storeBoundaryValuesVerbatim_noSilentClamping() {
        // 这个类只负责"存值",不做合法性判断 —— 校验属于配置绑定的职责。
        // 这里确认它不会偷偷改写传入的边界值，否则排查配置问题时会很困惑：
        // 明明写的是 0，行为却像 12。
        AppProperties.Agent p = new AppProperties.Agent();

        p.setMaxRounds(0);
        p.setMaxTotalSeconds(1);
        p.setMaxHistoryMessages(Integer.MAX_VALUE);

        assertEquals(0, p.getMaxRounds(), "不应把 0 悄悄改掉");
        assertEquals(1, p.getMaxTotalSeconds());
        assertEquals(Integer.MAX_VALUE, p.getMaxHistoryMessages());
    }
}
