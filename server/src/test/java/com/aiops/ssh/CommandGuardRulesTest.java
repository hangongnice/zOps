package com.aiops.ssh;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.audit.CommandAudit;
import com.aiops.config.SystemConfigService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 管理员自定义规则表。
 *
 * <p>基于 {@code allow / ask / deny} 三层规则表设计：内置判定是基础，
 * 规则表是覆盖层。测试覆盖三件事：
 * <ol>
 *   <li><b>匹配语义</b>：词边界前缀 —— {@code rm} 不该命中 {@code rmdir}，
 *       多条空白不影响匹配</li>
 *   <li><b>优先级</b>：deny &gt; ask &gt; allow；都没命中返回 null（交给内置判定）</li>
 *   <li><b>边界</b>：规则表只能加严不能放宽的两条红线（命令替换、受保护组件）</li>
 * </ol>
 */
class CommandGuardRulesTest {

    private SystemConfigService config(String deny, String ask, String allow) {
        SystemConfigService c = mock(SystemConfigService.class);
        java.util.Map<String, String> values = new java.util.HashMap<>();
        values.put(CommandGuard.KEY_DENY, deny);
        values.put(CommandGuard.KEY_ASK, ask);
        values.put(CommandGuard.KEY_ALLOW, allow);
        when(c.all()).thenReturn(values);
        return c;
    }

    private CommandGuard rules(String deny, String ask, String allow) {
        return new CommandGuard(config(deny, ask, allow));
    }

    // ==================== 匹配语义 ====================

    @Test
    void match_isWordBoundaryPrefix_notSubstring() {
        assertTrue(CommandGuard.matches("rm *", "rm -rf /tmp/x"), "带 * 的前缀应当命中");
        assertTrue(CommandGuard.matches("rm", "rm -rf /tmp/x"), "不带 * 也是前缀语义");
        assertTrue(CommandGuard.matches("rm", "rm"), "完全相等也算命中");
        assertFalse(CommandGuard.matches("rm", "rmdir /tmp/x"),
            "不能把 rmdir 也命中 —— 这正是要词边界而不是 startsWith 的原因");
        assertTrue(CommandGuard.matches("rm", "sudo rm -rf /"),
            "sudo 只是前缀，规则表要能看穿它");
    }

    @Test
    void match_ignoresExtraWhitespace() {
        // 模型给的命令常常多个空格，不该影响规则命中
        assertTrue(CommandGuard.matches("systemctl restart *", "systemctl   restart   nginx"));
        assertTrue(CommandGuard.matches("systemctl   restart", "systemctl restart nginx"));
    }

    @Test
    void match_starAlone_matchesEverything() {
        assertTrue(CommandGuard.matches("*", "任何东西 rm -rf /"));
    }

    @Test
    void parse_skipsBlankAndCommentLines() {
        java.util.List<String> list = CommandGuard.parse("""
            # 这是注释
            rm *

            reboot

            """);
        assertEquals(2, list.size());
        assertEquals("rm *", list.get(0));
        assertEquals("reboot", list.get(1));
    }

    // ==================== 优先级 ====================

    @Test
    void denyWins_overAskAndAllow() {
        CommandGuard r = rules("rm *", "rm *", "rm *");
        GuardDecision d = r.matchRules("rm -rf /tmp/x");
        assertEquals(GuardDecision.Level.HARD_BLOCK, d.getLevel(), "三张表都命中时 deny 优先");
    }

    @Test
    void askWins_overAllow() {
        CommandGuard r = rules(null, "systemctl restart *", "systemctl *");
        GuardDecision d = r.matchRules("systemctl restart nginx");
        assertEquals(GuardDecision.Level.DANGEROUS, d.getLevel(), "ask 应当在 allow 之前命中");
    }

    @Test
    void noMatch_returnsNull() {
        CommandGuard r = rules("rm *", null, null);
        assertNull(r.matchRules("df -h"), "没命中任何规则要返回 null，交给内置判定");
    }

    // ==================== 与内置判定的配合 ====================

    private CommandGuard guardWith(CommandGuard r) {
        return r;
    }

    @Test
    void denyRule_blocksSomethingBuiltinWouldAllow() {
        // 内置认为 df 是只读、直接放行；管理员可以自己把它拉黑
        CommandGuard g = guardWith(rules("df *", null, null));
        GuardDecision d = g.check("df -h", CommandAudit.SOURCE_MANUAL);

        assertFalse(d.allowed(), "被规则拉黑的命令不该放行");
        assertTrue(d.hardBlocked(), "deny 表应当是硬拒（连授权机会都不给）");
    }

