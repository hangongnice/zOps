package com.aiops.host;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.ApiResponse;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.Map;

/** 手工命令和报告修复共用的授权、护栏与审计出口。 */
@Service
public class HostExecutionService {
    private static final Logger log = LoggerFactory.getLogger(HostExecutionService.class);
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final SystemConfigService configService;
    private final DeployGrantService deployGrants;

    public HostExecutionService(HostService hostService, SshExecutor ssh, CommandGuard guard,
                                AuditQueryService audit, SystemConfigService configService,
                                DeployGrantService deployGrants) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.configService = configService;
        this.deployGrants = deployGrants;
    }

    public ApiResponse<Map<String, Object>> execute(Long id, String command,
                                                    Boolean forceRequested, SysUser op) {
        if (command == null || command.isBlank() || command.length() > 2000) {
            throw new com.aiops.common.BizException(400, "命令不能为空且最长 2000 字符");
        }
        String operator = op.getUsername();
        Host h = hostService.require(id);

        // 手动执行与 AI 排查共用同一道权限：创建人本人，或团队成员（ADMIN / OPERATOR）。
        // READONLY 成员只能看，不能执行；管理员也不例外的规则保持不变。
        hostService.assertCanUse(h, op.getUsername());

        GuardDecision decision = guard.check(command, CommandAudit.SOURCE_MANUAL);
        if (!canManageHost(h, operator)) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(command, decision);
            if (takeover != null) {
                decision = takeover;
            }
        }
        boolean force = Boolean.TRUE.equals(forceRequested);

        // 硬底线：命令替换、K8S 核心组件这类 hardBlocked 命令，force 也不放行。
        // 普通写操作的 force 仅限管理员（见下）。
        if (decision.hardBlocked()) {
            audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
                false, "硬拒绝（强制执行也不允许）：" + decision.getReason(), null, null, null, 0);
            if (force) {
                log.warn("操作者 {} 试图强制执行被硬拒绝的命令，已拒绝", operator);
            }
            return ApiResponse.ok(Map.of(
                "blocked", true,
                "forceable", false,
                "reason", decision.getReason(),
                "command", command
            ));
        }

        // 变更类命令必须当前账号对这台主机有写入权限。force 的含义是「主机主人现场确认」，
        // 不是「跳过权限判定」的通道 —— 否则没权限的人勾一下就能改机器。
        if (!decision.allowed() && !deployGrants.canMakeChanges(op, id)) {
            audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
                false, "对该主机没有写入权限，已拦截", null, null, null, 0);
            return ApiResponse.ok(Map.of(
                "blocked", true,
                "forceable", false,
                "reason", "这条命令会修改系统，当前账号对这台主机只有查看权限。"
                    + "个人版请使用自己添加的主机；团队版请联系团队管理员调整角色；"
                    + "只读命令不受影响。",
                "command", command
            ));
        }

        if (!decision.allowed() && !force) {
            audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
                false, CommandAudit.REASON_NEEDS_APPROVAL_PREFIX + decision.getReason(), null, null, null, 0);
            return ApiResponse.ok(Map.of(
                "blocked", true,
                "forceable", true,
                "reason", decision.getReason(),
                "command", command
            ));
        }

        // 执行模式是用户明确选的「少执行」策略（只读规划 / 不打扰），
        // 手工通道同样受它约束 —— 否则 force 一勾就把它绕过去了，
        // 「六档模式是唯一判定入口」也就成了空话。
        PermissionMode mode = effectiveMode(op);
        PermissionMode.Disposition disp = PermissionMode.decide(
            mode, decision.getLevel(), decision.isFromUserRule(), null);
        if (disp == PermissionMode.Disposition.DENY) {
            audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
                false, "执行模式拦截（" + mode.wire() + "）：" + decision.getReason(),
                null, null, null, 0);
            return ApiResponse.ok(Map.of(
                "blocked", true,
                "forceable", false,
                "reason", "当前执行模式「" + mode.wire() + "」不允许这条命令："
                    + decision.getReason(),
                "command", command
            ));
        }

        if (!decision.allowed()) {
            // 强制执行由「添加这台主机的人」本人在页面上确认 —— 归属校验已在上方完成，
            // 硬禁止的命令在更早的分支就已返回，走不到这里。
            // 这里刻意不要求管理员：管理员账号被禁止访问运维路径（见 AuthInterceptor），
            // 要求管理员等于让这个功能永远不可达。
            log.warn("操作者 {} 在主机 {} 上确认执行了被护栏拦截的命令", operator, id);
        }

        String password = hostService.decryptPassword(h);
        if (password == null) {
            return ApiResponse.ok(Map.of(
                "blocked", false,
                "guardReason", "",
                "forced", false,
                "exitCode", -1,
                "stdout", "",
                "stderr", "",
                "durationMs", 0,
                "timedOut", false,
                "errorMessage", HostService.CREDENTIAL_BROKEN_HINT
            ));
        }
        SshExecResult r = ssh.exec(h, password, command);

        audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
            true, decision.allowed() ? null : ("用户确认执行（护栏曾拦截）：" + decision.getReason()),
            r.exitCode(), r.stdout(), r.stderr(), r.durationMs());

        return ApiResponse.ok(Map.of(
            "blocked", false,
            "guardReason", decision.getReason() == null ? "" : decision.getReason(),
            "forced", !decision.allowed(),
            "exitCode", r.exitCode() == null ? -1 : r.exitCode(),
            "stdout", r.stdout(),
            "stderr", r.stderr(),
            "durationMs", r.durationMs(),
            "timedOut", r.isTimedOut(),
            "errorMessage", nullSafe(r.errorMessage())
        ));
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (com.aiops.common.BizException e) {
            return false;
        }
    }

    private PermissionMode effectiveMode(SysUser user) {
        com.aiops.llm.LlmUserContext.Identity previous =
            com.aiops.llm.LlmUserContext.current();
        // admin 标记 = 可读全局模型配置。个人版没有管理员：库里留着 ADMIN 也不给特权
        com.aiops.llm.LlmUserContext.set(user.getId(),
            !configService.personalMode() && user.isAdmin());
        try {
            return configService.permissionMode();
        } finally {
            com.aiops.llm.LlmUserContext.restore(previous);
        }
    }

    private static String nullSafe(String s) { return s == null ? "" : s; }
}

