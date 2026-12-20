package com.aiops.ops;

import lombok.Getter;
import lombok.Setter;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.agent.TaskMode;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmUserContext;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 批量终端：人工在多台主机上执行命令。
 *
 * <p>和主机页的「执行命令」共用归属校验与审计。护栏口径分两层：
 * <ul>
 *   <li>只读命令谁都能跑；</li>
 *   <li><b>会修改系统的命令必须当前账号对目标主机有写入权限</b>（个人版是自己的资产，
 *       团队版按该资产所在团队的角色），并且仍要过危险档拦截与
 *       当前执行模式（只读规划 / 不打扰）的约束。</li>
 * </ul>
 *
 * <p>这条限制是必须的：终端用主机上保存的账号（通常是 root）登录，一条普通写命令
 * 就等于直接改机器。以前只拦危险档、普通写静默放行，等于让没有写权限的人
 * 从终端绕过了整套权限判定。
 */
@RestController
@RequestMapping("/api/ops/terminal")
public class TerminalController {

    private static final int MAX_HOSTS = 20;
    private static final int MAX_COMMAND_LENGTH = 4000;
    private static final int EXEC_TIMEOUT_SECONDS = 30;

    /** 对目标主机没有写入权限时的统一提示：说明原因，并告诉用户下一步该做什么。 */
    static final String NEED_GRANT =
        "这条命令会修改系统，当前账号对这些主机只有查看权限。"
            + "个人版请使用自己添加的主机；团队版请联系团队管理员调整为运维或管理员；"
            + "只读排查命令不受影响。";

    /** 全屏/持续运行的程序：终端是逐行执行的，这类命令会一直挂到超时。 */
    private static final Set<String> INTERACTIVE_EXES = Set.of(
        "top", "htop", "vim", "vi", "nano", "emacs", "less", "more", "man",
        "watch", "screen", "tmux", "ssh", "su", "passwd", "ftp", "sftp", "nmtui");

    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.aiops.user.IdentityPolicy identity;
    private final UserRepositories.UserRepo userRepo;
    private final AuthInterceptor auth;
    private final TaskExecutor hostExecutor;
    private final DeployGrantService deployGrants;
    private final SystemConfigService configService;

