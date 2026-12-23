package com.aiops.ops.terminal;

import com.aiops.agent.TaskMode;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.TokenRevocationService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.ssh.SshExecutor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 受控命令终端：服务端编辑命令并逐条校验，以独立 SSH exec 通道执行。 */
@Component
public class TerminalWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(TerminalWebSocketHandler.class);
    private static final long IDLE_MS = 30L * 60 * 1000;
    private static final int MAX_LINE = 2000;

    private final HostService hostService;
    private final SshExecutor ssh;
    private final AuditQueryService audit;
    private final CommandGuard guard;
    private final com.aiops.deploy.DeployGrantService deployGrants;
    private final SystemConfigService config;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.aiops.user.IdentityPolicy identity;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    private final TerminalAiService ai;
    private final TerminalBlocklistService blocklist;
    private TerminalRecordingService recording;
    @org.springframework.beans.factory.annotation.Autowired
    private TokenRevocationService revocations;
    @org.springframework.beans.factory.annotation.Value("${aiops.cluster.multi-instance-enabled:false}")
    private boolean multiInstance;
    @org.springframework.beans.factory.annotation.Autowired
    public void setRecording(TerminalRecordingService recording) { this.recording = recording; }
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, ShellSession> sessions = new ConcurrentHashMap<>();

    @org.springframework.context.event.EventListener
    public void onModeChanged(com.aiops.config.PlatformAccountService.ModeChanged event) {
        sessions.values().forEach(s -> closeSession(s, "平台运行模式已切换，请重新连接"));
    }
    /** AI 生成命令要等模型十几秒，不能占住 WebSocket 的收包线程。 */
    private final java.util.concurrent.ExecutorService aiPool =
        Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "terminal-ai");
            t.setDaemon(true);
            return t;
        });
    private final ScheduledExecutorService sweeper =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "terminal-idle-sweeper");
            t.setDaemon(true);
            return t;
        });
    private final ScheduledThreadPoolExecutor durationTimer = new ScheduledThreadPoolExecutor(1,
        Thread.ofPlatform().daemon().name("terminal-duration").factory());

    public TerminalWebSocketHandler(HostService hostService, SshExecutor ssh,
                                    AuditQueryService audit, CommandGuard guard,
                                    com.aiops.deploy.DeployGrantService deployGrants,
                                    SystemConfigService config,
                                    com.aiops.repo.UserRepositories.UserRepo userRepo,
                                    TerminalAiService ai, TerminalBlocklistService blocklist) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.audit = audit;
        this.guard = guard;
        this.deployGrants = deployGrants;
        this.config = config;
        this.userRepo = userRepo;
        this.ai = ai;
        this.blocklist = blocklist;
        durationTimer.setRemoveOnCancelPolicy(true);
    }

    /** 单个终端会话。包级可见：供单元测试直接驱动输入处理。 */
    static final class ShellSession {
        final Long hostId;
        final Long userId;
        final String username;
        final String hostName;
        final String clientIp;
        final long openedAt;
        final long openedNanos = System.nanoTime();
        final WebSocketSession ws;
        final AuthInterceptor.LoginSession login;
        String pendingCommand;
        boolean escapeSequence;
        boolean escapeStarted;
        boolean previousCarriageReturn;
        boolean inputOverflow;
        final StringBuilder lineBuffer = new StringBuilder();
        volatile int cols;
        volatile int rows;
        volatile long lastActive = System.currentTimeMillis();
        volatile boolean closed;
        final Object durationLock = new Object();
        ScheduledFuture<?> durationTask;
        final Object recordingLock = new Object();
        TerminalRecordingService.Recorder recorder;
        volatile String recordingState = "off";
        final SshExecutor.ExecCancellation execution = new SshExecutor.ExecCancellation();
        final java.util.concurrent.ThreadPoolExecutor commands = new java.util.concurrent.ThreadPoolExecutor(
                0, 1, 20, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(256),
                Thread.ofVirtual().name("terminal-input-",0).factory());
        final java.util.concurrent.atomic.AtomicLong inputGeneration = new java.util.concurrent.atomic.AtomicLong();
        long workerGeneration;
        volatile SshExecutor.ExecCancellation running;

        Long teamIdAtOpen;
        Long pendingTeamId;

        /** guarded = 逐条 exec + 护栏；interactive = 真 PTY，命令边界不可见。 */
        final String mode;
        /** 请求交互模式但因团队成员角色被服务端降级为受控模式。 */
        final boolean modeDowngraded;
        /** 仅 interactive 模式有值；关会话时必须一起关掉。 */
        volatile SshExecutor.Shell shell;
        /** 交互模式下按键透传的权限复检节流。 */
        volatile long lastAccessCheck;
        /** AI 生成期间吞掉回车，避免同一次请求排队生成多条命令。 */
        volatile boolean aiBusy;
        /** 最近跑过的命令，给 AI 生成时当上下文。 */
        final java.util.List<String> recentCommands = new java.util.ArrayList<>();

        ShellSession(Long hostId, Long userId, String username, WebSocketSession ws) {
            this(hostId, userId, username, ws, null, null, 80, 24);
        }

        ShellSession(Long hostId, Long userId, String username, WebSocketSession ws,
                     String hostName, String clientIp, int cols, int rows) {
            this(hostId, userId, username, ws, hostName, clientIp, cols, rows, "guarded", false);
        }

        ShellSession(Long hostId, Long userId, String username, WebSocketSession ws,
                     String hostName, String clientIp, int cols, int rows, String mode) {
            this(hostId, userId, username, ws, hostName, clientIp, cols, rows, mode, false);
        }

        ShellSession(Long hostId, Long userId, String username, WebSocketSession ws,
                     String hostName, String clientIp, int cols, int rows, String mode,
                     boolean modeDowngraded) {
            this.hostId = hostId; this.userId = userId; this.username = username;
            this.ws = ws; this.hostName = hostName; this.clientIp = clientIp;
            this.login = (AuthInterceptor.LoginSession) ws.getAttributes().get(AuthInterceptor.ATTR_LOGIN_SESSION);
            this.cols = cols; this.rows = rows; this.mode = mode;
            this.modeDowngraded = modeDowngraded;
            this.openedAt = System.currentTimeMillis();
        }
    }

    @PostConstruct
    void startSweeper() {
        sweeper.scheduleAtFixedRate(this::sweepIdle, 60, 60, TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        sweeper.shutdownNow();
        durationTimer.shutdownNow();
        aiPool.shutdownNow();
        sessions.values().forEach(s -> closeSession(s, "服务停止"));
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession ws) {
        Long hostId = (Long) ws.getAttributes().get("hostId");
        Long userId = (Long) ws.getAttributes().get("userId");
        String username = (String) ws.getAttributes().get("username");
        String clientIp = (String) ws.getAttributes().get("clientIp");
        String mode = (String) ws.getAttributes().getOrDefault("mode", "guarded");
        boolean modeDowngraded = Boolean.TRUE.equals(ws.getAttributes().get("modeDowngraded"));
        int cols = TerminalHandshakeInterceptor.dimension((Integer) ws.getAttributes().getOrDefault("cols", 80));
        int rows = TerminalHandshakeInterceptor.dimension((Integer) ws.getAttributes().getOrDefault("rows", 24));
        try {
            Host host = hostService.require(hostId);
            ShellSession s = new ShellSession(hostId, userId, username, ws,
                host.getName(), clientIp, cols, rows, mode, modeDowngraded);
            s.teamIdAtOpen = host.getTeamId();
            sessions.put(ws.getId(), s);
            requireAccess(s);
            if (s.closed) return;
            scheduleDuration(s);

            if ("interactive".equals(mode)) {
                startInteractive(s, host);
                return;
            }

            audit.recordForHost(host, username, "[终端] 打开会话", CommandAudit.SOURCE_MANUAL,
                true, null, null, null, null, 0);
            startRecording(s);
            if (s.closed) return;
            send(s, Map.of("type", "ready", "hostName", host.getName(), "mode", "guarded",
                "downgraded", modeDowngraded, "recording", s.recordingState));
            output(s, modeDowngraded
                ? "受控命令终端（团队共享主机普通成员仅限受控模式）：每条命令经安全护栏与审计校验，禁止改密与主机接管；切换目录请使用 cd … && …。\r\n$ "
                : "受控命令终端：每条命令独立执行；切换目录请使用 cd … && …。\r\n$ ");
        } catch (Exception e) {
            ShellSession failed = sessions.get(ws.getId());
            sendRaw(ws, Map.of("type", "error", "message", "连接失败：" + e.getMessage()));
            if (failed != null) closeSession(failed, "连接初始化失败");
            else closeQuietly(ws);
        }
    }

    /**
     * 交互模式：把整条 SSH 会话交给远端 shell。
     *
     * <p>与受控模式的核心差别必须写清楚：这里拿不到命令边界，逐条护栏与逐条审计
     * 都不成立，只在打开/关闭时各记一条审计。
     */
    private void startInteractive(ShellSession s, Host host) throws Exception {
        String password = hostService.decryptPassword(host);
        if (password == null) {
            throw new IllegalStateException("这台主机没有可用的登录口令");
        }
        startRecording(s);
        if (s.closed || stopIfRecordingLost(s)) return;
        SshExecutor.Shell shell = ssh.openShell(host, password, s.cols, s.rows);
        s.shell = shell;
        if (s.closed) { shell.close(); s.shell = null; return; }
        audit.recordForHost(host, s.username, "[终端] 打开交互式终端（不做逐条拦截）",
            CommandAudit.SOURCE_MANUAL, true, null, null, null, null, 0);
        if (s.closed) return;
        send(s, Map.of("type", "ready", "hostName", host.getName(), "mode", "interactive", "recording", s.recordingState));

        Thread pump = new Thread(() -> pumpOutput(s, shell), "terminal-pump-" + s.ws.getId());
        pump.setDaemon(true);
        pump.start();
    }

    /** 把远端 shell 的输出原样推给浏览器；ANSI 转义序列不能动。 */
    private void pumpOutput(ShellSession s, SshExecutor.Shell shell) {
        byte[] buf = new byte[8192];
        try {
            java.io.InputStream in = shell.in();
            int n;
            while (!s.closed && (n = in.read(buf)) > 0) {
                String text = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                s.lastActive = System.currentTimeMillis();
                output(s, text);
            }
        } catch (Exception e) {
            if (!s.closed) {
                send(s, Map.of("type", "error", "message", "远端 shell 已断开：" + e.getMessage()));
            }
        } finally {
            if (!s.closed) {
                closeSession(s, "远端 shell 结束");
            }
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession ws, TextMessage message) {
        ShellSession s = sessions.get(ws.getId());
        if (s == null) {
            sendRaw(ws, Map.of("type", "error",
                "message", "终端会话尚未就绪，请稍后重试"));
            return;
        }
        try {
            JsonNode node = json.readTree(message.getPayload());
            String type = node.path("type").asText();
            if ("input".equals(type)) {
                if (s.shell != null) {
                    handleRawInput(s, node.path("data").asText(""), node.path("line").asText(""));
                } else {
                    String input = node.path("data").asText("");
                    if (input.indexOf(3) >= 0) {
                        interruptInput(s);
                        input = input.substring(input.lastIndexOf(3));
                    }
                    enqueue(s, input, false);
                }
            } else if ("force".equals(type)) {
                enqueue(s,node.path("command").asText(""),true);
            } else if ("cancel".equals(type)) {
                handleCancel(s, node.path("command").asText(""));
            } else if ("resize".equals(type)) {
                int cols = TerminalHandshakeInterceptor.dimension(node.path("cols").asInt(80));
                int rows = TerminalHandshakeInterceptor.dimension(node.path("rows").asInt(24));
                s.cols = cols;
                s.rows = rows;
                synchronized (s.recordingLock) {
                    if (s.recorder != null) {
                        s.recorder.resize(cols, rows);
                        notifyRecordingState(s);
                    }
                }
                if (stopIfRecordingLost(s)) return;
                if (s.shell != null) {
                    s.shell.resize(cols, rows);
                }

            } else if ("close".equals(type)) {
                closeSession(s, "用户关闭");
            }
        } catch (Exception e) {
            log.warn("终端输入处理失败：{}", e.getMessage());
            sendRaw(ws, Map.of("type", "error",
                "message", "输入处理失败：" + e.getMessage()));
        }
    }

    /** 编辑状态只在服务端；控制键、补全和远端历史均不会进入 SSH 输入。 */
    private static void interruptInput(ShellSession session) {
        session.inputGeneration.incrementAndGet();
        session.commands.getQueue().clear();
        var active = session.running;
        if (active != null) active.cancel();
    }

    private void enqueue(ShellSession session, String input, boolean force) {
        long generation = session.inputGeneration.get();
        try {
            session.commands.execute(() -> {
                if (session.closed || generation != session.inputGeneration.get()) return;
                try {
                    session.workerGeneration = generation;
                    if (force) handleForce(session,input);
                    else handleInput(session,input);
                } catch (IOException | RuntimeException error) {
                    if (!session.closed) send(session,Map.of("type","error","message","输入处理失败，请重新核对终端状态"));
                }
            });
        } catch (RejectedExecutionException full) {
            closeSession(session,"输入积压，已停止本次会话");
        }
    }

    void handleInput(ShellSession s, String data) throws IOException {
        synchronized (s) {
            if (!checkAccess(s)) return;
            long generation = s.inputGeneration.get();
            for (int i = 0; i < data.length() && !s.closed && s.inputGeneration.get()==generation; i++) {
                char c = data.charAt(i);
                if (s.escapeStarted) {
                    s.escapeStarted = false;
                    s.escapeSequence = c == '[' || c == 'O';
                    continue;
                }
                if (s.escapeSequence) {
                    if (c >= '@' && c <= '~') s.escapeSequence = false;
                    continue;
                }
                if (c == '\u001b') { s.escapeStarted = true; continue; }
                if (c == '\n' && s.previousCarriageReturn) { s.previousCarriageReturn = false; continue; }
                s.previousCarriageReturn = c == '\r';
                if (c == '\r' || c == '\n') {
                    String command = s.lineBuffer.toString().trim(); s.lineBuffer.setLength(0);
                    output(s, "\r\n");
                    if (s.inputOverflow) {
                        s.inputOverflow = false;
                        output(s, "命令超过长度限制，请缩短后重新输入。\r\n");
                    } else if (!command.isEmpty()) submit(s, command, false);
                    if (!s.closed) output(s, "$ ");
                } else if (c == '\u0003' || c == '\u0015') {
                    s.lineBuffer.setLength(0); s.inputOverflow = false; output(s, "^C\r\n$ ");
                } else if (c == '\b' || c == '\u007f') {
                    if (!s.lineBuffer.isEmpty()) {
                        int end = s.lineBuffer.length();
                        s.lineBuffer.delete(s.lineBuffer.offsetByCodePoints(end, -1), end);
                        output(s, "\b \b");
                    }
                } else if (c >= 32 && c != '\u009b') {
                    if (s.lineBuffer.length() < MAX_LINE) {
                        // Typed characters may contain credentials; show them live but do not record them.
                        s.lineBuffer.append(c); send(s, Map.of("type", "output", "data", String.valueOf(c)));
                    } else { s.inputOverflow = true; }
                }
            }
            s.lastActive = System.currentTimeMillis();
        }
    }

    /**
     * 交互模式：把按键原样透传给远端 shell（控制键、方向键、Tab 补全都交给远端
     * readline 处理），平台不解释、不缓存、不回显。
     *
     * <p>权限复检按 5 秒节流：每次按键都查一遍库会让打字明显卡顿，而权限变化
     * 5 秒内生效已经完全够用，何况空闲扫描线程每 60 秒还会兜底一次。
     */
    void handleRawInput(ShellSession s, String data) throws IOException {
        handleRawInput(s, data, "");
    }

    void handleRawInput(ShellSession s, String data, String line) throws IOException {
        SshExecutor.Shell shell = s.shell;
        if (s.closed || shell == null || data == null || data.isEmpty() || stopIfRecordingLost(s)) {
            return;
        }
        synchronized (s) {
            long now = System.currentTimeMillis();
            if (now - s.lastAccessCheck > 5_000) {
                s.lastAccessCheck = now;
                if (!checkAccess(s)) return;
            }
            if (isEnter(data)) {
                if (s.aiBusy) {
                    // 生成中再按回车没有意义，吞掉，等 AI 结果回来
                    return;
                }
                String current = TerminalAiService.normalizeLine(line,
                    ai == null ? TerminalAiService.DEFAULT_PREFIX : ai.load().prefix());
                if (ai != null && aiTurn(s, current)) {
                    return;
                }
                rememberCommand(s, current);
            }
            java.io.OutputStream out = shell.out();
            out.write(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
            s.lastActive = now;
        }
    }

    /** 「@ai 说人话 + 回车」：不发回车给远端，改成让模型生成命令，再把命令回填到命令行。 */
    private boolean aiTurn(ShellSession s, String line) {
        TerminalAiService.Settings st = ai.load();
        if (!st.enabled() || !TerminalAiService.matchesPrefix(line, st.prefix())) {
            return false;
        }
        String prompt = TerminalAiService.promptOf(line, st.prefix());
        if (prompt.isEmpty()) {
            clearAiLine(s);
            return true;
        }
        s.aiBusy = true;
        send(s, Map.of("type", "ai_notice", "level", "info", "message", "AI 正在生成命令…"));
        aiPool.submit(() -> runAiGenerate(s, prompt, st));
        return true;
    }

    private void runAiGenerate(ShellSession s, String prompt, TerminalAiService.Settings st) {
        long start = System.currentTimeMillis();
        try {
            boolean admin = identity != null && userRepo.findById(s.userId).map(identity::isPlatformAdmin).orElse(false);
            java.util.List<String> recent;
            synchronized (s) {
                recent = new java.util.ArrayList<>(s.recentCommands);
            }
            String command = ai.generate(s.userId, admin, prompt, "/bin/bash", recent);
            String elapsed = String.format(java.util.Locale.ROOT, "%.1f",
                (System.currentTimeMillis() - start) / 1000.0);
            if (command.isEmpty()) {
                clearAiLine(s);
                sendAiNotice(s, "error", "AI 没有生成可用命令，换个说法再试");
                return;
            }
            if (TerminalAiService.isRiskCommand(command, st.riskCommands())) {
                clearAiLine(s);
                sendAiNotice(s, "error", "AI 已拦截：生成结果命中风险命令清单，" + command);
                return;
            }
            writeShellInput(s, "\u0015" + command);
            sendAiNotice(s, "success", "AI 已生成命令（" + elapsed + " 秒），确认后按回车执行");
        } catch (Exception e) {
            log.warn("终端 AI 生成失败：{}", e.getMessage());
            clearAiLine(s);
            String msg = e instanceof com.aiops.llm.LlmClient.LlmException le
                ? le.friendlyMessage()
                : e.getMessage();
            sendAiNotice(s, "error", "AI 生成失败：" + msg);
        } finally {
            s.aiBusy = false;
        }
    }

    /** 清掉用户敲的「@ai …」那行，远端 readline 用 Ctrl+U 处理。 */
    private void clearAiLine(ShellSession s) {
        writeShellInput(s, "\u0015");
    }

    private void writeShellInput(ShellSession s, String text) {
        SshExecutor.Shell shell = s.shell;
        if (shell == null || s.closed) {
            return;
        }
        try {
            synchronized (s) {
                java.io.OutputStream out = shell.out();
                out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException e) {
            log.debug("终端 AI 回填失败：{}", e.getMessage());
        }
    }

    private void sendAiNotice(ShellSession s, String level, String message) {
        send(s, Map.of("type", "ai_notice", "level", level, "message", message));
    }

    private void rememberCommand(ShellSession s, String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        s.recentCommands.add(0, line.trim());
        while (s.recentCommands.size() > 8) {
            s.recentCommands.remove(s.recentCommands.size() - 1);
        }
    }

    private static boolean isEnter(String data) {
        return "\r".equals(data) || "\n".equals(data) || "\r\n".equals(data);
    }

    void handleForce(ShellSession s, String command) throws IOException {
        synchronized (s) {
            String cmd = command == null ? "" : command.trim();
            if (!cmd.equals(s.pendingCommand)) {
                send(s, Map.of("type", "blocked", "command", cmd, "reason", "确认已失效，请重新输入命令"));
                return;
            }
            s.pendingCommand = null;
            submit(s, cmd, true);
        }
    }

    private void submit(ShellSession s, String cmd, boolean confirmed) {
        if (!checkAccess(s)) return;
        Host host = hostService.require(s.hostId);
        hostService.assertCanUse(host, s.username);
        if (blocklist.blocks(cmd)) {
            String reason = "命中受控命令拦截规则";
            audit.recordForHost(host, s.username, cmd, CommandAudit.SOURCE_MANUAL, false,
                reason, null, null, null, 0);
            send(s, Map.of("type", "blocked", "command", cmd, "reason", reason));
            return;
        }
        GuardDecision d = guard.check(cmd, CommandAudit.SOURCE_MANUAL, TaskMode.DEPLOY);
        if (!canManageHost(host, s.username)) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(cmd, d);
            if (takeover != null) {
                d = takeover;
            }
        }
        GuardDecision denied = terminalPolicyDenial(s, d);
        if (denied != null) d = denied;
        if (cmd.length() > MAX_LINE || d.hardBlocked()) {
            audit.recordForHost(host, s.username, cmd, CommandAudit.SOURCE_MANUAL, false,
                d.getReason(), null, null, null, 0);
            send(s, Map.of("type", "blocked", "command", cmd, "reason", String.valueOf(d.getReason())));
            return;
        }
        if (d.getLevel() == GuardDecision.Level.DANGEROUS && !confirmed) {
            s.pendingCommand = cmd;
            s.pendingTeamId = host.getTeamId();
            audit.recordForHost(host, s.username, cmd, CommandAudit.SOURCE_MANUAL, false,
                "危险命令待确认：" + d.getReason(), null, null, null, 0);
            send(s, Map.of("type", "confirm", "command", cmd, "reason", String.valueOf(d.getReason())));
            return;
        }
        var execution = new SshExecutor.ExecCancellation();
        s.running = execution;
        SshExecutor.SshExecResult result;
        try {
            if (s.closed || s.execution.isCancelled() || s.workerGeneration != s.inputGeneration.get()) return;
            result = ssh.exec(host, hostService.decryptPassword(host), cmd, 60, execution);
        } finally { s.running = null; }
        audit.recordForHost(host, s.username, cmd, CommandAudit.SOURCE_MANUAL, true,
            execution.isCancelled() ? "终端执行已取消，请核对主机实际状态"
                : confirmed ? "用户确认执行" : null,
            result.exitCode(), result.stdout(), result.stderr(), result.durationMs());
        if (s.execution.isCancelled() || execution.isCancelled()) return;
        if (result.stdout() != null) output(s, result.stdout().replace("\n", "\r\n"));
        if (result.stderr() != null) output(s, result.stderr().replace("\n", "\r\n"));
        if (result.errorMessage() != null) output(s, result.errorMessage() + "\r\n");
        output(s, "\r\n");
    }

    private void requireAccess(ShellSession s) {
        if (loginEnded(s.login)) throw new IllegalStateException("登录状态已失效");
        var user = userRepo.findById(s.userId).orElseThrow(() -> new IllegalStateException("账号已失效"));
        if (!Integer.valueOf(1).equals(user.getStatus())
                || !s.username.equals(user.getUsername())) throw new IllegalStateException("账号已失效");
        int pwdVersion = user.getPwdVersion() == null ? 0 : user.getPwdVersion();
        if (s.login != null && s.login.pwdVersion() != pwdVersion) throw new IllegalStateException("登录状态已失效");
        // 每次动作都重读库里的账号状态与团队角色：被移出团队/降级/停用后立即失效
        if (!deployGrants.canMakeChanges(user, s.hostId)) {
            throw new IllegalStateException("账号对这台主机已无写入权限（角色变更或已被移出团队）");
        }
        Host currentHost = hostService.require(s.hostId);
        hostService.assertCanUse(currentHost, s.username);
        if ("interactive".equals(s.mode)) {
            hostService.assertCanManageHost(currentHost, s.username);
        }
        if (config.fortressSessionLimits()) {
            int[] hours = config.fortressAllowedHours(); int hour = java.time.LocalTime.now().getHour();
            if (hour < hours[0] || hour >= hours[1]) throw new IllegalStateException("当前时段不允许使用终端");
        }
    }

    private boolean loginEnded(AuthInterceptor.LoginSession login) {
        return login != null && (login.expiresAt() <= java.time.Instant.now().getEpochSecond()
            || (revocations != null && revocations.isRevokedFingerprint(login.fingerprint())));
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
    void sweepRevokedSessions() {
        if (!multiInstance) return;
        sessions.values().forEach(session -> {
            try {
                if (loginEnded(session.login)) closeSession(session, "账号已退出登录");
            } catch (RuntimeException e) {
                log.warn("复核终端登录状态失败：{}", e.getClass().getSimpleName());
            }
        });
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (com.aiops.common.BizException e) {
            return false;
        }
    }

    private boolean checkAccess(ShellSession s) {
        if (s.closed || s.execution.isCancelled()) return false;
        try { requireAccess(s); return true; }
        catch (RuntimeException e) { closeSession(s, "终端访问权限已失效"); return false; }
    }

    private void startRecording(ShellSession s) {
        if (recording == null) {
            if (config != null && config.fortressRecording()) s.recordingState = "failed";
            return;
        }
        TerminalRecordingService.Recorder recorder;
        try {
            recorder = recording.start(s.ws.getId(), s.username, s.hostId, s.hostName,
                s.clientIp, s.cols, s.rows);
        } catch (RuntimeException e) {
            log.warn("启动终端录像失败：{}", e.getMessage());
            s.recordingState = "failed";
            return;
        }
        synchronized (s.recordingLock) {
            if (s.closed) recorder.close(TerminalRecording.STATUS_COMPLETED, null, "连接已关闭");
            else {
                s.recorder = recorder;
                s.recordingState = recorder.state();
            }
        }
    }

    private boolean stopIfRecordingLost(ShellSession s) {
        if (!"interactive".equals(s.mode)) return false;
        String state = s.recordingState;
        if (!"failed".equals(state) && !"truncated".equals(state)) return false;
        closeSession(s, "failed".equals(state) ? "录像写入失败，已停止交互终端" : "录像已达容量上限，已停止交互终端");
        return true;
    }

    private void notifyRecordingState(ShellSession s) {
        String state = s.recorder.state();
        if (!state.equals(s.recordingState)) {
            s.recordingState = state;
            send(s, Map.of("type", "recording", "state", state));
        }
    }

    private void output(ShellSession s, String text) {
        synchronized (s.recordingLock) {
            if (s.recorder != null) {
                s.recorder.output(text);
                notifyRecordingState(s);
            }
        }
        if (!stopIfRecordingLost(s)) send(s, Map.of("type", "output", "data", text));
    }

    /** 用户在终端里取消了危险命令：留一条「操作者拒绝」的审计。 */
    void handleCancel(ShellSession s, String command) {
        s.pendingCommand = null;
        String cmd = command == null ? "" : command.trim();
        if (cmd.isEmpty()) {
            return;
        }
        audit.recordWithTeam(s.hostId, s.pendingTeamId, s.username, cmd, CommandAudit.SOURCE_MANUAL,
            false, "用户在终端内取消了被护栏拦截的命令", null, null, null, 0);
        s.pendingTeamId = null;
    }

    private GuardDecision terminalPolicyDenial(ShellSession s, GuardDecision d) {
        if (d.hardBlocked() || d.getLevel() == GuardDecision.Level.READ_ONLY) return null;
        var previous = com.aiops.llm.LlmUserContext.current();
        com.aiops.config.PermissionMode mode;
        com.aiops.llm.LlmUserContext.set(s.userId, identity != null && userRepo.findById(s.userId).map(identity::isPlatformAdmin).orElse(false));
        try { mode = config.permissionMode(); }
        finally { com.aiops.llm.LlmUserContext.restore(previous); }
        if (mode == com.aiops.config.PermissionMode.PLAN) {
            return GuardDecision.hardBlock(
                "当前审批模式为「只读规划」，终端不允许执行修改操作。要执行请先切换到更宽松的模式。");
        }
        if (mode == com.aiops.config.PermissionMode.DONT_ASK) {
            boolean preapproved = d.isFromUserRule()
                && d.getLevel() == GuardDecision.Level.NORMAL_WRITE;
            if (!preapproved) {
                return GuardDecision.hardBlock(
                    "当前审批模式为「不打扰」，终端只执行你在「命令权限规则」里预先放行的命令。");
            }
        }
        return null;
    }

    @Override
    public void afterConnectionClosed(WebSocketSession ws, CloseStatus status) {
        ShellSession s = sessions.get(ws.getId());
        if (s != null) {
            closeSession(s, "连接关闭");
        }
    }

    private void sweepIdle() {
        long now = System.currentTimeMillis();
        int maxMinutes = maxSessionMinutes();
        for (ShellSession s : sessions.values()) {
            if (now - s.lastActive > IDLE_MS) {
                closeSession(s, "空闲超时");
                continue;
            }
            if (!expireDuration(s, maxMinutes)) checkAccess(s);
        }
    }

    @org.springframework.context.event.EventListener
    void onTerminalDurationChanged(SystemConfigService.TerminalDurationChanged event) {
        // 脱离配置提交线程，按已提交设置为在线会话重新计时。
        try {
            durationTimer.execute(() -> sessions.values().forEach(this::scheduleDuration));
        } catch (RejectedExecutionException e) {
            if (!durationTimer.isShutdown()) throw e;
        }
    }

    private int maxSessionMinutes() {
        return config != null && config.fortressSessionLimits() ? config.fortressSessionMaxMinutes() : 0;
    }

    private void scheduleDuration(ShellSession s) {
        synchronized (s.durationLock) {
            cancelDurationTask(s);
            if (s.execution.isCancelled() || durationTimer.isShutdown()) return;
            int maxMinutes = maxSessionMinutes();
            if (maxMinutes <= 0) return;
            long delay = TimeUnit.MINUTES.toNanos(maxMinutes) - (System.nanoTime() - s.openedNanos);
            // 远端关闭与录像落盘可能耗时，不能推迟其他会话的到期处理。
            s.durationTask = durationTimer.schedule(() -> {
                Thread.startVirtualThread(() -> expireDuration(s, maxSessionMinutes()));
            }, Math.max(0, delay), TimeUnit.NANOSECONDS);
        }
    }

    private void cancelDurationTask(ShellSession s) {
        if (s.durationTask != null) {
            s.durationTask.cancel(false);
            s.durationTask = null;
        }
    }

    private boolean expireDuration(ShellSession s, int maxMinutes) {
        if (maxMinutes <= 0 || System.nanoTime() - s.openedNanos < TimeUnit.MINUTES.toNanos(maxMinutes)) {
            return false;
        }
        closeSession(s, "已达单次会话时长上限（" + maxMinutes + " 分钟）");
        return true;
    }

    private void closeSession(ShellSession s, String reason) {
        closeSession(s, reason, null);
    }

    public void closeForSession(String fingerprint) {
        for (ShellSession session : sessions.values()) {
            if (session.login == null || !fingerprint.equals(session.login.fingerprint())) continue;
            try {
                closeSession(session, "账号已退出登录");
            } catch (RuntimeException e) {
                log.warn("记录退出登录关闭终端失败：{}", e.getClass().getSimpleName());
            }
        }
    }

    private void closeSession(ShellSession s, String reason, String closedBy) {
        // 不获取输入处理持有的 s 锁，否则必须等 SSH 命令结束才能踢线。
        if (!s.execution.cancel()) return;
        s.closed = true;
        interruptInput(s);
        s.commands.shutdown();
        synchronized (s.durationLock) {
            cancelDurationTask(s);
        }
        synchronized (s.recordingLock) {
            try {
                if (s.recorder != null) s.recorder.close(TerminalRecording.STATUS_COMPLETED, closedBy, reason);
            } catch (RuntimeException e) {
                log.warn("保存终端录像失败：{}", e.getClass().getSimpleName());
            }
        }
        SshExecutor.Shell shell = s.shell;
        s.shell = null;
        if (shell != null) {
            try {
                shell.close();
            } catch (RuntimeException ignored) {
                // 通道已断
            }
        }
        send(s, Map.of("type", "closed", "message", reason));
        s.pendingCommand = null;
        sessions.remove(s.ws.getId());
        closeQuietly(s.ws);
        audit.recordWithTeam(s.hostId, s.teamIdAtOpen, s.username,
            "interactive".equals(s.mode) ? "[终端] 关闭交互式终端" : "[终端] 关闭会话",
            CommandAudit.SOURCE_MANUAL, true, reason, null, null, null, 0);
    }

    /** 管理员用：当前在线的终端会话。 */
    public List<Map<String, Object>> activeSessions() {
        return sessions.values().stream()
            .sorted(java.util.Comparator.comparingLong((ShellSession s) -> s.openedAt).reversed())
            .map(s -> {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("id", s.ws.getId());
                m.put("username", s.username);
                m.put("hostId", s.hostId);
                m.put("hostName", s.hostName);
                m.put("clientIp", s.clientIp);
                m.put("openedAt", s.openedAt);
                m.put("lastActive", s.lastActive);
                m.put("cols", s.cols);
                m.put("rows", s.rows);
                m.put("mode", s.mode);
                return m;
            })
            .toList();
    }

    /**
     * 管理员强制断开一个终端会话。
     *
     * <p>审计记在被断开的会话的 host 上，并在命令列写清「管理员 X 断开 Y 的会话」，
     * 这样用户查自己的审计时也能看到是被谁断的。
     *
     * @return 是否找到并关闭了这个会话
     */
    public boolean forceClose(String sessionId, String operator) {
        ShellSession s = sessions.get(sessionId);
        if (s == null) {
            return false;
        }
        audit.recordWithTeam(s.hostId, s.teamIdAtOpen, s.username, "[管理员断开终端会话] 操作人：" + operator,
            CommandAudit.SOURCE_MANUAL, true, "管理员强制断开", null, null, null, 0);
        closeSession(s, "管理员 " + operator + " 强制断开了该会话", operator);
        return true;
    }

    private void send(ShellSession s, Map<String, Object> payload) {
        sendRaw(s.ws, payload);
    }

    private void sendRaw(WebSocketSession ws, Map<String, Object> payload) {
        try {
            if (ws.isOpen()) {
                synchronized (ws) {
                    ws.sendMessage(new TextMessage(json.writeValueAsString(payload)));
                }
            }
        } catch (Exception e) {
            log.debug("发送终端消息失败：{}", e.getMessage());
        }
    }

    private static void closeQuietly(WebSocketSession ws) {
        try {
            ws.close();
        } catch (IOException ignored) {
            // 已关闭
        }
    }
}
