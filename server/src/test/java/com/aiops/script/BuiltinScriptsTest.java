package com.aiops.script;

import com.aiops.audit.CommandAudit;
import com.aiops.ssh.CommandGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置脚本必须自己就能执行：它们走与定时任务相同的只读护栏，
 * 如果哪条被拦，用户点「执行」也只会看到拒绝提示。
 */
class BuiltinScriptsTest {

    @Test
    @DisplayName("每条内置脚本都能通过命令护栏")
    void everyBuiltinIsAllowedByGuard() {
        CommandGuard guard = new CommandGuard();
        for (BuiltinScripts.Entry e : BuiltinScripts.ENTRIES) {
            var decision = guard.check(e.command(), CommandAudit.SOURCE_SCRIPT);
            assertTrue(decision.allowed(),
                "内置脚本「" + e.name() + "」被护栏拦下：" + decision.getReason());
        }
    }

    @Test
    @DisplayName("内置脚本名字唯一 —— 补齐内置脚本按名字判断是否已存在")
    void namesAreUnique() {
        Set<String> seen = new HashSet<>();
        for (BuiltinScripts.Entry e : BuiltinScripts.ENTRIES) {
            assertTrue(seen.add(e.name()), "内置脚本名重复：" + e.name());
        }
    }
}
