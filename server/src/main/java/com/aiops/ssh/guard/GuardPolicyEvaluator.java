package com.aiops.ssh.guard;

import com.aiops.agent.TaskMode;
import com.aiops.config.SystemConfigService;
import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.ssh.GuardDeployPolicyBridge;
import java.util.List;
import java.util.Locale;
import static com.aiops.ssh.guard.CommandInspectionRules.checkBuiltin;
import static com.aiops.ssh.guard.GuardRuleCatalog.PROTECTED_SERVICES;
import static com.aiops.ssh.guard.ShellTokenizer.checkHardBottom;
import static com.aiops.ssh.guard.ShellTokenizer.hasHeredocOperator;
import static com.aiops.ssh.guard.ShellTokenizer.splitSegments;
import static com.aiops.ssh.guard.ShellTokenizer.stripGrouping;
import static com.aiops.ssh.guard.ShellTokenizer.tokenize;

/** Ordered policy chain: hard limits, task mode, built-in checks and user rules. */
public final class GuardPolicyEvaluator {
    private final UserCommandRules userRules;

    public GuardPolicyEvaluator(SystemConfigService configService) {
        this.userRules = new UserCommandRules(configService);
    }

    public GuardDecision matchRules(String command) { return userRules.matchRules(command); }
    public List<String> list(String key) { return userRules.list(key); }

    // 判定顺序：① 硬底线（命令替换，用户规则也不能放宽）② 用户规则表（deny>ask>allow）
    // ③ 内置判定 ④ 受保护组件硬拒。规则表是"覆盖层"而非唯一来源，
    // 这样"一条规则都没配"时行为与引入前完全一致，不会出现"配置空着 = 什么都不拦"。
    public GuardDecision check(String command, String source) {
        // 不传任务模式的调用（手工执行、运维工具集）保持原有判定，
        // 不受「排查模式只读」这条会话级硬规则影响。
        return check(command, source, null);
    }

    public GuardDecision check(String command, String source, TaskMode mode) {
        return check(command, source, mode, false);
    }

    /**
     * @param consultation true 表示专家会诊阶段的只读补查。被拦时的提示改用会诊语义，
     *                     避免专家把"当前是排查模式"当成证据写进结论。
     */
    public GuardDecision check(String command, String source, TaskMode mode,
                               boolean consultation) {
        return check(command, source, mode, consultation, false);
    }

