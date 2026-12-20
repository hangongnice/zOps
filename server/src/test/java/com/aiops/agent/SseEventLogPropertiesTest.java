package com.aiops.agent;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SseEventLogPropertiesTest {
    @Test
    void exhaustiveSixStepHistoriesKeepOriginalIdsAndIndependentTerminalState() {
        // 六个动作的全部 6^6 条轨迹。clear 只清正文，clearTerminal 只清结束标记。
        for (int trace = 0; trace < 46656; trace++) {
            var log = new SseEventLog();
            var history = new ArrayList<SseEventLog.Entry>();
            SseEventLog.Entry terminal = null;
            long next = 0;
            int remaining = trace;
            for (int i = 0; i < 6; i++, remaining /= 6) {
                int action = remaining % 6;
                if (action == 0) {
                    log.clear();
                    history.clear();
                } else if (action == 1) {
                    log.clearTerminal();
                    terminal = null;
                } else {
                    AgentEvent e = switch (action) {
                        case 2 -> new AgentEvent.AssistantText("text");
                        case 3 -> new AgentEvent.Final("done", 1, 1, null);
                        case 4 -> new AgentEvent.Failed("failure");
                        default -> new AgentEvent.Cancelled("cancel");
                    };
                    assertEquals(next, log.append(e).longValueExact());
                    var entry = new SseEventLog.Entry(java.math.BigInteger.valueOf(next++), e);
                    history.add(entry);
                    if (action != 2) terminal = entry;
                }
                assertEquals(history, log.snapshot());
                assertEquals(terminal, log.lastTerminal());
            }
        }
    }
}