    @Test
    void allowRule_letsBuiltinWriteRunAutonomously() {
        // 内置把 chmod 算普通写（全自动下会问）；管理员可以整类放行
        CommandGuard g = guardWith(rules(null, null, "chmod *"));
        GuardDecision d = g.check("chmod 755 /tmp/x", CommandAudit.SOURCE_MANUAL);

        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            "allow 表把它定为普通写：全自动模式下 AI 自主执行，需审批模式下仍会问");
    }

    // ==================== 两条红线：规则不能放宽 ====================

    @Test
    void allowRule_cannotDowngradeDangerousCommand() {
        // 放行规则只能放行「普通写」，不能把内置判为危险档的命令拉下来：
        // 否则管理员随手写一条 `rm *`，rm -rf / 在自动模式下就免确认执行了。
        CommandGuard g = guardWith(rules(null, null, "rm *"));
        GuardDecision d = g.check("rm -rf /var/lib/mysql", CommandAudit.SOURCE_MANUAL);

        assertEquals(GuardDecision.Level.DANGEROUS, d.getLevel(),
            "放行规则不能把危险命令降级成普通写：" + d.getReason());
    }

    @Test
    void allowRule_doesNotRaiseReadOnlyCommand() {
        // 反过来也不能抬：只读命令被一条放行规则抬成普通写后，
        // 「不打扰」模式下反而要多问一次，越配越难用。
        CommandGuard g = guardWith(rules(null, null, "df *"));
        GuardDecision d = g.check("df -h", CommandAudit.SOURCE_MANUAL);

        assertEquals(GuardDecision.Level.READ_ONLY, d.getLevel(),
            "放行规则不应抬高只读命令的等级");
    }

    @Test
    void allowAll_cannotOverrideCommandSubstitutionRedLine() {
        CommandGuard g = guardWith(rules(null, null, "*"));
        GuardDecision d = g.check("df $(reboot)", CommandAudit.SOURCE_MANUAL);

        assertTrue(d.hardBlocked(),
            "哪怕配了「全部放行」，命令替换仍必须硬拒 —— 内容看不清的东西不能执行");
    }

    @Test
    void allowAll_cannotOverrideProtectedComponentRedLine() {
        CommandGuard g = guardWith(rules(null, null, "*"));
        GuardDecision d = g.check("systemctl restart kubelet", CommandAudit.SOURCE_MANUAL);

        assertTrue(d.hardBlocked(),
            "碰 K8S 核心组件的写操作不能被「放行」规则解开");
    }

    @Test
    void noRulesConfigured_behavesExactlyAsBuiltin() {
        // 规则表空着 → 行为与引入规则表之前一致（这条保证"不配也不会变松"）
        CommandGuard g = guardWith(rules(null, null, null));
        CommandGuard plain = new CommandGuard();

        for (String cmd : new String[]{"df -h", "rm -rf /tmp/x", "systemctl restart nginx",
                                       "bash -c \"rm -rf /\"", "kubectl delete pod x"}) {
            assertEquals(plain.check(cmd, CommandAudit.SOURCE_MANUAL).getLevel(),
                g.check(cmd, CommandAudit.SOURCE_MANUAL).getLevel(),
                "没配规则时结论必须一致：" + cmd);
        }
    }

    @Test
    void guardWithoutRules_stillWorks() {
        // 测试里 new CommandGuard() 不注入规则表 —— 不能因此 NPE
        CommandGuard g = new CommandGuard();
        assertTrue(g.check("df -h", CommandAudit.SOURCE_MANUAL).allowed());
    }

    // ==================== 链式命令不能绕过 deny / ask ====================

    @Test
    void denyRule_appliesToAnySegmentOfChainedCommand() {
        CommandGuard r = rules("chmod", null, null);
        GuardDecision d = r.matchRules("df -h && chmod 777 /etc/shadow");
        assertTrue(d != null && d.hardBlocked(),
            "链式命令里只要有一段命中 deny，整条就必须硬拒绝");
    }

    @Test
    void askRule_appliesToAnySegmentOfChainedCommand() {
        CommandGuard r = rules(null, "iptables", null);
        GuardDecision d = r.matchRules("df -h; iptables -F");
        assertTrue(d != null && d.getLevel() == GuardDecision.Level.DANGEROUS,
            "链式命令里只要有一段命中 ask，整条就必须停下来问");
    }

    @Test
    void denyRule_seesThroughSudoPrefix() {
        CommandGuard r = rules("rm", null, null);
        GuardDecision d = r.matchRules("sudo rm -rf /tmp/x");
        assertTrue(d != null && d.hardBlocked(),
            "sudo 不能成为绕过「永不执行」名单的后门");
    }

    @Test
    void denyRuleStartingWithSudo_doesNotBecomeMatchAll() {
        // 规则本身也可以以 sudo 开头（"sudo *" = 所有 sudo 命令）。
        // 剥前缀只能剥「命令」，不能把规则也剥成 "*"，否则会误伤全部命令。
        CommandGuard r = rules("sudo *", null, null);

        assertNull(r.matchRules("df -h"), "普通命令不该命中 sudo 规则");
        GuardDecision d = r.matchRules("sudo rm -rf /tmp/x");
        assertTrue(d != null && d.hardBlocked(), "sudo 命令本身应命中");
    }
}