    public TerminalController(HostService hostService, SshExecutor ssh, CommandGuard guard,
                              AuditQueryService audit, UserRepositories.UserRepo userRepo,
                              AuthInterceptor auth,
                              @Qualifier("hostWorkerExecutor") TaskExecutor hostExecutor,
                              DeployGrantService deployGrants,
                              SystemConfigService configService) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.userRepo = userRepo;
        this.auth = auth;
        this.hostExecutor = hostExecutor;
        this.deployGrants = deployGrants;
        this.configService = configService;
    }

    public static class TerminalRequest {
        @Getter @Setter
        private List<Long> hostIds;
        @Getter @Setter
        private String command;
    }

    public static class TicketRequest {
        @Getter @Setter
        private Long hostId;
    }

    /** 为 WebSocket 换取一次性 ticket：URL 里不放长期 JWT。 */
    @PostMapping("/ticket")
    public ApiResponse<Map<String, Object>> ticket(@RequestBody TicketRequest req,
                                                   HttpServletRequest http) {
        SysUser user = operatorUser(http);
        if (req == null || req.getHostId() == null) {
            throw new BizException(400, "请选择一台主机");
        }
        Host host = hostService.require(req.getHostId());
        hostService.assertCanUse(host, user.getUsername());
        // 受控终端能执行变更命令：入口按「主机归属 + 所属团队角色」判定，每条命令仍需复核护栏。
        if (!deployGrants.canMakeChanges(user, host.getId())) {
            throw new BizException(403,
                "受控终端可以执行服务器变更，当前账号对这台主机只有查看权限。"
                    + "个人版请使用自己的主机；团队版请联系团队管理员提升为运维或管理员；"
                    + "只读排查请用批量终端。");
        }
        // 准入模式与逐命令复核保持一致，包含个人配置及管理员设置的上限。
        PermissionMode mode = effectiveMode(user);
        if (PermissionMode.decide(mode, GuardDecision.Level.NORMAL_WRITE, false, TaskMode.DEPLOY)
            == PermissionMode.Disposition.DENY) {
            throw new BizException(403,
                "当前执行模式「" + mode.wire() + "」不允许变更操作，交互终端不可用。"
                    + "请先在设置里调整执行模式。");
        }
        // 轻堡垒机：允许使用终端的时段（默认全天，管理员开启后才生效）。
        if (configService.fortressSessionLimits()) {
            int[] hours = configService.fortressAllowedHours();
            int hour = java.time.LocalTime.now().getHour();
            if (hour < hours[0] || hour >= hours[1]) {
                throw new BizException(403,
                    "当前时段不允许使用交互终端（允许 " + hours[0] + "–" + hours[1]
                        + " 点）。这是管理员开启的轻堡垒机会话时段限制。");
            }
        }
        var login = (AuthInterceptor.LoginSession) http.getAttribute(AuthInterceptor.ATTR_LOGIN_SESSION);
        String ticket = auth.issue(user.getUsername(), host.getId(), System.currentTimeMillis(),
            AuthInterceptor.TicketPurpose.SSH_TERMINAL, login);
        boolean allowInteractive = canManageHost(host, user.getUsername());
        return ApiResponse.ok(Map.of(
            "ticket", ticket,
            "expiresIn", AuthInterceptor.TTL_MS / 1000,
            "allowInteractive", allowInteractive,
            "mode", allowInteractive ? "interactive" : "guarded"));
    }

    @PostMapping("/exec")
    public ApiResponse<Map<String, Object>> exec(@RequestBody TerminalRequest req,
                                                HttpServletRequest http) {
        SysUser user = operatorUser(http);
        String operator = user.getUsername();

        String command = req == null || req.getCommand() == null ? "" : req.getCommand().trim();
        if (command.isEmpty()) {
            throw new BizException(400, "请输入要执行的命令");
        }
        if (command.length() > MAX_COMMAND_LENGTH) {
            throw new BizException(400, "命令过长，上限 4000 字符");
        }
        if (req.getHostIds() == null || req.getHostIds().isEmpty()) {
            throw new BizException(400, "请至少选择一台主机");
        }
        Set<Long> ids = new LinkedHashSet<>(req.getHostIds());
        if (ids.size() > MAX_HOSTS) {
            throw new BizException(400, "一次最多连接 20 台主机");
        }

        List<Host> hosts = new ArrayList<>();
        Map<Long, String> passwords = new LinkedHashMap<>();
        for (Long id : ids) {
            Host h = hostService.require(id);
            hostService.assertCanUse(h, operator);
            hosts.add(h);
            try {
                passwords.put(h.getId(), hostService.decryptPassword(h));
            } catch (RuntimeException e) {
                passwords.put(h.getId(), null);
            }
        }

        boolean granted = deployGrants.canMakeChanges(user,
            hosts.stream().map(Host::getId).toList());

        GuardDecision d = judge(command, granted);
        boolean restrictedToOperator = hosts.stream().anyMatch(h -> !canManageHost(h, operator));
        if (restrictedToOperator) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(command, d);
            if (takeover != null) {
                d = takeover;
            }
        }
        if (d.hardBlocked() || d.getLevel() == GuardDecision.Level.DANGEROUS) {
            return blocked(hosts, operator, command, d.getReason());
        }

        // 变更类命令必须对该主机有写入权限：终端用主机上保存的账号（通常是 root）登录，
        // 一条普通写命令就等于直接改机器。没有写权限就只允许只读排查。
        if (d.getLevel() != GuardDecision.Level.READ_ONLY && !granted) {
            return blocked(hosts, operator, command, NEED_GRANT);
        }

        // 「只读规划 / 不打扰」是用户明确选的「少执行」策略，手工通道同样受它约束。
        PermissionMode mode = effectiveMode(user);
        PermissionMode.Disposition disp = PermissionMode.decide(
            mode, d.getLevel(), d.isFromUserRule(), TaskMode.DEPLOY);
        if (disp == PermissionMode.Disposition.DENY) {
            return blocked(hosts, operator, command,
                "当前执行模式「" + mode.wire() + "」不允许这条命令："
                    + (d.getReason() == null ? "非只读命令" : d.getReason()));
        }

        String interactiveReason = interactiveProgramReason(command);
        if (interactiveReason != null) {
            return blocked(hosts, operator, command, interactiveReason);
        }

        List<Map<String, Object>> results = Collections.synchronizedList(new ArrayList<>());
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Host host : hosts) {
            String password = passwords.get(host.getId());
            futures.add(CompletableFuture.runAsync(
                () -> results.add(runOnHost(host, password, command, operator)), hostExecutor));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        results.sort(Comparator.comparingLong(m -> ((Number) m.get("hostId")).longValue()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blocked", false);
        out.put("reason", null);
        out.put("results", results);
        return ApiResponse.ok(out);
    }

    /**
     * 判定口径：没部署授权只能只读（排查口径），有授权按部署模式判。
     *
     * <p>以前有授权也强行回退排查口径，结果是「批了权限却连 docker stop 都拦」。
     * 现在授权就是授权：硬底线照样由 {@code DeployPolicy} 拒绝，危险档在调用方直接拦下
     * （这个通道没有弹窗，见 {@code exec}）。
     */
    private GuardDecision judge(String command, boolean granted) {
        GuardDecision base = guard.check(command, CommandAudit.SOURCE_MANUAL);
        if (!granted) {
            return base;
        }
        GuardDecision deploy = guard.check(command, CommandAudit.SOURCE_MANUAL, TaskMode.DEPLOY);
        return deploy == null ? base : deploy;
    }

    /** 拦截：写审计（每台主机一条）并返回统一的 blocked 结果。 */
    private ApiResponse<Map<String, Object>> blocked(List<Host> hosts, String operator,
                                                     String command, String reason) {
        String why = reason == null || reason.isBlank() ? "被命令护栏拦截" : reason;
        for (Host h : hosts) {
            audit.recordForHost(h, operator, command, CommandAudit.SOURCE_MANUAL,
                false, why, null, null, null, 0);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blocked", true);
        out.put("reason", why);
        out.put("results", List.of());
        return ApiResponse.ok(out);
    }

    private Map<String, Object> runOnHost(Host host, String password, String command,
                                          String operator) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hostId", host.getId());
        m.put("hostName", host.getName());

        if (password == null) {
            m.put("ok", false);
            m.put("exitCode", null);
            m.put("stdout", "");
            m.put("stderr", "");
            m.put("durationMs", 0);
            m.put("errorMessage", "凭据解密失败，无法连接");
            audit.recordForHost(host, operator, command, CommandAudit.SOURCE_MANUAL,
                false, "凭据解密失败", null, null, null, 0);
            return m;
        }

        SshExecResult r = ssh.exec(host, password, command, EXEC_TIMEOUT_SECONDS);
        boolean ok = r.errorMessage() == null && !r.isTimedOut()
            && r.exitCode() != null && r.exitCode() == 0;

        m.put("ok", ok);
        m.put("exitCode", r.exitCode());
        m.put("stdout", r.stdout());
        m.put("stderr", r.stderr());
        m.put("durationMs", r.durationMs());
        m.put("errorMessage", r.errorMessage());

        audit.recordForHost(host, operator, command, CommandAudit.SOURCE_MANUAL, true,
            null, r.exitCode(), r.stdout(), r.stderr(), r.durationMs());
        return m;
    }

    static String interactiveProgramReason(String command) {
        String[] parts = command.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return null;
        }
        String exe = parts[0].toLowerCase();
        int slash = exe.lastIndexOf('/');
        if (slash >= 0) {
            exe = exe.substring(slash + 1);
        }

        if ("top".equals(exe)) {
            for (String p : parts) {
                if ("-b".equals(p) || "--batch".equals(p)) {
                    return null;
                }
            }
            return "top 是全屏交互程序，终端里请用 `top -b -n 1` 取一次快照";
        }
        if (INTERACTIVE_EXES.contains(exe)) {
            return exe + " 是交互式程序，批量终端不支持；请改用非交互参数";
        }
        if ("tail".equals(exe)) {
            for (String p : parts) {
                if ("-f".equals(p) || "-F".equals(p) || "--follow".equals(p)
                    || (p.startsWith("-") && !p.startsWith("--") && p.contains("f"))) {
                    return "tail -f 会持续占用终端，请改用 `tail -n 50 文件`";
                }
            }
        }
        if ("journalctl".equals(exe)) {
            for (String p : parts) {
                if ("-f".equals(p) || "--follow".equals(p)) {
                    return "journalctl -f 会持续占用终端，请去掉 -f 或加 -n 行数";
                }
            }
        }
        if ("ping".equals(exe)) {
            for (String p : parts) {
                if ("-c".equals(p)) {
                    return null;
                }
            }
            return "ping 不带 -c 会一直运行，请用 `ping -c 4 目标`";
        }
        return null;
    }

    /**
     * 取「用户个人模式 + 管理员天花板」。
     *
     * <p>{@code SystemConfigService.permissionMode()} 依赖 {@link LlmUserContext} 才能找到
     * 个人配置与账号上限；不建立上下文时它只会回退到全局默认，管理员设的
     * {@code maxPermissionMode} 天花板就形同虚设。
     */
    private PermissionMode effectiveMode(SysUser user) {
        Long previous = LlmUserContext.get();
        LlmUserContext.set(user.getId(), identity != null && identity.isPlatformAdmin(user));
        try {
            return configService.permissionMode();
        } finally {
            LlmUserContext.restore(previous);
        }
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    private SysUser operatorUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
