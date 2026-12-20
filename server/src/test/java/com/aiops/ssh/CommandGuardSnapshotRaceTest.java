package com.aiops.ssh;

import com.aiops.config.SystemConfigService;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class CommandGuardSnapshotRaceTest {
    @Test void ruleDecisionNeverMixesOldAndNewSettings() {
        Map<String, String> oldRules = Map.of(
            CommandGuard.KEY_DENY, "", CommandGuard.KEY_ASK, "synthetic-action", CommandGuard.KEY_ALLOW, "");
        Map<String, String> newRules = Map.of(
            CommandGuard.KEY_DENY, "synthetic-action", CommandGuard.KEY_ASK, "", CommandGuard.KEY_ALLOW, "synthetic-action");
        var current = new AtomicReference<>(oldRules);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.get(anyString())).thenAnswer(call -> {
            String key = call.getArgument(0);
            String value = current.get().getOrDefault(key, "");
            if (CommandGuard.KEY_DENY.equals(key)) current.set(newRules);
            return value;
        });
        when(config.all()).thenAnswer(call -> {
            Map<String, String> snapshot = Map.copyOf(current.get());
            current.set(newRules);
            return snapshot;
        });

        CommandGuard.GuardDecision decision = new CommandGuard(config).matchRules("synthetic-action");
        assertNotNull(decision);
        assertTrue(decision.getLevel() == CommandGuard.GuardDecision.Level.DANGEROUS
                || decision.getLevel() == CommandGuard.GuardDecision.Level.HARD_BLOCK,
            "旧规则要求授权，新规则要求阻止，两者都不允许放行");
    }
}