    /**
     * @param personalFullAuto true 表示个人版部署会话处于「全自动完全放行」模式：
     *                         放开 reboot/命令替换/脚本等，仅保留用户「永不执行」规则与最极端毁盘拦截。
     */
    public GuardDecision check(String command, String source, TaskMode mode,
                               boolean consultation, boolean personalFullAuto) {
        if (mode == TaskMode.MATERIAL) return GuardDecision.hardBlock("材料解读无法执行主机命令");
        if (personalFullAuto && mode == TaskMode.DEPLOY && !consultation) {
            if (command == null || command.isBlank()) {
                return GuardDecision.hardBlock("命令为空");
            }
            String cmd = command.trim();
            GuardDecision byRule = matchRules(cmd);
            if (byRule != null && byRule.getLevel() == GuardDecision.Level.HARD_BLOCK) {
                return byRule;
            }
            if (checkHardBottom(cmd) == null && !hasHeredocOperator(cmd)) {
                GuardDecision builtin = checkBuiltin(cmd);
                if (builtin.getLevel() == GuardDecision.Level.READ_ONLY) {
                    return mergeRuleDecision(builtin, byRule);
                }
            }
            GuardDecision deploy = GuardDeployPolicyBridge.decidePersonalFullAuto(command);
            return mergeRuleDecision(deploy, byRule);
        }
        // 分组符会藏住真实命令名（(rm -rf /) / {reboot}）：先剥掉再按内层命令判定。
        // 剥离只影响判定对象，真正发给 sshd 的仍是原始命令。
        String ungrouped = stripGrouping(command);
        if (ungrouped != null) {
            if (stripGrouping(ungrouped) != null) {
                return GuardDecision.hardBlock("命令的分组结构无法静态判定：" + command);
            }
            return check(ungrouped, source, mode, consultation, false);
        }
        GuardDecision bottom = checkHardBottom(command);
        if (bottom != null) {
            return bottom;
        }
        String cmd = command.trim();

        if (mode == TaskMode.DEPLOY) {
            // 只读命令沿用现有内置判定，不进入部署黑名单
            GuardDecision builtin = checkBuiltin(cmd);
            // 但「只读」这个结论不能用于含 heredoc 的命令：checkBuiltin 走
            // splitSegments，而 splitSegments 会把 heredoc 正文抹成空行，
            // 于是 `cat <<'EOF'` 看起来是只读，正文里的 `rm -rf /` 却会被
            // 原样发给 sshd 真的执行 —— 判定串与执行串不一致。
            if (builtin.getLevel() == GuardDecision.Level.READ_ONLY
                && !hasHeredocOperator(cmd)) {
                return mergeRuleDecision(builtin, matchRules(cmd));
            }
            // 部署黑名单 + 用户规则：规则仍然只能加严，不能放宽
            //
            // 部署口径以 DeployPolicy 为准，这是项目的设计取舍：部署模式把审批从
            // 「每条命令」上移到「这次授权」，所以日常部署动作（rm 缓存目录、
            // ufw allow、bash -c 小脚本）在这里不再逐条弹审批。代价是
            // DeployPolicy 必须自己认全所有需要拦的东西 —— 内置判定里那条
            // 「只读白名单命令其实能执行外部程序」的规则，DeployPolicy 也要有一份。
            // 两边共用同一个方法（checkProgramExecutorArgs / checkSedExecution），
            // 免得各写一份再漂移。
            GuardDecision deploy = GuardDeployPolicyBridge.decide(command);
            GuardDecision byRule = matchRules(cmd);
            return mergeRuleDecision(deploy, byRule);
        }

        GuardDecision builtin = checkBuiltin(cmd);

        GuardDecision byRule = matchRules(cmd);
        // 规则表是覆盖层，但只能「加严」或「放行普通写」，不能把危险命令降级 ——
        // 否则管理员配一条 `rm *` 放行规则，`rm -rf /` 就会在自动模式下静默执行。
        // 放行规则的"整条命令前缀匹配"还要求链式命令的每一段都被同一规则覆盖，
        // 避免 `df -h && iptables -F` 借一条 `df` 规则整条放行。
        GuardDecision decision = mergeRuleDecision(builtin, byRule);

        if (!builtin.allowed()) {
            String hitProtected = findProtectedToken(cmd);
            if (hitProtected != null) {
                return GuardDecision.hardBlock(
                    "命令 '…" + hitProtected + "…' 属于受保护的核心组件（K8S 集群关键部分），"
                        + "任何修改类操作都被硬性禁止，即使人工批准也不允许执行。"
                        + "原始拦截原因：" + builtin.getReason());
            }
        }
        // 排查模式硬规则：只做只读诊断。
        // 写操作在护栏层直接硬拒，任何审批模式都放不过去 ——
        // 要改系统必须切到部署模式（需管理员授权），两条路径互不越界。
        if (mode == TaskMode.DIAGNOSE
            && decision.getLevel() != GuardDecision.Level.READ_ONLY) {
            String reason = consultation
                ? "专家会诊阶段只做只读补查，这条写操作不会在这里执行。"
                    + "请把需要执行的变更写进结论的「执行要点」，交给执行阶段处理。"
                : "当前是排查模式，只做只读诊断。修改系统的命令一律不执行；"
                    + "需要变更请切换到部署模式，部署模式需要管理员授权。";
            return GuardDecision.hardBlock(
                reason + (decision.getReason() == null ? "" : "原始判定：" + decision.getReason()));
        }
        return decision;
    }

    /**
     * 合并「内置判定」与「用户规则」：规则只能加严，不能放宽到内置判定之下。
     *
     * <p>唯一允许的放宽是「放行普通写」——内置判为普通写的命令，管理员可以预批准，
     * 「不打扰」模式下不再逐个问。内置判为危险或硬拒的命令，规则命中也保持原档：
     * 否则一条 {@code rm *} 放行规则就能让 {@code rm -rf /} 变成免确认的普通写。
     */
    private static GuardDecision mergeRuleDecision(GuardDecision builtin, GuardDecision byRule) {
        if (byRule == null) {
            return builtin;
        }
        // 「永不执行」规则：拉黑就是拉黑，永远最严
        if (byRule.getLevel() == GuardDecision.Level.HARD_BLOCK) {
            return byRule;
        }
        // 「放行」规则：只在命令本身至多是普通写时生效，不抬高也不降低已有等级
        if (byRule.isFromUserRule() && byRule.getLevel() == GuardDecision.Level.NORMAL_WRITE) {
            return builtin.getLevel() == GuardDecision.Level.NORMAL_WRITE ? byRule : builtin;
        }
        // 「必须授权」规则（危险档）与其它情况：取更严的一档
        return byRule.getLevel().compareTo(builtin.getLevel()) >= 0 ? byRule : builtin;
    }

    private String findProtectedToken(String cmd) {
        for (String seg : splitSegments(cmd)) {
            for (String token : tokenize(seg)) {
                if (PROTECTED_SERVICES.contains(token.toLowerCase(Locale.ROOT))) {
                    return token;
                }
            }
        }
        return null;
    }
}
