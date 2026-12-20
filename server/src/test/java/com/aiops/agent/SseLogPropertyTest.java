package com.aiops.agent;

import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SseLogPropertyTest {
    @Test void anyRoundBoundaryPreservesTheSequenceAndOnlyClearsTheIntendedState() {
        for (long seed = 0; seed < 16; seed++) {
            var log = new SseEventLog();
            var random = new Random(seed);
            long next = 0, sinceClear = 0, terminal = -1;
            for (int step = 0; step < SseEventLog.CAPACITY * 3; step++) {
                int action = random.nextInt(1000);
                if (action == 0 && step > SseEventLog.CAPACITY) {
                    log.clear();
                    sinceClear = 0;
                } else if (action < 10) {
                    log.clearTerminal();
                    terminal = -1;
                } else {
                    AgentEvent e = switch (action) {
                        case 10 -> new AgentEvent.Failed("failed");
                        case 11 -> new AgentEvent.Cancelled("cancelled");
                        case 12 -> new AgentEvent.Final("done", 0, 0, null);
                        default -> new AgentEvent.AssistantText("sample");
                    };
                    if (action <= 12) terminal = next;
                    assertEquals(next++, log.append(e).longValueExact());
                    sinceClear++;
                }
                assertEquals(terminal, log.lastTerminal() == null ? -1 : log.lastTerminal().id().longValueExact());
                assertEquals(sinceClear > SseEventLog.CAPACITY, log.truncated());
                if (step % 211 == 0 || action == 0) {
                    var snapshot = log.snapshot();
                    assertEquals(Math.min(sinceClear, SseEventLog.CAPACITY), snapshot.size());
                    for (int i = 0; i < snapshot.size(); i++) assertEquals(next - snapshot.size() + i, snapshot.get(i).id().longValueExact());
                    snapshot.clear();
                    assertEquals(sinceClear == 0, log.isEmpty());
                }
            }
        }
    }
}
