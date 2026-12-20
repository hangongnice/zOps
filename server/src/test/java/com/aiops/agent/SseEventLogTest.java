package com.aiops.agent;

import java.math.BigInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 事件编号的回归测试。
 *
 * <p>事件序号必须会话级单调递增。任务收尾会清空 history 释放内存，
 * 若序号依赖 history.size()，第二轮会重新从 0 开始，导致前端把新事件
 * 当作重复内容丢弃。
 */
class SseEventLogTest {

    private final SseEventLog log = new SseEventLog();

    @Test
    void idsKeepIncreasingAfterHistoryIsCleared() {
        assertEquals(BigInteger.valueOf(0), log.append(new AgentEvent.AssistantText("第一轮-a")));
        assertEquals(BigInteger.valueOf(1), log.append(new AgentEvent.AssistantText("第一轮-b")));

        // 模拟 runLoop 收尾：只释放历史内容，不许重置编号
        log.clear();

        assertEquals(BigInteger.valueOf(2), log.append(new AgentEvent.AssistantText("第二轮-a")));
        assertEquals(BigInteger.valueOf(3), log.append(new AgentEvent.AssistantText("第二轮-b")));
    }

    @Test
    void snapshotKeepsOriginalIds() {
        var first = log.append(new AgentEvent.AssistantText("a"));
        var second = log.append(new AgentEvent.AssistantText("b"));
        log.clear();
        var third = log.append(new AgentEvent.AssistantText("c"));

        assertEquals(1, log.snapshot().size());
        assertEquals(third, log.snapshot().get(0).id());
        assertEquals(second.add(BigInteger.ONE), third);
        assertEquals(first.add(BigInteger.ONE), second);
    }

    @Test
    void terminalSnapshotSurvivesClear() {
        log.append(new AgentEvent.Failed("上游超时"));
        log.clear();

        assertNotNull(log.lastTerminal(), "清空历史后仍要保留结束信号，断线重连靠它停转圈");
        assertEquals("上游超时",
            ((AgentEvent.Failed) log.lastTerminal().event()).getMessage());
    }

    @Test
    void terminalSnapshotIsDroppedWhenNextRoundStarts() {
        log.append(new AgentEvent.Final("done", 1, 10, null));
        log.clear();
        log.clearTerminal();

        assertNull(log.lastTerminal(), "新一轮开始时上一轮的结束信号必须清掉");
    }

    @Test
    void terminalEntryKeepsItsOwnId() {
        log.append(new AgentEvent.AssistantText("before"));
        var terminalId = log.append(new AgentEvent.Failed("boom"));
        log.clear();

        assertEquals(terminalId, log.lastTerminal().id(),
            "补发结束信号必须沿用原编号，不能重新从 0 编");
    }

    @Test
    void cancelledRunRemainsTerminalAfterHistoryIsReleased() {
        var id = log.append(new AgentEvent.Cancelled("已停止"));
        log.clear();
        assertNotNull(log.lastTerminal());
        assertEquals(id, log.lastTerminal().id());
        assertEquals("已停止", ((AgentEvent.Cancelled) log.lastTerminal().event()).message());
    }

    @org.junit.jupiter.api.Test void boundedReplayKeepsMonotonicIds() {
        var log = new SseEventLog();
        for (int i=0; i<SseEventLog.CAPACITY+2; i++) log.append(new AgentEvent.Failed("sample"));
        org.junit.jupiter.api.Assertions.assertTrue(log.truncated());
        org.junit.jupiter.api.Assertions.assertEquals(SseEventLog.CAPACITY,log.snapshot().size());
        org.junit.jupiter.api.Assertions.assertEquals(BigInteger.TWO,log.snapshot().getFirst().id());
        log.clear();
        org.junit.jupiter.api.Assertions.assertFalse(log.truncated());
        org.junit.jupiter.api.Assertions.assertNotNull(log.lastTerminal());
    }
    @Test void sequenceRemainsExactAcrossLongBoundaryAndHistoryRelease() {
        for (int bits : new int[]{53, 63, 64, 128}) {
            var cursor = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.TWO);
            org.springframework.test.util.ReflectionTestUtils.setField(log, "nextId", cursor);
            for (int offset = 0; offset < 6; offset++) {
                var expected = cursor.add(BigInteger.valueOf(offset));
                assertEquals(expected, log.append(new AgentEvent.Failed("sample")));
                assertEquals(expected, log.snapshot().getLast().id());
                log.clear();
                assertEquals(expected, log.lastTerminal().id());
            }
        }
    }
}
