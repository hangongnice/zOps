package com.aiops.config;

import com.aiops.agent.TaskMode;
import com.aiops.ssh.CommandGuard.GuardDecision;
import org.junit.jupiter.api.Test;
import java.util.Locale;
import static com.aiops.config.PermissionMode.*;
import static com.aiops.config.PermissionMode.Disposition.*;
import static com.aiops.ssh.CommandGuard.GuardDecision.Level.*;
import static org.junit.jupiter.api.Assertions.*;

class PermissionPropertiesTest {
    @Test
    void canonicalizationIsStableEvenForLegacyNames() {
        for (var mode : PermissionMode.values()) {
            var canonical = mode == BYPASS_PERMISSIONS || mode == ACCEPT_EDITS ? DEFAULT : mode;
            for (var spelling : new String[]{mode.wire(), mode.wire().toUpperCase(Locale.ROOT), mode.wire().toLowerCase(Locale.ROOT)}) {
                var parsed = fromWire(" \t" + spelling + " ");
                assertEquals(canonical, parsed);
                assertEquals(parsed, fromWire(parsed.wire()));
            }
        }
    }

    @Test
    void authorizationInvariantsCoverTheEntireDecisionMatrix() {
        for (var mode : PermissionMode.values()) for (var task : TaskMode.values()) {
            for (var level : GuardDecision.Level.values()) for (boolean user : new boolean[]{true, false}) {
                var actual = decide(mode, new GuardDecision(level, "test", user), task);
                var context = mode + "/" + task + "/" + level + "/" + user;
                assertEquals(decide(mode, level, user, task), actual, context);
                if (level == HARD_BLOCK) assertEquals(DENY, actual, context);
                if (level == READ_ONLY) assertEquals(RUN, actual, context);
                if (level != READ_ONLY && mode == PLAN) assertEquals(DENY, actual, context);
                if (level == DANGEROUS && user && mode != FULL_AUTO) assertNotEquals(RUN, actual, context);
                if (mode == DONT_ASK) assertNotEquals(ASK, actual, context);
                if (level != NORMAL_WRITE || user || mode != DEFAULT)
                    assertEquals(decide(mode, level, user), actual, context);
            }
            assertEquals(mode == FULL_AUTO, decide(mode, GuardDecision.explicitApproval("test"), task) == RUN);
        }
    }
}
