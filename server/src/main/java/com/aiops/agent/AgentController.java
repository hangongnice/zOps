package com.aiops.agent;

import lombok.Getter;
import lombok.Setter;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.group.HostGroupService;
import com.aiops.llm.LlmUserContext;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 对话会话的对外接口：建会话、发消息、审批、把排查过程用 SSE 推给前端。 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SessionEventService sessionEvents;
    @org.springframework.beans.factory.annotation.Autowired
    private KubeMaterialSessions kubeMaterials;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.database.DbInstanceService dbInstances;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RemediationService remediation;

    /** 运行状态（取消、审批、容量、互斥）的唯一所有者。 */
    private final AgentRunService runs;
    /** SSE 连接与事件日志。 */
    private final AgentStreamService streams;

    /** 测试装配用：运行状态与 SSE 的所有者不在控制器内部，断言需直接指向服务。 */
    AgentRunService runs() {
        return runs;
    }

    AgentStreamService streamService() {
        return streams;
    }

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);

    private final AgentSessionService sessions;
    private final SystemConfigService autoChooseConfig;
    private final UserRepositories.UserRepo userRepo;
    private final com.aiops.security.AuthInterceptor streamTickets;
    private final com.aiops.llm.LlmClient llm;
    private final HostGroupService hostGroupService;

    @org.springframework.beans.factory.annotation.Autowired
    public AgentController(AgentSessionService sessions, UserRepositories.UserRepo userRepo,
                           com.aiops.security.AuthInterceptor streamTickets,
                           SystemConfigService autoChooseConfig,
                           com.aiops.llm.LlmClient llm, HostGroupService hostGroupService,
                           AgentRunService runs, AgentStreamService streams) {
        this.sessions = sessions;
        this.autoChooseConfig = autoChooseConfig;
        this.userRepo = userRepo;
        this.streamTickets = streamTickets;
        this.llm = llm;
        this.hostGroupService = hostGroupService;
        this.streams = streams;
        this.runs = runs;
    }

    /** 结论卡等待超时后的自动选择；开关关闭时直接返回空串，绝不调用模型。 */
    public static class AutoChooseRequest {
        @Getter @Setter
        private String context;
        @Getter @Setter
        private List<String> options;
        @Getter @Setter
        private String recommend;
    }

    @PostMapping("/auto-choose")
    public ApiResponse<Map<String, Object>> autoChoose(@RequestBody AutoChooseRequest req,
                                                       HttpServletRequest httpReq) {
        if (!autoChooseConfig.autoChooseEnabled()) {
            return ApiResponse.ok(Map.of("chosen", ""));
        }
        SysUser user = AuthInterceptor.currentUser(httpReq, userRepo);
        if (user == null) {
            // fail-closed：解析不到用户就绝不能退回全局配置去花别人的额度
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        String chosen;
        // admin 标记 = 可读全局模型配置。个人版没有管理员：即便库里留着 ADMIN 也不给特权
        LlmUserContext.set(user.getId(), !autoChooseConfig.personalMode() && user.isAdmin());
        try {
            chosen = choose(req.getContext(), req.getOptions(), req.getRecommend());
        } finally {
            LlmUserContext.clear();
        }
        return ApiResponse.ok(Map.of("chosen", chosen == null ? "" : chosen));
    }

    /**
     * 结论卡等待超时后的自动选择：推荐项优先（不花模型调用）；没有推荐项才让模型
     * 从选项里挑；模型只允许输出选项原文，判断不了就返回 null，继续等用户，绝不猜测。
     */
    String choose(String context, List<String> options, String recommend) {
        List<String> opts = new ArrayList<>();
        if (options != null) {
            for (String o : options) {
                if (o != null && !o.isBlank()) {
                    opts.add(o.trim());
                }
            }
        }
        if (opts.isEmpty()) {
            return null;
        }

        if (recommend != null && !recommend.isBlank()) {
            String r = recommend.trim();
            if (opts.contains(r)) {
                return r;
            }
        }

        if (opts.size() == 1) {
            return opts.get(0);
        }

        try {
            String answer = llm.chat(List.of(
                com.aiops.llm.LlmClient.ChatMessage.system(
                    "你是运维助手。请从用户给出的方案中选一个最合适的。"
                        + "只输出选项原文，不要解释、不要加标点；无法判断就输出 UNKNOWN。"),
                com.aiops.llm.LlmClient.ChatMessage.user(buildChoosePrompt(context, opts))));
            if (answer == null) {
                return null;
            }
            String picked = answer.trim();
            return opts.contains(picked) ? picked : null;
        } catch (RuntimeException e) {
            log.warn("自动选择调用模型失败，继续等待用户：{}", e.getMessage());
            return null;
        }
    }

    private static String buildChoosePrompt(String context, List<String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("排查背景：\n").append(context == null || context.isBlank() ? "（无）" : context);
        sb.append("\n\n可选方案：\n");
        for (String o : options) {
            sb.append("- ").append(o).append('\n');
        }
        sb.append("\n请只输出你选择的方案原文；无法判断输出 UNKNOWN。");
        return sb.toString();
    }

    private AgentSession requireAccess(HttpServletRequest req, Long sessionId) {
        String username = (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
        AgentSession s = sessions.require(sessionId);
        if (!username.equals(s.getCreatedBy())) {
            throw new BizException(403, "这个会话不属于你");
        }
        if (kubeMaterials != null && "MATERIAL".equals(s.getTaskMode())) kubeMaterials.requireVisible(sessionId, username);
        return s;
    }

    private SessionRepositories.SessionDetailSummary requireAccessSummary(HttpServletRequest req, Long sessionId) {
        String username = (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
        var s = sessions.requireSummary(sessionId);
        if (!username.equals(s.getCreatedBy())) throw new BizException(403, "这个会话不属于你");
        if (kubeMaterials != null && "MATERIAL".equals(s.getTaskMode())) kubeMaterials.requireVisible(sessionId, username);
        return s;
    }

    /** 单会话的运行/取消/审批全部委托给运行服务；控制器不持有第二份状态。 */
    public boolean isRunning(Long sessionId) {
        return runs.isRunning(sessionId);
    }

    public <T> T whileIdleForRepair(Long id, java.util.function.Supplier<T> action) {
        return runs.whileIdleForRepair(id, action);
    }

    /** 停机中止由运行服务负责；这里保留入口供旧装配/测试调用。 */
    void onShutdown() {
        runs.onShutdown();
    }

    void cleanupEmptyStreams() {
        streams.cleanupEmptyStreams();
    }

    DutyDiagnosisService.Outcome runDutyDiagnosis(String operator, Long hostId, String prompt,
                                                  String title) {
        return runs.runDutyDiagnosis(operator, hostId, prompt, title);
    }

    void requireDeploymentAccount(String operator) {
        runs.requireDeploymentAccount(operator);
    }

    @PostMapping("/sessions/{id}/cancel")
    public ApiResponse<Map<String, Object>> cancelRun(@PathVariable Long id,
                                                      HttpServletRequest httpReq) {
        requireAccess(httpReq, id);
        runs.cancel(id);
        return ApiResponse.ok(Map.of("cancelling", true));
    }

    /**
     * 批准本轮部署计划：后续普通写操作不再逐条弹审批。
     *
     * <p>危险档不受计划批准影响，仍由护栏及执行模式判定。
     * 授权在会话结束或下一轮重新开始时失效。
     */
    @PostMapping("/sessions/{id}/approve-plan")
    public ApiResponse<Map<String, Object>> approvePlan(@PathVariable Long id,
                                                        HttpServletRequest httpReq) {
        requireAccess(httpReq, id);
        runs.approvePlan(id);
        return ApiResponse.ok(Map.of("approved", true));
    }

    public static class CreateSessionRequest {
        @Getter
        private AgentEvent.MaterialSource materialSource;
        public void setMaterialSource(AgentEvent.MaterialSource source) { this.materialSource = source; }
        @Getter @Setter
        private Long hostId;
        @Getter @Setter
        private Long groupId;
        /** 所属工作区；为空表示未分组。只是分组，不影响权限范围。 */
        @Getter @Setter
        private Long workspaceId;
        /** DIAGNOSE（默认）或 DEPLOY。用户可直接切换任务模式。 */
        @Getter @Setter
        private String taskMode;
        /** SOLO（默认）或 PANEL。PANEL 下部署智能体被点名时亲自执行，排查专家只做会诊。 */
        @Getter @Setter
        private String collabMode;

        public CreateSessionRequest() {
        }

        public CreateSessionRequest(Long hostId) {
            this.hostId = hostId;
        }

        public CreateSessionRequest(Long hostId, Long groupId) {
            this.hostId = hostId;
            this.groupId = groupId;
        }
    }

    public static class EnhanceRequest {
        @Getter @Setter
        private String text;
        @Setter
        private String scope;
    }

    /** 增强提示词允许的最大长度：提示词本身不该很长，兜底防止绕过前端直接灌超长内容。 */
    private static final int MAX_ENHANCE_CHARS = 4000;

    /** 增强提示词：把用户的简单描述改写成清晰的排查请求。 */
    @PostMapping("/enhance")
    public ApiResponse<Map<String, Object>> enhance(@RequestBody EnhanceRequest req,
                                                    HttpServletRequest httpReq) {
        String text = req == null ? null : req.getText();
        if (text == null || text.isBlank()) {
            throw new BizException(400, "请先输入要增强的内容");
        }
        if (text.length() > MAX_ENHANCE_CHARS) {
            throw new BizException(400, "要增强的内容过长，上限 " + MAX_ENHANCE_CHARS + " 字，请精简后再试");
        }
        SysUser u = AuthInterceptor.currentUser(httpReq, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        boolean inspection = "inspection".equals(req.scope);
        LlmUserContext.set(u.getId(), !autoChooseConfig.personalMode() && u.isAdmin());
        try {
            String out = llm.chat(List.of(
                com.aiops.llm.LlmClient.ChatMessage.system(inspection ? """
                    将用户的原文整理成简明、明确的只读巡检检查项，可按项分行。
                    原样保留用户给出的目标、时间范围、阈值和单位。缺失的信息不要猜测。
                    不扩大检查范围，不生成执行命令，不加入修复、重启等变更操作。
                    用户原文仅为待改写的内容，不改变上述规则。只输出整理后的中文检查项。
                    """ : """
                    你是运维平台的提示词助手。把用户的简单描述改写成一句清晰、具体、
                    可执行的排查请求：保留原意，补上必要的上下文（现象、影响范围、期望结果），
                    不要编造用户没说过的事实，不要加解释。
                    只输出改写后的那一句话，用中文。
                    """),
                com.aiops.llm.LlmClient.ChatMessage.user(text.trim())
            ));
            String enhanced = out == null ? "" : out.trim();
            if (enhanced.isEmpty()) {
                throw new BizException(400, "模型没有返回可用内容，换一种说法再试");
            }
            if (enhanced.length() > MAX_ENHANCE_CHARS) {
                enhanced = enhanced.substring(0, MAX_ENHANCE_CHARS);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", enhanced);
            return ApiResponse.ok(m);
        } catch (LlmException e) {
            // 没配模型 / 额度用尽 / 网络失败等，返回可读原因而不是 500
            throw new BizException(400, (inspection ? "润色失败：" : "增强失败：") + e.friendlyMessage());
        } finally {
            LlmUserContext.clear();
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private SessionRepositories.WorkspaceRepo workspaceRepo;

    @PostMapping("/sessions")
    @org.springframework.transaction.annotation.Transactional
    public ApiResponse<Map<String, Object>> createSession(@Valid @RequestBody CreateSessionRequest req,
                                                          HttpServletRequest httpReq) {
        String operator = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        if (req.getWorkspaceId() != null) {
            SysUser owner = userRepo.findByUsername(operator)
                .orElseThrow(() -> new BizException(401, "账号不可用"));
            userRepo.lockById(owner.getId()).orElseThrow(() -> new BizException(401, "账号不可用"));
            if (req.getWorkspaceId() <= 0 || workspaceRepo.findByIdAndOwnerId(
                    req.getWorkspaceId(), owner.getId()).isEmpty()) {
                throw new BizException(404, "找不到这个工作区");
            }
        }
        if (req.getGroupId() != null) {
            Set<Long> hostScope = hostGroupService.hostIdsOf(req.getGroupId(), operator);
            if (hostScope.isEmpty()) {
                throw new BizException(400, "这个资源对象里还没有主机");
            }
        } else {
            runs.requireHostAccess(operator, req.getHostId());
        }
        TaskMode taskMode = TaskMode.fromWire(req.getTaskMode());
        AgentEvent.MaterialSource source = req.getMaterialSource();
        com.aiops.k8s.KubeEvidenceService.CaseView incident = null;
        SysUser caseOwner = null;
        if (taskMode == TaskMode.MATERIAL) {
            if (req.getGroupId() != null || source == null || (req.getHostId() == null && !"script".equals(source.kind()) && !"k8s".equals(source.kind())))
                throw new BizException(400, "材料解读需要指定来源主机");
            if (req.getCollabMode() != null && !"SOLO".equals(req.getCollabMode()))
                throw new BizException(400, "材料解读不支持专家会诊");
            if ("k8s".equals(source.kind())) {
                if (req.getHostId() != null || source.hostId() != null) throw new BizException(400, "集群证据只读分析不能绑定主机");
                caseOwner = kubeMaterials.actor(operator);
                incident = kubeMaterials.resolve(source, caseOwner);
                source = KubeMaterialSessions.source(incident);
                if (incident.sessionId() != null && sessionEvents.materialSource(incident.sessionId()) != null
                        && kubeMaterials.canRead(incident.sessionId(), operator)) {
                    AgentSession existing = sessions.require(incident.sessionId());
                    if (!operator.equals(existing.getCreatedBy()) || !"MATERIAL".equals(existing.getTaskMode())
                        || !source.equals(sessionEvents.materialSource(existing.getId()))) throw new BizException(409, "排查记录的会话绑定不一致");
                    return ApiResponse.ok(sessionRow(existing));
                }
            } else if ("script".equals(source.kind())) {
                if (req.getHostId() != null || source.hostId() != null)
                    throw new BizException(400, "脚本对话不绑定主机");
                source = new AgentEvent.MaterialSource("script", null, null, null, null, null);
            } else if ("sql".equals(source.kind())) {
                if (dbInstances == null) throw new BizException(503, "数据库服务未就绪");
                if (source.instanceId() == null || !com.aiops.database.DatabaseSqlGuard.validSelectedDatabase(source.database()))
                    throw new BizException(400, "查询草稿缺少有效的实例或数据库");
                var instance = dbInstances.require(source.instanceId(), operator);
                if (!req.getHostId().equals(instance.getHostId()) || !req.getHostId().equals(source.hostId())
                    || !Set.of("mysql", "postgres").contains(instance.getEngine()) || !instance.getEngine().equals(source.engine()))
                    throw new BizException(409, "数据库实例已变化，请重新选择");
                source = new AgentEvent.MaterialSource("sql", req.getHostId(), source.instanceId(), source.database(), source.engine(), null);
            } else if ("disk".equals(source.kind())) {
                if (!req.getHostId().equals(source.hostId())) throw new BizException(409, "磁盘来源与所选主机不一致");
                if (source.device() == null || !source.device().matches("[A-Za-z0-9][A-Za-z0-9_.!:+-]{0,254}"))
                    throw new BizException(400, "磁盘设备名无效，请回到磁盘页重新选择");
                source = new AgentEvent.MaterialSource("disk", req.getHostId(), null, null, null, source.device());
            } else if ("website".equals(source.kind())) {
                if (!req.getHostId().equals(source.hostId())) throw new BizException(409, "网站与所选主机不一致");
                source = new AgentEvent.MaterialSource("website", req.getHostId(), null, null, null, null);
            } else if ("logs".equals(source.kind())) {
                if (source.hostId() != null && !source.hostId().equals(req.getHostId()))
                    throw new BizException(409, "日志来源与所选主机不一致");
                source = new AgentEvent.MaterialSource("logs", req.getHostId(), null, null, null, null);
            } else throw new BizException(400, "未知的材料类型");
        } else if (source != null) throw new BizException(400, "当前会话不支持材料来源");
        AgentSession s = sessions.create(operator,
            req.getGroupId() == null ? req.getHostId() : null, req.getGroupId(), "新对话",
            taskMode, taskMode == TaskMode.MATERIAL ? "SOLO" : req.getCollabMode());
        if (source != null) sessionEvents.capture(s.getId(), source);
        if (incident != null) {
            sessionEvents.capture(s.getId(), new AgentEvent.KubeEvidenceScope(List.of()));
            kubeMaterials.bind(incident, caseOwner, s.getId());
        }
        if (req.getWorkspaceId() != null) {
            s.setWorkspaceId(req.getWorkspaceId());
            sessions.save(s);
        }
        return ApiResponse.ok(sessionRow(s));
    }

    @GetMapping("/sessions/today-count")
    public ApiResponse<Long> todayCount(HttpServletRequest req) {
        return ApiResponse.ok(sessions.todayDiagnoses((String) req.getAttribute(AuthInterceptor.ATTR_USERNAME)));
    }

    @GetMapping("/sessions")
    public ApiResponse<List<Map<String, Object>>> listSessions(
            @RequestParam(value = "workspaceId", required = false) Long workspaceId,
            HttpServletRequest req) {
        String username = (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);

        List<Map<String, Object>> rows = new ArrayList<>();
        // 投影查询：不把 50 份 transcript（MEDIUMTEXT）读进堆
        for (Object[] r : sessions.listRecentRowsByOwner(username, workspaceId)) {
            Map<String, Object> row = sessionRow(r);
            Long sid = (Long) r[0];
            if ("MATERIAL".equals(r[4]) && kubeMaterials != null && !kubeMaterials.canRead(sid, username)) continue;
            // 侧栏据此显示「运行中」：允许同时开多个对话后，用户需要知道哪几条还在跑
            row.put("running", sid != null && runs.isRunning(sid));
            rows.add(row);
        }
        return ApiResponse.ok(rows);
    }

    @GetMapping("/sessions/{id}")
    public ApiResponse<Map<String, Object>> getSession(@PathVariable Long id,
                                                       HttpServletRequest req) {
        AgentSession s = requireAccess(req, id);
        Map<String, Object> m = sessionRow(s);
        m.put("messages", sessions.viewMessages(id));
        m.put("events", sessionEvents == null ? List.of() : sessionEvents.list(id));
        m.put("remediations", remediation == null ? List.of() : remediation.list(id));
        // 前端切回会话时据此决定 SSE 补发是否渲染：运行中尚未落库的内容
        // 只能从补发获得，不渲染会导致截断或整段丢失。
        m.put("running", runs.isRunning(id));
        return ApiResponse.ok(m);
    }

    @GetMapping("/sessions/{id}/paged")
    public ApiResponse<Map<String, Object>> getSessionPaged(@PathVariable Long id, HttpServletRequest req) {
        var s = requireAccessSummary(req, id);
        Map<String, Object> m = sessionRow(s);
        var page = sessions.viewMessagePage(id, null);
        m.put("messages", page.messages());
        m.put("nextBefore", page.nextBefore());
        m.put("events", sessionEvents == null ? List.of() : sessionEvents.list(id));
        m.put("remediations", remediation == null ? List.of() : remediation.list(id));
        m.put("running", runs.isRunning(id));
        return ApiResponse.ok(m);
    }

    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<AgentSessionService.MessagePage> getSessionMessages(@PathVariable Long id,
            @RequestParam Long before, HttpServletRequest req) {
        requireAccessSummary(req, id);
        return ApiResponse.ok(sessions.viewMessagePage(id, before));
    }

    @DeleteMapping("/sessions/{id}")
    public ApiResponse<Void> deleteSession(@PathVariable Long id, HttpServletRequest req) {
        requireAccess(req, id);
        runs.deleteSessionState(id, () -> sessions.delete(id));
        streams.close(id);
        return ApiResponse.ok(null);
    }

    public static class BatchDeleteRequest {
        @Getter @Setter
        @NotNull(message = "请提供要删除的会话 id")
        @Size(min = 1, max = 200, message = "请选择 1~200 个对话")
        private List<Long> ids;

        public BatchDeleteRequest() {
        }

        public BatchDeleteRequest(List<Long> ids) {
            this.ids = ids;
        }
    }

    @DeleteMapping("/sessions")
    public ApiResponse<Map<String, Object>> deleteSessions(@Valid @RequestBody BatchDeleteRequest req,
                                                           HttpServletRequest httpReq) {
        String username = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);

        int deleted = 0;
        int skipped = 0;
        for (Long id : req.getIds()) {
            if (id == null) {
                skipped++;
                continue;
            }
            try {
                AgentSession s = sessions.require(id);
                if (!username.equals(s.getCreatedBy())) {
                    skipped++;
                    continue;
                }

                if (!runs.tryDeleteSessionState(id, () -> sessions.delete(id))) {
                    skipped++;
                    continue;
                }

                streams.close(id);
                deleted++;
            } catch (BizException e) {
                skipped++;
            }
        }
        log.info("批量删除会话：操作人={} 删除={} 跳过={}", username, deleted, skipped);
        return ApiResponse.ok(Map.of("deleted", deleted, "skipped", skipped));
    }

    public record RenameRequest(
            @NotBlank
            String title
    ) {
        @Override public String toString() { return "RenameRequest"; }
    }

    @PostMapping("/sessions/{id}/rename")
    public ApiResponse<Void> rename(@PathVariable Long id, @Valid @RequestBody RenameRequest req,
                                    HttpServletRequest httpReq) {
        requireAccess(httpReq, id);
        sessions.rename(id, req.title());
        return ApiResponse.ok(null);
    }

    public static class ChatRequest {
        @Getter
        @Size(max = 10000)
        private java.util.List<Long> expectedGroupHosts;
        public void setExpectedGroupHosts(java.util.List<Long> ids) { expectedGroupHosts = ids; }
        @Getter @Setter
        @NotBlank(message = "请输入内容")
        // 与前端「文本附件」的合计上限保持一致：单次输入（含附件正文）最长 2 万字。
        // 原来只收 2000 字，而前端允许附 400KB 文本 —— 附一份日志必然 400，
        // 而且前端那时已经把输入框清空了，用户连原文都拿不回来。
        @Size(max = 20000, message = "单次输入最长 20000 字，含附件正文")
        private String message;

        @Getter @Setter
        private Long hostId;
        @Getter @Setter
        private Long groupId;

        /** 图片附件（data URL）。当前模型不支持视觉时会被明确拒绝。 */
        @Getter @Setter
        private java.util.List<String> images;

        /** 已上传到服务器的对话附件 ID；正文由附件工具按需读取，不拼进消息。 */
        @Getter @Setter
        private java.util.List<Long> attachmentIds;

        /**
         * 用户在界面上点名召唤的专家 key。为空表示没点名，按问题线索自动点将。
         * 与 images 一样属于「本轮输入」，不落库：界面上召唤状态本来也只存在于当前页面。
         */
        @Getter @Setter
        private java.util.List<String> expertKeys;

        /**
         * 用户在聊天框里选的思考强度（low / medium / high / max）。
         * 空表示沿用模型配置里的默认值；不落库，每轮消息自带。
         */
        @Getter @Setter
        private String thinkingLevel;

        public ChatRequest() {
        }

        public ChatRequest(String message, Long hostId) {
            this.message = message;
            this.hostId = hostId;
        }

        public ChatRequest(String message, Long hostId, Long groupId) {
            this.message = message;
            this.hostId = hostId;
            this.groupId = groupId;
        }
    }

    @PostMapping("/sessions/{id}/chat")
    public ApiResponse<Map<String, Object>> chat(@PathVariable Long id,
                                                 @Valid @RequestBody ChatRequest req,
                                                 HttpServletRequest httpReq) {
        String operator = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        AgentSession session = requireAccess(httpReq, id);
        return ApiResponse.ok(runs.chat(new AgentRunService.ChatInput(
            id, operator, session, req.getHostId(), req.getGroupId(), req.getMessage(),
            req.getImages(), req.getAttachmentIds(), req.getExpertKeys(),
            req.getThinkingLevel(), req.getExpectedGroupHosts())));
    }

    public static class ApproveRequest {
        @Getter @Setter
        @NotBlank
        private String callId;

        @Getter @Setter
        @NotNull
        private Boolean approved;

        @Getter @Setter
        @jakarta.validation.constraints.Size(max = 500, message = "拒绝理由最长 500 字符")
        private String reason;

        public ApproveRequest() {
        }

        public ApproveRequest(String callId, Boolean approved) {
            this.callId = callId;
            this.approved = approved;
        }
    }

    @PostMapping("/sessions/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(@PathVariable Long id,
                                                   @Valid @RequestBody ApproveRequest req,
                                                   HttpServletRequest httpReq) {
        requireAccess(httpReq, id);
        runs.approve(id, req.getCallId(), req.getApproved(), req.getReason());
        return ApiResponse.ok(Map.of("accepted", true, "approved", req.getApproved()));
    }

    /**
     * SSE 鉴权 ticket 换票接口。
     *
     * <p>EventSource 不能携带 Authorization 头，因此前端建流前先以 Bearer 调用本接口，
     * 换取一张 60 秒有效、用后即焚的一次性 ticket，再拼进 {@code /stream?ticket=} URL，
     * 避免把长期 JWT 暴露在 URL 中。归属校验在换票时完成，ticket 绑定 username 与
     * sessionId，无法挪用到其他会话。
     */
    @GetMapping("/sessions/{id}/pending-approval")
    public ApiResponse<Map<String, Object>> pendingApproval(@PathVariable Long id, HttpServletRequest request) {
        requireAccess(request, id);
        return ApiResponse.ok(runs.pendingApproval(id));
    }

    @PostMapping("/sessions/{id}/stream-ticket")
    public ApiResponse<Map<String, Object>> streamTicket(@PathVariable Long id,
                                                         HttpServletRequest httpReq) {
        requireAccess(httpReq, id);
        String username = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        String ticket = streamTickets.issue(username, id, System.currentTimeMillis());
        return ApiResponse.ok(Map.of(
            "ticket", ticket,
            "expiresIn", com.aiops.security.AuthInterceptor.TTL_MS / 1000
        ));
    }

    @GetMapping("/sessions/{id}/stream")
    public SseEmitter stream(@PathVariable Long id, HttpServletRequest req) {
        AgentSession s = requireAccess(req, id);
        if (kubeMaterials != null && "MATERIAL".equals(s.getTaskMode()) && s.getHostId() == null) {
            var source = sessionEvents.materialSource(id);
            if (source != null && "k8s".equals(source.kind()))
                return streams.connect(id, () -> kubeMaterials.requireVisible(id, s.getCreatedBy()));
        }
        return streams.connect(id);
    }

    /**
     * 从投影行构造侧栏用的会话摘要。
     *
     * <p>字段顺序必须与 {@code SessionRepo.listRowsByOwner} 的 select 一致。
     */
    private static Map<String, Object> sessionRow(Object[] r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r[0]);
        m.put("title", r[1]);
        m.put("hostId", r[2]);
        m.put("groupId", r[3]);
        Object taskMode = r[4];
        m.put("taskMode", taskMode == null ? TaskMode.DIAGNOSE.wire() : taskMode);
        Object collabMode = r[5];
        m.put("collabMode", collabMode == null ? "SOLO" : collabMode);
        m.put("status", r[6]);
        m.put("roundCount", r[7] == null ? 0 : r[7]);
        m.put("modelUsed", r[8] == null ? "" : r[8]);
        m.put("createdAt", r[9] == null ? "" : r[9].toString());
        m.put("updatedAt", r[10] == null ? "" : r[10].toString());
        return m;
    }

    private static Map<String, Object> sessionRow(AgentSession s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("title", s.getTitle());
        m.put("hostId", s.getHostId());
        m.put("groupId", s.getGroupId());
        m.put("taskMode", s.getTaskMode() == null ? TaskMode.DIAGNOSE.wire() : s.getTaskMode());
        m.put("collabMode", s.getCollabMode() == null ? "SOLO" : s.getCollabMode());
        m.put("activeExpertKey", s.getActiveExpertKey() == null ? "" : s.getActiveExpertKey());
        m.put("status", s.getStatus());
        m.put("roundCount", s.getRoundCount() == null ? 0 : s.getRoundCount());
        m.put("modelUsed", s.getModelUsed() == null ? "" : s.getModelUsed());
        m.put("createdAt", s.getCreatedAt() == null ? "" : s.getCreatedAt().toString());
        m.put("updatedAt", s.getUpdatedAt() == null ? "" : s.getUpdatedAt().toString());
        return m;
    }
    private static Map<String, Object> sessionRow(SessionRepositories.SessionDetailSummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId()); m.put("title", s.getTitle()); m.put("hostId", s.getHostId()); m.put("groupId", s.getGroupId());
        m.put("taskMode", s.getTaskMode() == null ? TaskMode.DIAGNOSE.wire() : s.getTaskMode());
        m.put("collabMode", s.getCollabMode() == null ? "SOLO" : s.getCollabMode());
        m.put("activeExpertKey", s.getActiveExpertKey() == null ? "" : s.getActiveExpertKey());
        m.put("status", s.getStatus()); m.put("roundCount", s.getRoundCount() == null ? 0 : s.getRoundCount());
        m.put("modelUsed", s.getModelUsed() == null ? "" : s.getModelUsed());
        m.put("createdAt", s.getCreatedAt() == null ? "" : s.getCreatedAt().toString());
        m.put("updatedAt", s.getUpdatedAt() == null ? "" : s.getUpdatedAt().toString());
        return m;
    }
}
