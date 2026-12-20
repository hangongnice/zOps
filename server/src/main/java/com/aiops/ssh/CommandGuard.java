package com.aiops.ssh;

import com.aiops.agent.TaskMode;
import com.aiops.config.SystemConfigService;
import com.aiops.ssh.guard.CommandInspectionRules;
import com.aiops.ssh.guard.GuardPolicyEvaluator;
import com.aiops.ssh.guard.GuardRuleCatalog;
import com.aiops.ssh.guard.OutputArgumentRules;
import com.aiops.ssh.guard.ShellTokenizer;
import com.aiops.ssh.guard.TextCommandRules;
import com.aiops.ssh.guard.UserCommandRules;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Set;

/**
 * 命令护栏兼容入口：逐段分词、只读白名单、核心组件保护与用户规则。
 *
 * <p>实际规则由 {@link GuardPolicyEvaluator} 按原有优先级编排。
 * 这仍然是静态分词与规则匹配，不能替代沙箱和容器隔离。
 */
@Component
public class CommandGuard {

    public static final String KEY_DENY = "guard.deny";

    public static final String KEY_ASK = "guard.ask";

    public static final String KEY_ALLOW = "guard.allow";

    public static final Set<String> PROTECTED_SERVICES = GuardRuleCatalog.PROTECTED_SERVICES;
    public static final Set<String> K8S_CORE_SERVICES = GuardRuleCatalog.K8S_CORE_SERVICES;
    private final GuardPolicyEvaluator evaluator;

    public CommandGuard() { this(null); }

    @Autowired
    public CommandGuard(SystemConfigService configService) {
        this.evaluator = new GuardPolicyEvaluator(configService);
    }

    static String stripGrouping(String cmd) {
        return ShellTokenizer.stripGrouping(cmd);
    }

    static GuardDecision judgeEnvAssignment(String token) {
        return CommandInspectionRules.judgeEnvAssignment(token);
    }

    public GuardDecision check(String command, String source) {
        return evaluator.check(command, source);
    }

    public GuardDecision check(String command, String source, TaskMode mode) {
        return evaluator.check(command, source, mode);
    }

    public GuardDecision check(String command, String source, TaskMode mode,
                               boolean consultation) {
        return evaluator.check(command, source, mode, consultation);
    }

    public GuardDecision check(String command, String source, TaskMode mode,
                               boolean consultation, boolean personalFullAuto) {
        return evaluator.check(command, source, mode, consultation, personalFullAuto);
    }

    public GuardDecision checkStrict(String command) {
        return check(command, com.aiops.audit.CommandAudit.SOURCE_AGENT);
    }

    public static GuardDecision checkTeamOperatorTakeover(String command, GuardDecision base) {
        return DeployPolicy.checkTeamOperatorTakeover(command, base);
    }

    static GuardDecision checkProgramExecutorArgs(String exe, List<String> argv) {
        return OutputArgumentRules.checkProgramExecutorArgs(exe, argv);
    }

    static GuardDecision checkSedExecution(List<String> argv) {
        return TextCommandRules.checkSedExecution(argv);
    }

    static boolean isEnvAssignment(String token) {
        return ShellTokenizer.isEnvAssignment(token);
    }

    static String stripHeredocBodies(String cmd) {
        return ShellTokenizer.stripHeredocBodies(cmd);
    }

    static boolean hasHeredocOperator(String cmd) {
        return ShellTokenizer.hasHeredocOperator(cmd);
    }

    static int heredocOpIndex(String line) {
        return ShellTokenizer.heredocOpIndex(line);
    }

    static List<String> splitSegments(String cmd) {
        return ShellTokenizer.splitSegments(cmd);
    }

    static List<String> tokenize(String segment) {
        return ShellTokenizer.tokenize(segment);
    }

    GuardDecision matchRules(String command) {
        return evaluator.matchRules(command);
    }

    public List<String> list(String key) {
        return evaluator.list(key);
    }

    static List<String> parse(String raw) {
        return UserCommandRules.parse(raw);
    }

    static String firstMatch(List<String> rules, String cmd) {
        return UserCommandRules.firstMatch(rules, cmd);
    }

    static String firstSegmentMatch(List<String> rules, String cmd) {
        return UserCommandRules.firstSegmentMatch(rules, cmd);
    }

    static boolean matches(String rule, String cmd) {
        return UserCommandRules.matches(rule, cmd);
    }

    static String normalize(String s) {
        return UserCommandRules.normalize(s);
    }

    static String normalizeRule(String s) {
        return UserCommandRules.normalizeRule(s);
    }

    public static final class GuardDecision {

        public enum Level {
            READ_ONLY,
            NORMAL_WRITE,
            DANGEROUS,
            HARD_BLOCK
        }

        private final Level level;
        private final String reason;
        private final boolean fromUserRule;
        private final boolean explicitApprovalRequired;

        public GuardDecision(Level level, String reason) {
            this(level, reason, false);
        }

        public GuardDecision(Level level, String reason, boolean fromUserRule) {
            this(level, reason, fromUserRule, false);
        }

        private GuardDecision(Level level, String reason, boolean fromUserRule, boolean explicitApprovalRequired) {
            this.level = level;
            this.reason = reason;
            this.fromUserRule = fromUserRule;
            this.explicitApprovalRequired = explicitApprovalRequired;
        }

        private static final GuardDecision ALLOW =
            new GuardDecision(Level.READ_ONLY, null, false);

        public static GuardDecision allow() {
            return ALLOW;
        }

        public static GuardDecision readOnly() {
            return ALLOW;
        }

        public static GuardDecision normalWrite(String reason) {
            return new GuardDecision(Level.NORMAL_WRITE, reason, false);
        }

        // 危险档的具体处置由 PermissionMode.decide 决定：默认 / 自动接受修改模式下要人确认；
        // 「自动 + AI 自审」与「全自动执行」模式下由自审把关后放行。
        // dangerousByUserRule 是例外：用户配的「必须授权」规则在任何模式下都要人确认，
        // 只加严，不能被别的规则越过。
        public static GuardDecision dangerous(String reason) {
            return new GuardDecision(Level.DANGEROUS, reason, false);
        }

        /** 内容无法静态检查的脚本，自动模式与计划批准也不能代替单次确认。 */
        public static GuardDecision explicitApproval(String reason) {
            return new GuardDecision(Level.DANGEROUS, reason, false, true);
        }

        public static GuardDecision dangerousByUserRule(String reason) {
            return new GuardDecision(Level.DANGEROUS, reason, true);
        }

        public static GuardDecision normalWriteByUserRule(String reason) {
            return new GuardDecision(Level.NORMAL_WRITE, reason, true);
        }

        public static GuardDecision hardBlock(String reason) {
            return new GuardDecision(Level.HARD_BLOCK, reason, false);
        }

        public boolean allowed() {
            return level == Level.READ_ONLY;
        }

        public boolean needsApproval() {
            return level == Level.NORMAL_WRITE || level == Level.DANGEROUS;
        }

        public boolean hardBlocked() {
            return level == Level.HARD_BLOCK;
        }

        public Level getLevel() {
            return level;
        }

        public String getReason() {
            return reason;
        }

        public boolean isFromUserRule() {
            return fromUserRule;
        }

        public boolean requiresExplicitApproval() {
            return explicitApprovalRequired;
        }

        @Override
        public String toString() {
            return "GuardDecision{level=" + level + ", reason=" + reason
                + ", fromUserRule=" + fromUserRule + "}";
        }
    }

}
