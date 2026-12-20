package com.aiops.config;
import com.aiops.agent.TaskMode;
import com.aiops.ssh.CommandGuard.GuardDecision;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 权限模式协议约定：取值、映射、判定矩阵。
 *
 * <p>wire 值是前后端与配置持久化的协议标识，必须保持严格稳定。
 */
class PermissionModeTest {

    // ==================== 取值与映射 ====================

    @Test
    void wireValues_matchProtocolSpecExactly() {
        assertEquals("default", PermissionMode.DEFAULT.wire());
        assertEquals("acceptEdits", PermissionMode.ACCEPT_EDITS.wire());
        assertEquals("plan", PermissionMode.PLAN.wire());
        assertEquals("dontAsk", PermissionMode.DONT_ASK.wire());
        assertEquals("bypassPermissions", PermissionMode.BYPASS_PERMISSIONS.wire());
        assertEquals("auto", PermissionMode.AUTO.wire());
        assertEquals("fullAuto", PermissionMode.FULL_AUTO.wire());
        assertEquals(7, PermissionMode.values().length, "权限模式共七个标准取值，一个不多一个不少");
    }

    @Test
    void fromWire_roundTripsAndToleratesWhitespaceAndCase() {
        for (PermissionMode m : PermissionMode.values()) {
            if (m == PermissionMode.ACCEPT_EDITS || m == PermissionMode.BYPASS_PERMISSIONS) {
                continue; // 这两个已并入默认档，旧值统一归一，见下一条用例
            }
            assertEquals(m, PermissionMode.fromWire(m.wire()));
        }
        assertEquals(PermissionMode.PLAN, PermissionMode.fromWire("  plan "));
    }

    /**
     * 合并档位：acceptEdits / bypassPermissions 与 default 的行为完全相同，
     * 历史配置读到后直接归一，不能让界面和日志继续冒出已不存在的档位。
     */
    @Test
    void fromWire_normalizesMergedLegacyModesToDefault() {
        assertEquals(PermissionMode.DEFAULT, PermissionMode.fromWire("acceptEdits"));
        assertEquals(PermissionMode.DEFAULT, PermissionMode.fromWire("bypassPermissions"));
        assertEquals(PermissionMode.DEFAULT, PermissionMode.fromWire("  AcceptEdits "));
    }

    /** 脏数据不能把服务打挂：认不出来就是 null，由调用方兜底 */
    @Test
    void fromWire_unknownReturnsNull() {
        assertNull(PermissionMode.fromWire("FULL_AUTO"), "旧值不是新取值");
        assertNull(PermissionMode.fromWire(""));
        assertNull(PermissionMode.fromWire(null));
    }

    // ==================== 判定矩阵 ====================

    private static final GuardDecision.Level RO = GuardDecision.Level.READ_ONLY;
    private static final GuardDecision.Level NW = GuardDecision.Level.NORMAL_WRITE;
    private static final GuardDecision.Level DG = GuardDecision.Level.DANGEROUS;
    private static final GuardDecision.Level HB = GuardDecision.Level.HARD_BLOCK;

    private static PermissionMode.Disposition d(PermissionMode m, GuardDecision.Level l) {
        return PermissionMode.decide(m, l, false);
    }

    @Test
    void hardBlock_isDeniedInEveryMode() {
        for (PermissionMode m : PermissionMode.values()) {
            assertEquals(PermissionMode.Disposition.DENY, d(m, HB), m + " 也必须拒绝硬拒绝命令");
        }
    }

    @Test
    void readOnly_runsInEveryMode() {
        for (PermissionMode m : PermissionMode.values()) {
            assertEquals(PermissionMode.Disposition.RUN, d(m, RO), m + " 下只读命令都该直接跑");
        }
    }

    @Test
    void default_asksForEveryWrite() {
        assertEquals(PermissionMode.Disposition.ASK, d(PermissionMode.DEFAULT, NW));
        assertEquals(PermissionMode.Disposition.ASK, d(PermissionMode.DEFAULT, DG));
    }

