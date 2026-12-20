package com.aiops.config;
import com.aiops.agent.TaskMode;
import com.aiops.ssh.CommandGuard.GuardDecision;

/** 命令执行模式，以及「模式 × 风险等级 → 放行/询问/拒绝」的唯一判定入口。 */
public enum PermissionMode {
    DEFAULT("default"),
    ACCEPT_EDITS("acceptEdits"),
    PLAN("plan"),
    DONT_ASK("dontAsk"),
    BYPASS_PERMISSIONS("bypassPermissions"),
    AUTO("auto"),
    FULL_AUTO("fullAuto");
    private final String wire;

    PermissionMode(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    /**
     * 能力强度：数值越大，默认可自动执行的范围越宽。
     *
     * <p>用于「管理员天花板」取较小值。DONT_ASK 只在用户预放行时放行、否则一律拒绝，
     * 整体比 DEFAULT 更保守，所以排在 DEFAULT 前面。
     */
    public int strength() {
        return switch (this) {
            case PLAN -> 0;
            case DONT_ASK -> 1;
            case DEFAULT -> 2;
            case ACCEPT_EDITS -> 3;
            case AUTO -> 4;
            case BYPASS_PERMISSIONS -> 5;
            case FULL_AUTO -> 6;
        };
    }

    public static PermissionMode fromWire(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        // 已合并的旧档位：acceptEdits / bypassPermissions 与 default 的行为完全相同，
        // 直接归一，避免历史配置让界面和日志继续显示不存在的档位。
        if ("acceptEdits".equalsIgnoreCase(t) || "bypassPermissions".equalsIgnoreCase(t)) {
            return DEFAULT;
        }
        for (PermissionMode m : values()) {
            if (m.wire.equalsIgnoreCase(t)) {
                return m;
            }
        }
        return null;
    }

    public enum Disposition {
        RUN,
        ASK,
        DENY
    }

    /** 在现有模式矩阵之外保留护栏要求的逐次人工确认（全自动完全放行模式除外）。 */
    public static Disposition decide(PermissionMode mode, GuardDecision decision, TaskMode taskMode) {
        Disposition disposition = decide(mode, decision.getLevel(), decision.isFromUserRule(), taskMode);
        if (mode != FULL_AUTO && decision.requiresExplicitApproval() && disposition == Disposition.RUN) {
            return Disposition.ASK;
        }
        return disposition;
    }

    // 硬拒绝适用于所有模式。FULL_AUTO 沿用现有协议，其他等级直接放行。
    public static Disposition decide(PermissionMode mode, GuardDecision.Level level,
                                     boolean fromUserRule) {
        return decide(mode, level, fromUserRule, TaskMode.DIAGNOSE);
    }

    public static Disposition decide(PermissionMode mode, GuardDecision.Level level,
                                     boolean fromUserRule, TaskMode taskMode) {
        if (level == GuardDecision.Level.HARD_BLOCK) {
            return Disposition.DENY;
        }

        if (level == GuardDecision.Level.READ_ONLY) {
            return Disposition.RUN;
        }

        // 以下只剩普通写与危险操作。部署仅放宽默认模式的普通写，不能覆盖用户规则。
        boolean normal = level == GuardDecision.Level.NORMAL_WRITE;
        return switch (mode) {
            case DEFAULT -> taskMode == TaskMode.DEPLOY && normal && !fromUserRule
                ? Disposition.RUN : Disposition.ASK;
            case ACCEPT_EDITS, BYPASS_PERMISSIONS -> normal ? Disposition.RUN : Disposition.ASK;
            case PLAN -> Disposition.DENY;
            case DONT_ASK -> fromUserRule && normal ? Disposition.RUN : Disposition.DENY;
            case AUTO -> fromUserRule && level == GuardDecision.Level.DANGEROUS
                ? Disposition.ASK : Disposition.RUN;
            case FULL_AUTO -> Disposition.RUN;
        };
    }
}
