package com.aiops.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentLoopFinalTextTest {

    @Test
    void normalText_isReturnedAsIs() {
        assertEquals("结论：磁盘正常", AgentLoop.finalText("结论：磁盘正常", "stop"));
    }

    @Test
    void emptyText_withLengthReason_explainsTokenBudget() {
        String s = AgentLoop.finalText("", "length");
        assertTrue(s.contains("max_tokens"), "应说明是输出额度用尽：" + s);
        assertTrue(s.contains("思考"), "应说明思考占满了额度：" + s);
    }

    @Test
    void emptyText_withoutLengthReason_isStillReadable() {
        String s = AgentLoop.finalText(null, "stop");
        assertTrue(s.contains("模型没有给出文字回复"), "应给出可读的空回复提示：" + s);
    }
}