    /** acceptEdits 落到本项目 = 只读免批 + **普通写免批** + 危险仍问人 */
    @Test
    void acceptEdits_runsNormalWrites_butAsksForDangerous() {
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.ACCEPT_EDITS, NW));
        assertEquals(PermissionMode.Disposition.ASK, d(PermissionMode.ACCEPT_EDITS, DG));
    }

    /** plan：写操作一律不动手，**连规则表放行的也不动** */
    @Test
    void plan_deniesEveryWrite_evenUserApproved() {
        assertEquals(PermissionMode.Disposition.DENY, d(PermissionMode.PLAN, NW));
        assertEquals(PermissionMode.Disposition.DENY, d(PermissionMode.PLAN, DG));
        assertEquals(PermissionMode.Disposition.DENY,
            PermissionMode.decide(PermissionMode.PLAN, NW, true));
    }

    /** dontAsk：只跑「放行」表里预先批准的，其余拒绝 */
    @Test
    void dontAsk_runsOnlyUserApprovedNormalWrite() {
        assertEquals(PermissionMode.Disposition.DENY, d(PermissionMode.DONT_ASK, NW));
        assertEquals(PermissionMode.Disposition.RUN,
            PermissionMode.decide(PermissionMode.DONT_ASK, NW, true));
    }

    /**
     * 规则表「必须授权」栏命中的命令（DANGEROUS + fromUserRule=true），
     * 在「不打扰」模式下必须拒绝：该模式从不弹框，无法满足授权要求，
     * 唯一安全的做法是 fail closed。
     *
     * <p>这与 {@code dontAsk} 模式的语义一致：未被预先批准就拒绝，
     * 而「必须授权」不属于预先批准。
     */
    @Test
    void dontAsk_deniesCommandsUserMarkedAsMustAuthorize() {
        assertEquals(PermissionMode.Disposition.DENY,
            PermissionMode.decide(PermissionMode.DONT_ASK, DG, true),
            "「必须授权」的命令在不打扰模式下必须拒绝，不能悄悄跑");
    }

    /** bypassPermissions：普通写放行；危险档与用户规则表要求授权的一律问 */
    @Test
    void bypassPermissions_runsNormalWritesButAsksDangerous() {
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.BYPASS_PERMISSIONS, NW));
        assertEquals(PermissionMode.Disposition.ASK, d(PermissionMode.BYPASS_PERMISSIONS, DG),
            "危险操作在全自动模式下也要确认");
        assertEquals(PermissionMode.Disposition.ASK,
            PermissionMode.decide(PermissionMode.BYPASS_PERMISSIONS, DG, true));
    }

    /** auto：工具层一律放行到自审环节（低跑/中问/高拒由 AI 自审决定） */
    @Test
    void auto_letsWritesThrough_toTheReviewStep() {
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.AUTO, NW));
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.AUTO, DG));
        assertEquals(PermissionMode.Disposition.ASK,
            PermissionMode.decide(PermissionMode.AUTO, DG, true), "用户规则表优先");
    }

    // ==================== 部署模式 ====================

    @Test
    void deployModeRunsNormalWriteWithoutAsking() {
        assertEquals(PermissionMode.Disposition.RUN,
            PermissionMode.decide(PermissionMode.DEFAULT,
                GuardDecision.Level.NORMAL_WRITE, false, TaskMode.DEPLOY));
    }

    @Test
    void deployModeStillBlocksHardBlock() {
        assertEquals(PermissionMode.Disposition.DENY,
            PermissionMode.decide(PermissionMode.BYPASS_PERMISSIONS,
                GuardDecision.Level.HARD_BLOCK, false, TaskMode.DEPLOY));
    }

    @Test
    void deployModeDangerousStillAsksByDefault() {
        assertEquals(PermissionMode.Disposition.ASK,
            PermissionMode.decide(PermissionMode.DEFAULT,
                GuardDecision.Level.DANGEROUS, false, TaskMode.DEPLOY));
    }

    @Test
    void diagnoseModeUnchanged() {
        assertEquals(PermissionMode.Disposition.ASK,
            PermissionMode.decide(PermissionMode.DEFAULT,
                GuardDecision.Level.NORMAL_WRITE, false, TaskMode.DIAGNOSE));
    }

    @Test
    void fullAuto_runsDangerousAndExplicitApproval_butStillDeniesHardBlock() {
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.FULL_AUTO, NW));
        assertEquals(PermissionMode.Disposition.RUN, d(PermissionMode.FULL_AUTO, DG));
        assertEquals(PermissionMode.Disposition.RUN,
            PermissionMode.decide(PermissionMode.FULL_AUTO, DG, true, TaskMode.DEPLOY));
        assertEquals(PermissionMode.Disposition.RUN,
            PermissionMode.decide(PermissionMode.FULL_AUTO,
                GuardDecision.explicitApproval("脚本文件"), TaskMode.DEPLOY));
        assertEquals(PermissionMode.Disposition.DENY,
            PermissionMode.decide(PermissionMode.FULL_AUTO, HB, false, TaskMode.DEPLOY));
    }
}