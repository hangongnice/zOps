package com.aiops.agent.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExecCommandToolTimeoutTest {

    @Test
    void unsetUsesFallback() {
        assertEquals(20, ExecCommandTool.resolveTimeout(null, 20));
    }

    @Test
    void explicitValueIsUsed() {
        assertEquals(120, ExecCommandTool.resolveTimeout(120, 20));
    }

    @Test
    void valueAboveMaxIsClamped() {
        assertEquals(300, ExecCommandTool.resolveTimeout(999, 20));
    }

    @Test
    void nonPositiveFallsBack() {
        assertEquals(20, ExecCommandTool.resolveTimeout(0, 20));
        assertEquals(20, ExecCommandTool.resolveTimeout(-5, 20));
    }
}
