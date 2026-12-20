package com.aiops.admin;

import com.aiops.agent.AgentSession;
import com.aiops.audit.CommandAudit;
import com.aiops.agent.AgentSessionService;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.ops.terminal.TerminalRecording;
import com.aiops.ops.terminal.TerminalRecordingService;
import com.aiops.ops.terminal.TerminalWebSocketHandler;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理台唯一入口：平台总览、运营分析、安全中心、模型管理、全量会话审计。
 *
 * <p>五个页面原来各有自己的 Controller，鉴权与查询骨架完全重复；合并成一个入口后，
 * URL 保持不变，管理台只需要理解「一个 Controller + 一个 Service」。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    /** 团队范围判定：团队管理员只能监管本团队的会话与录像。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.team.TeamService teamService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.host.HostService hostService;


    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private static final int MAX_PAGE_SIZE = 100;

    private final AdminService service;
    private final UserRepositories.UserRepo userRepo;
    private final SessionRepositories.SessionRepo sessionRepo;
    private final HostRepositories.HostRepo hostRepo;
    private final AgentSessionService sessionService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.agent.KubeMaterialSessions kubeMaterials;
    private final com.aiops.agent.AgentRunService runs;
    private final GuardCorpusService guardCorpus;
    private final com.aiops.security.SecurityAlertService securityAlerts;
    private final TerminalWebSocketHandler terminalHandler;
    private final TerminalRecordingService terminalRecordings;
    private final AuditRepositories.TerminalRecordingRepo recordingRepo;
    private final com.aiops.config.SystemConfigService configService;
    private final com.aiops.audit.AuditQueryService auditQueryService;

    public AdminController(AdminService service,
                           UserRepositories.UserRepo userRepo,
                           SessionRepositories.SessionRepo sessionRepo,
                           HostRepositories.HostRepo hostRepo,
                           AgentSessionService sessionService,
                           com.aiops.agent.AgentRunService runs,
                           GuardCorpusService guardCorpus,
                           com.aiops.security.SecurityAlertService securityAlerts,
                           TerminalWebSocketHandler terminalHandler,
                           TerminalRecordingService terminalRecordings,
                           AuditRepositories.TerminalRecordingRepo recordingRepo,
                           com.aiops.config.SystemConfigService configService,
                           com.aiops.audit.AuditQueryService auditQueryService) {
        this.service = service;
        this.userRepo = userRepo;
        this.sessionRepo = sessionRepo;
        this.hostRepo = hostRepo;
        this.sessionService = sessionService;
        this.runs = runs;
        this.guardCorpus = guardCorpus;
        this.securityAlerts = securityAlerts;
        this.terminalHandler = terminalHandler;
        this.terminalRecordings = terminalRecordings;
        this.recordingRepo = recordingRepo;
        this.configService = configService;
        this.auditQueryService = auditQueryService;
    }

    // ==================== 看板 ====================

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview(HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看平台使用总览");
        return ApiResponse.ok(service.overview());
    }

    @GetMapping("/analytics")
    public ApiResponse<Map<String, Object>> analytics(
            @RequestParam(value = "days", defaultValue = "7") int days,
            HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看运营分析");
        return ApiResponse.ok(service.analytics(days == 30 ? 30 : 7));
    }

    @GetMapping("/security")
    public ApiResponse<Map<String, Object>> security(HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看安全中心");
        return ApiResponse.ok(service.security());
    }

    @GetMapping("/models")
    public ApiResponse<Map<String, Object>> models(HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看模型管理");
        return ApiResponse.ok(service.models());
    }

    /** 护栏对抗语料逐条回归，口径与 GuardCorpusTest 一致。 */
    @GetMapping("/guard-corpus")
    public ApiResponse<GuardCorpusService.Report> guardCorpus(HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看护栏语料回归");
        return ApiResponse.ok(guardCorpus.evaluate());
    }

    /** 最近的安全告警：护栏连续拦截 / 硬底线试探。 */
    @GetMapping("/security/alerts")
    public ApiResponse<java.util.List<com.aiops.security.SecurityAlert>> securityAlerts(
            HttpServletRequest req) {
        requireAdmin(req, "只有管理员可以查看安全告警");
        return ApiResponse.ok(securityAlerts.recent());
    }

    // ==================== 会话审计 ====================

    /** 会话筛选下拉用：所有主机的最小信息。 */
    @GetMapping("/audit/hosts")
    public ApiResponse<List<Map<String, Object>>> auditHosts(HttpServletRequest req) {
        SysUser viewer = requireAuditReader(req, "只有管理员可以查看审计");
        List<Map<String, Object>> out = new ArrayList<>();
        var visible = configService.personalMode()
            ? hostService.listVisibleSummaries(viewer.getUsername()) : hostRepo.allSummaries();
        for (var h : visible) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", h.id());
            row.put("name", h.name());
            row.put("host", h.host());
            row.put("port", h.port());
            out.add(row);
        }
        return ApiResponse.ok(out);
    }

    @GetMapping("/audit/sessions")
    public ApiResponse<Map<String, Object>> auditSessions(
        @RequestParam(required = false) String operator,
        @RequestParam(required = false) Long hostId,
        @RequestParam(required = false) String from,
        @RequestParam(required = false) String to,
        @RequestParam(required = false) String keyword,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        HttpServletRequest req) {
        SysUser viewer = requireAuditReader(req, "只有管理员可以查看审计");

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Specification<AgentSession> spec = buildSpec(
            configService.personalMode() ? viewer.getUsername() : operator, hostId, from, to, keyword);
        if (kubeMaterials != null) spec = spec.and(kubeMaterials.auditScope(viewer));
        Page<SessionRepositories.SessionDetailSummary> result = sessionRepo.findBy(spec, query -> query
            .as(SessionRepositories.SessionDetailSummary.class)
            .page(PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "updatedAt", "id"))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", result.getTotalElements());
        out.put("page", safePage);
        out.put("size", safeSize);
        out.put("items", auditRows(result.getContent().stream()
            .filter(s -> kubeMaterials == null || !"MATERIAL".equals(s.getTaskMode()) || kubeMaterials.canRead(s.getId(), viewer.getUsername()))
            .map(AdminController::snapshot).toList()));
        return ApiResponse.ok(out);
    }

    @GetMapping("/audit/sessions/{id}")
    public ApiResponse<Map<String, Object>> auditSessionDetail(@PathVariable Long id,
                                                               HttpServletRequest req) {
        AgentSession s = requireAuditSession(req, id);
        Map<String, Object> row = auditRows(List.of(snapshot(s))).get(0);
        row.put("messages", sessionService.auditMessages(id));
        return ApiResponse.ok(row);
    }

    @GetMapping("/audit/sessions/{id}/paged")
    public ApiResponse<Map<String, Object>> auditSessionPaged(@PathVariable Long id, HttpServletRequest req) {
        var s = requireAuditSessionSummary(req, id);
        Map<String, Object> row = auditRows(List.of(snapshot(s))).get(0);
        var page = sessionService.auditMessagePage(id, null);
        row.put("messages", page.messages()); row.put("nextBefore", page.nextBefore());
        return ApiResponse.ok(row);
    }

    @GetMapping("/audit/sessions/{id}/messages")
    public ApiResponse<AgentSessionService.AuditMessagePage> auditSessionMessages(@PathVariable Long id,
            @RequestParam Long before, HttpServletRequest req) {
        requireAuditSessionSummary(req, id);
        return ApiResponse.ok(sessionService.auditMessagePage(id, before));
    }

    private AgentSession requireAuditSession(HttpServletRequest req, Long id) {
        SysUser viewer = requireAuditReader(req, "只有管理员可以查看审计");
        AgentSession s = sessionService.require(id);
        if ("MATERIAL".equals(s.getTaskMode()) && kubeMaterials != null) kubeMaterials.requireVisible(id, viewer.getUsername());
        if (configService.personalMode() && !viewer.getUsername().equals(s.getCreatedBy()))
            throw new BizException(403, "只能查看本账号的会话审计");
        return s;
    }

    private SessionRepositories.SessionDetailSummary requireAuditSessionSummary(HttpServletRequest req, Long id) {
        SysUser viewer = requireAuditReader(req, "只有管理员可以查看审计");
        var s = sessionService.requireSummary(id);
        if ("MATERIAL".equals(s.getTaskMode()) && kubeMaterials != null) kubeMaterials.requireVisible(id, viewer.getUsername());
        if (configService.personalMode() && !viewer.getUsername().equals(s.getCreatedBy()))
            throw new BizException(403, "只能查看本账号的会话审计");
        return s;
    }

    /** 审计哈希链完整性校验（校验最新的一段窗口，上限见 CHAIN_VERIFY_MAX）。 */
    @GetMapping("/audit/chain")
    public ApiResponse<Map<String, Object>> auditChain(
        @RequestParam(defaultValue = "5000") int limit, HttpServletRequest req) {
        requireAuditReader(req, "只有管理员可以校验审计完整性");
        // 全链校验是平台治理动作：个人版由普通账号触发时没有意义，
        // 而且结论会覆盖所有人的记录，只留给团队版的平台管理员。
        SysUser viewer = AuthInterceptor.currentUser(req, userRepo);
        if (!effectiveAdmin(viewer)) {
            throw new BizException(403, "只有团队版管理员可以校验审计完整性");
        }
        return ApiResponse.ok(auditQueryService.verifyChain(limit));
    }

    // ==================== 终端会话（传统堡垒机能力） ====================
    /** 轻堡垒机能力开关，供管理页决定显示哪些卡片。 */
    @GetMapping("/terminal/features")
    public ApiResponse<Map<String, Object>> terminalFeatures(HttpServletRequest req) {
        requireUser(req);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("liveSessions", configService.fortressLiveSessions());
        m.put("recording", configService.fortressRecording());
        m.put("sessionLimits", configService.fortressSessionLimits());
        m.put("sessionMaxMinutes", configService.fortressSessionMaxMinutes());
        m.put("allowedHours",
            configService.get(com.aiops.config.SystemConfigService.KEY_FORTRESS_ALLOWED_HOURS));
        m.put("assetScope", configService.fortressAssetScope());
        m.put("auditChain", configService.fortressAuditChain());
        m.put("sftp", configService.fortressSftp());
        m.put("platformAdmin", effectiveAdmin(AuthInterceptor.currentUser(req, userRepo)));
        return ApiResponse.ok(m);
    }

    /** 当前在线的交互终端会话。 */
    /**
     * 在线终端会话。
     *
     * <p>平台管理员看全量；团队管理员只看自己团队的成员在团队主机上的会话，
     * 绝不能看到（或断开）别的团队。个人版没有角色限制，看自己的即可。
     */
    @GetMapping("/terminal/sessions")
    public ApiResponse<List<Map<String, Object>>> terminalSessions(HttpServletRequest req) {
        SysUser viewer = requireUser(req);
        if (!configService.fortressLiveSessions()) {
            return ApiResponse.ok(List.of());
        }
        List<Map<String, Object>> all = terminalHandler.activeSessions();
        List<Map<String, Object>> out = filterSessionsFor(viewer, all);
        return ApiResponse.ok(out);
    }

    /** 管理员强制断开一个在线会话。 */
    @PostMapping("/terminal/sessions/{sessionId}/close")
    public ApiResponse<Map<String, Object>> closeTerminalSession(@PathVariable String sessionId,
                                                                 HttpServletRequest req) {
        SysUser admin = requireUser(req);
        if (!configService.fortressLiveSessions()) {
            throw new BizException(403, "在线会话监管未开启，请先在「用户权限」页开启");
        }
        // 平台管理员可以断开任意会话；团队管理员只能断开本团队主机上的会话。
        // 会话可能刚刚结束：先按 id 找到目标，再复核范围，找不到就如实报 404。
        Map<String, Object> target = terminalHandler.activeSessions().stream()
            .filter(m -> sessionId.equals(String.valueOf(m.get("id"))))
            .findFirst().orElse(null);
        if (target == null) {
            throw new BizException(404, "这个会话已经结束或不存在");
        }
        Long hostId = target.get("hostId") instanceof Number n ? n.longValue() : null;
        if (!canGovernTeamHost(admin, hostId)
                && !canViewOwnRecord(admin, String.valueOf(target.get("username")), hostId)) {
            throw new BizException(403, "只能断开本团队主机上的会话");
        }
        Long auditTeam = auditTeam(hostId);
        if (!terminalHandler.forceClose(sessionId, admin.getUsername())) {
            throw new BizException(409, "这个会话刚刚结束，请刷新后重试");
        }
        // 管理动作留痕：操作者与目标都写进审计
        auditQueryService.recordWithTeam(hostId, auditTeam, admin.getUsername(),
            "[强制断开终端会话] 目标：" + String.valueOf(target.get("username"))
                + "，主机：" + String.valueOf(target.get("hostName")),
            CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
        return ApiResponse.ok(Map.of("closed", true));
    }

    /** 会话录像列表（元数据）。 */
    @GetMapping("/terminal/recordings")
    public ApiResponse<Map<String, Object>> terminalRecordings(
        @RequestParam(required = false) String username,
        @RequestParam(required = false) Long hostId,
        @RequestParam(required = false) String from,
        @RequestParam(required = false) String to,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        HttpServletRequest req) {
        SysUser viewer = requireUser(req);
        // 录制开关只影响「新会话要不要录」，历史录像仍要能查、能回放、能下载

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Specification<TerminalRecording> spec = buildRecordingSpec(username, hostId, from, to);
        List<Long> scoped = visibleHostIds(viewer);
        if (scoped == null) {
            // 平台管理员：全量（按传入的筛选条件）
        } else {
            // 当前管理的团队资产，或本人在当前仍有查看权的资产上的记录。
            List<Long> readable = readableHostIds(viewer);
            spec = spec.and((root, query, cb) -> cb.or(
                scoped.isEmpty() ? cb.disjunction() : root.get("hostId").in(scoped),
                cb.and(cb.equal(root.get("username"), viewer.getUsername()),
                    readable.isEmpty() ? cb.disjunction() : root.get("hostId").in(readable))));
        }
        Page<TerminalRecording> result = recordingRepo.findAll(spec,
            PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "startedAt")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", result.getTotalElements());
        out.put("page", safePage);
        out.put("size", safeSize);
        out.put("items", result.getContent().stream().map(AdminController::recordingRow).toList());
        return ApiResponse.ok(out);
    }

    /** 一段录像的元数据 + 回放事件。 */
    @GetMapping("/terminal/recordings/{id}")
    public ApiResponse<Map<String, Object>> terminalRecording(
        @PathVariable Long id,
        @RequestParam(defaultValue = "50000") int limit,
        HttpServletRequest req) {
        SysUser viewer = requireUser(req);
        // 回放也要复核：成员被移出团队/降级后，旧录像链接不能继续看
        TerminalRecording row = recordingRepo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这段录像"));
        if (!canGovernTeamHost(viewer, row.getHostId())
                && !canViewOwnRecord(viewer, row.getUsername(), row.getHostId())) {
            throw new BizException(403, "没有查看这段录像的权限");
        }
        auditQueryService.recordWithTeam(row.getHostId(), auditTeam(row.getHostId()), viewer.getUsername(),
            "[回放终端录像] 录像 #" + id + "，操作者账号 " + row.getUsername(),
            CommandAudit.SOURCE_SYSTEM, true, null, null, null, null, 0);
        // detail 里的 recording 走脱敏视图：不能把服务端磁盘路径下发给前端
        Map<String, Object> detail = terminalRecordings.detail(id, limit);
        Object rec = detail.get("recording");
        if (rec instanceof TerminalRecording recRow) {
            detail.put("recording", recordingRow(recRow));
        }
        return ApiResponse.ok(detail);
    }

    /**
     * 下载录像：从加密 JSONL 逐行解密后按明文导出，不是直接下发密文文件。
     *
     * <p>权限口径与回放一致（平台管理员全局 / 团队管理员本团队 / 本人）；
     * 动作写审计，记录操作者与被下载的录像。
     */
    @GetMapping("/terminal/recordings/{id}/download")
    public void downloadRecording(@PathVariable Long id, HttpServletRequest req,
                                  jakarta.servlet.http.HttpServletResponse res) throws java.io.IOException {
        SysUser viewer = requireUser(req);
        TerminalRecording row = recordingRepo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这段录像"));
        if (!canGovernTeamHost(viewer, row.getHostId())
                && !canViewOwnRecord(viewer, row.getUsername(), row.getHostId())) {
            throw new BizException(403, "没有下载这段录像的权限");
        }
        // 录制中的会话文件还在写：导出会是一份半截文件，不能当成完整录像给出去
        if (TerminalRecording.STATUS_RUNNING.equals(row.getStatus())) {
            throw new BizException(409, "这段录像仍在录制中，请等会话结束后再下载");
        }
        long started = System.nanoTime();
        Long auditTeam = auditTeam(row.getHostId());
        String action = "[下载终端录像] 录像 #" + id + "，目标账号 " + row.getUsername();
        try {
            res.setContentType("application/x-ndjson;charset=UTF-8");
            res.setHeader("Content-Disposition", "attachment; filename=\"recording-" + id + ".jsonl\"");
            res.setHeader("Cache-Control", "no-store");
            terminalRecordings.exportJsonl(id, res.getOutputStream());
            res.flushBuffer();
        } catch (RuntimeException | java.io.IOException e) {
            if (!res.isCommitted()) {
                res.setHeader("Content-Disposition", null);
                res.setContentType("application/json;charset=UTF-8");
            }
            auditQueryService.recordWithTeam(row.getHostId(), auditTeam, viewer.getUsername(), action,
                CommandAudit.SOURCE_SYSTEM, true, null, 1, null, e.getMessage(),
                (System.nanoTime() - started) / 1_000_000);
            throw e;
        }
        auditQueryService.recordWithTeam(row.getHostId(), auditTeam, viewer.getUsername(), action,
            CommandAudit.SOURCE_SYSTEM, true, null, 0, null, null,
            (System.nanoTime() - started) / 1_000_000);
    }

    private Long auditTeam(Long hostId) {
        return hostId == null ? null : hostRepo.findById(hostId).map(Host::getTeamId).orElse(null);
    }

    private static Specification<TerminalRecording> buildRecordingSpec(
        String username, Long hostId, String from, String to) {
        Specification<TerminalRecording> spec = (root, query, cb) -> cb.conjunction();
        if (username != null && !username.isBlank()) {
            String name = username.trim();
            spec = spec.and((root, query, cb) -> cb.equal(root.get("username"), name));
        }
        if (hostId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("hostId"), hostId));
        }
        if (from != null && !from.isBlank()) {
            Instant start = startOfDay(from);
            spec = spec.and((root, query, cb) ->
                cb.greaterThanOrEqualTo(root.get("startedAt"), start));
        }
        if (to != null && !to.isBlank()) {
            Instant end = startOfNextDay(to);
            spec = spec.and((root, query, cb) -> cb.lessThan(root.get("startedAt"), end));
        }
        return spec;
    }

    /** 只暴露展示需要的字段：磁盘路径属于内部实现，不发给前端。 */
    private static Map<String, Object> recordingRow(TerminalRecording r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("sessionId", r.getSessionId());
        m.put("username", r.getUsername());
        m.put("hostId", r.getHostId());
        m.put("hostName", r.getHostName());
        m.put("clientIp", r.getClientIp());
        m.put("startedAt", r.getStartedAt());
        m.put("endedAt", r.getEndedAt());
        m.put("durationMs", r.getDurationMs());
        m.put("sizeBytes", r.getSizeBytes());
        m.put("eventCount", r.getEventCount());
        m.put("cols", r.getCols());
        m.put("rows", r.getRows());
        m.put("status", r.getStatus());
        m.put("closedBy", r.getClosedBy());
        return m;
    }

    // ==================== 团队范围辅助 ====================

    /**
     * 堡垒机可见范围。
     *
     * <p>这里刻意不复用 {@code requireAdmin}（那是平台治理权限）：
     * <ul>
     *   <li>团队版的平台管理员：全局（返回 null = 不限）；</li>
     *   <li>任一团队的 ADMIN：仅<b>当前仍是 ADMIN</b> 的那些团队的资产；</li>
     *   <li>其他成员：空集合（只能看自己的数据，由调用方另判）；</li>
     *   <li>依赖缺失：空集合，宁可看不见也不放宽。</li>
     * </ul>
     * 每次请求都重查成员资格：被降级/移出后立即失去监管范围。
     */
    private List<Long> visibleHostIds(SysUser viewer) {
        if (!configService.personalMode() && effectiveAdmin(viewer)) {
            return null;
        }
        if (configService.personalMode()) return List.of();
        if (teamService == null || hostRepo == null || viewer == null) {
            return List.of();
        }
        return hostRepo.idsForCurrentRole(viewer.getId(), com.aiops.team.TeamRole.ADMIN);
    }

    /** 该查看者能否监管这台主机的会话与录像。 */
    private boolean canGovernTeamHost(SysUser viewer, Long hostId) {
        List<Long> scoped = visibleHostIds(viewer);
        return scoped == null || (hostId != null && scoped.contains(hostId));
    }

    private List<Long> readableHostIds(SysUser viewer) {
        if (hostService == null || viewer == null) return List.of();
        return hostService.listVisibleIds(viewer.getUsername());
    }

    /**
     * 普通成员能否查看「自己的」这条记录：账号仍可用，且当前仍对该主机有查看权。
     * 团队资产按当前角色复核；被移出团队后旧录像也看不到了。
     */
    private boolean canViewOwnRecord(SysUser viewer, String ownerUsername, Long hostId) {
        if (viewer == null || ownerUsername == null
            || !ownerUsername.equals(viewer.getUsername())) {
            return false;
        }
        if (!Integer.valueOf(1).equals(viewer.getStatus())) {
            return false;
        }
        if (hostId == null || hostService == null) {
            return false;
        }
        try {
            hostService.assertCanView(hostService.require(hostId), viewer.getUsername());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 在线会话按可见主机过滤（团队管理员只看本团队）。 */
    private List<Map<String, Object>> filterSessionsFor(SysUser viewer,
                                                        List<Map<String, Object>> all) {
        List<Long> scoped = visibleHostIds(viewer);
        if (scoped == null) {
            return all;
        }
        Set<Long> managed = new HashSet<>(scoped);
        Set<Long> readable = new HashSet<>(readableHostIds(viewer));
        return all.stream()
            .filter(m -> m.get("hostId") instanceof Number n &&
                (managed.contains(n.longValue()) ||
                    (viewer.getUsername().equals(m.get("username")) && readable.contains(n.longValue()))))
            .toList();
    }

    // ==================== 鉴权与审计查询辅助 ====================

    /** 只要登录：堡垒机相关接口按「可见范围」判定，不再要求平台管理员。 */
    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null || !Integer.valueOf(1).equals(u.getStatus())) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private SysUser requireAdmin(HttpServletRequest req, String forbiddenMessage) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!effectiveAdmin(u)) {
            throw new BizException(403, forbiddenMessage);
        }
        return u;
    }

    /**
     * 审计读取：管理员常驻可用；平台是个人版时，那唯一的账号也要能查。
     *
     * <p>企业版的普通账号仍然拒绝 —— 审计里是所有人主机上的对话内容。
     * 这里看的是平台部署模式，不是前端本地的界面偏好。
     */
    private SysUser requireAuditReader(HttpServletRequest req, String forbiddenMessage) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        // 个人版没有角色：任何启用账号都能查自己的审计；团队版由平台管理员看全量
        boolean allowed = configService.personalMode() || effectiveAdmin(u);
        if (!allowed) {
            throw new BizException(403, forbiddenMessage);
        }
        return u;
    }

    private static Specification<AgentSession> buildSpec(String operator, Long hostId,
                                                         String from, String to,
                                                         String keyword) {
        Specification<AgentSession> spec = (root, query, cb) -> cb.conjunction();

        if (operator != null && !operator.isBlank()) {
            String name = operator.trim();
            spec = spec.and((root, query, cb) ->
                cb.equal(root.get("createdBy"), name));
        }
        if (hostId != null) {
            spec = spec.and((root, query, cb) ->
                cb.equal(root.get("hostId"), hostId));
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + escapeLike(keyword.trim()) + "%";
            spec = spec.and((root, query, cb) ->
                cb.like(root.get("title"), pattern, '\\'));
        }
        if (from != null && !from.isBlank()) {
            Instant start = startOfDay(from);
            spec = spec.and((root, query, cb) ->
                cb.greaterThanOrEqualTo(root.get("updatedAt"), start));
        }
        if (to != null && !to.isBlank()) {
            Instant end = startOfNextDay(to);
            spec = spec.and((root, query, cb) ->
                cb.lessThan(root.get("updatedAt"), end));
        }
        return spec;
    }

    /** from 取当天 0 点；to 取次日 0 点（开区间上界）。 */
    private static Instant startOfDay(String date) {
        return parseDate(date).atStartOfDay(ZoneId.systemDefault()).toInstant();
    }

    private static Instant startOfNextDay(String date) {
        return parseDate(date).plusDays(1)
            .atStartOfDay(ZoneId.systemDefault()).toInstant();
    }

    private static LocalDate parseDate(String date) {
        try {
            return LocalDate.parse(date.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(400, "日期格式不对，应为 YYYY-MM-DD");
        }
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 批量取主机名和昵称，避免在循环里逐条查库。 */
    private record AuditSnapshot(Long id, String title, String createdBy, Long hostId, Long groupId, String taskMode, Integer roundCount,
                                 String modelUsed, String status, Instant createdAt, Instant updatedAt) {}
    private static AuditSnapshot snapshot(AgentSession s) {
        return new AuditSnapshot(s.getId(), s.getTitle(), s.getCreatedBy(), s.getHostId(), s.getGroupId(), s.getTaskMode(), s.getRoundCount(),
            s.getModelUsed(), s.getStatus(), s.getCreatedAt(), s.getUpdatedAt());
    }
    private static AuditSnapshot snapshot(SessionRepositories.SessionDetailSummary s) {
        return new AuditSnapshot(s.getId(), s.getTitle(), s.getCreatedBy(), s.getHostId(), s.getGroupId(), s.getTaskMode(), s.getRoundCount(),
            s.getModelUsed(), s.getStatus(), s.getCreatedAt(), s.getUpdatedAt());
    }
    private List<Map<String, Object>> auditRows(List<AuditSnapshot> list) {
        if (list.isEmpty()) return List.of();
        Set<Long> hostIds = new HashSet<>();
        Set<String> creators = new HashSet<>();
        for (var row : list) {
            if (row.hostId() != null) hostIds.add(row.hostId());
            if (row.createdBy() != null) creators.add(row.createdBy());
        }
        Map<Long, String> hostNames = new HashMap<>();
        if (!hostIds.isEmpty()) hostRepo.findNamesByIdIn(hostIds).forEach(h -> hostNames.put(h.getId(), h.getName()));
        Map<String, String> nicknames = new HashMap<>();
        if (!creators.isEmpty()) userRepo.findLabelsByUsernameIn(creators)
            .forEach(u -> nicknames.put(u.getUsername(), u.getNickname() == null ? "" : u.getNickname()));

        List<Map<String, Object>> out = new ArrayList<>();
        for (AuditSnapshot s : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.id());
            row.put("title", s.title() == null ? "" : s.title());
            row.put("createdBy", s.createdBy() == null ? "" : s.createdBy());
            row.put("nickname", nicknames.getOrDefault(s.createdBy(), ""));
            row.put("hostId", s.hostId());
            row.put("groupId", s.groupId());
            row.put("taskMode", s.taskMode());
            row.put("running", runs.isRunning(s.id()));
            row.put("hostName", s.hostId() == null ? "" : hostNames.getOrDefault(s.hostId(), ""));
            row.put("roundCount", s.roundCount() == null ? 0 : s.roundCount());
            row.put("modelUsed", s.modelUsed() == null ? "" : s.modelUsed());
            row.put("status", s.status() == null ? "" : s.status());
            row.put("createdAt", s.createdAt() == null ? "" : s.createdAt().toString());
            row.put("updatedAt", s.updatedAt() == null ? "" : s.updatedAt().toString());
            out.add(row);
        }
        return out;
    }
}
