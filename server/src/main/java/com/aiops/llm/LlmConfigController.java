package com.aiops.llm;

import lombok.Getter;
import lombok.Setter;
import com.aiops.llm.LlmClient.LlmException;
import com.aiops.llm.LlmClient.ChatMessage;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.audit.AuditQueryService;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** 模型配置的读写接口和连通性测试。 */
@RestController
@RequestMapping("/api/llm")
public class LlmConfigController {
    private static final Logger log = LoggerFactory.getLogger(LlmConfigController.class);
    private final LlmConfigService configService;
    private final LlmClient client;
    private final UserRepositories.UserRepo userRepo;
    private final FreeModelConfigService freeConfig;
    private final FreeModelQuotaService quota;
    private final UserRepositories.UsageRepo usageRepo;
    private final AuditQueryService audit;
    /** 有效平台身份：个人版没有管理员，全局模型配置只留个人 key 通道。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    public LlmConfigController(LlmConfigService configService, LlmClient client,
                               UserRepositories.UserRepo userRepo,
                               FreeModelConfigService freeConfig,
                               FreeModelQuotaService quota,
                               UserRepositories.UsageRepo usageRepo,
                               AuditQueryService audit) {
        this.configService = configService;
        this.client = client;
        this.userRepo = userRepo;
        this.freeConfig = freeConfig;
        this.quota = quota;
        this.usageRepo = usageRepo;
        this.audit = audit;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> get(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers", configService.providers());
        return ApiResponse.ok(m);
    }

    public static class UpdateRequest {
        @Getter @Setter
        private String provider;

        @Getter @Setter
        @Size(max = 120, message = "模型名过长")
        private String model;

        @Getter @Setter
        @Size(max = 300, message = "API Key 过长")
        private String apiKey;

        @Getter @Setter
        @Size(max = 300, message = "接口地址过长")
        private String customBaseUrl;

        @Getter @Setter
        private Integer contextWindow;
        @Getter @Setter
        private String effort;

        public UpdateRequest() {
        }

        public UpdateRequest(String provider, String model, String apiKey,
                             String customBaseUrl, Integer contextWindow, String effort) {
            this.provider = provider;
            this.model = model;
            this.apiKey = apiKey;
            this.customBaseUrl = customBaseUrl;
            this.contextWindow = contextWindow;
            this.effort = effort;
        }
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> update(@Valid @RequestBody UpdateRequest req,
                                                   HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        configService.update(new LlmConfigService.UpdateRequest(
            req.getProvider(), req.getModel(), req.getApiKey(), req.getCustomBaseUrl(),
            req.getContextWindow(), req.getEffort()), operator(httpReq));
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers", configService.providers());
        return ApiResponse.ok(m);
    }

    @PostMapping("/clear-key")
    public ApiResponse<Map<String, Object>> clearKey(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        configService.clearKey(operator(httpReq));
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers", configService.providers());
        return ApiResponse.ok(m);
    }

    /** 保存 DeepSeek 搜索密钥：搜索与当前模型解耦，用哪家模型都可以填这份密钥开启联网检索 */
    @PostMapping("/web-search/key")
    public ApiResponse<Map<String, Object>> saveWebSearchKey(
            @RequestBody Map<String, String> body, HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        String key = body.get("apiKey");
        if (key == null || key.isBlank()) {
            throw new BizException(400, "密钥不能为空");
        }
        configService.setWebSearchApiKey(key);
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers",configService.providers());
        return ApiResponse.ok(m);
    }

    /** 联网检索全局开关：只控制功能是否开放，检索使用每个用户自己的 DeepSeek Key */
    @PostMapping("/web-search")
    public ApiResponse<Map<String, Object>> toggleWebSearch(
            @RequestBody Map<String, Boolean> body, HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        Boolean enabled = body.get("enabled");
        if (enabled == null) {
            throw new BizException(400, "缺少 enabled 参数");
        }
        configService.setWebSearchEnabled(enabled);
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers",configService.providers());
        return ApiResponse.ok(m);
    }

    public record TeamSearchRequest(Long teamId, TeamSearchPolicy.TeamMode mode) {}

    @PostMapping("/my/web-search/team")
    public ApiResponse<Map<String, Object>> teamWebSearch(@RequestBody TeamSearchRequest body,
                                                          HttpServletRequest request) {
        long userId = requireUserId(request);
        if (body.teamId() == null) throw new BizException(400, "请选择团队");
        configService.updateTeamSearch(body.teamId(), body.mode(), userId, isAdmin(request));
        return ApiResponse.ok(mySnapshot(userId, request));
    }

    @PostMapping("/web-search/delegate")
    public ApiResponse<Map<String, Object>> delegateSearch(HttpServletRequest request) {
        requireAdmin(request);
        configService.delegateSearchToTeams(operator(request));
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshot());
        m.put("providers",configService.providers());
        return ApiResponse.ok(m);
    }

    @PostMapping("/test")
    public ApiResponse<Map<String, Object>> test(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        return ApiResponse.ok(doTest());
    }

    @PostMapping("/models")
    public ApiResponse<Map<String, Object>> listModels(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        return ApiResponse.ok(doListModels());
    }

    // ---------------- 平台免费模型（仅管理员） ----------------

    @GetMapping("/free")
    public ApiResponse<Map<String, Object>> getFree(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        return ApiResponse.ok(freeSnapshot());
    }

    @PostMapping("/free")
    public ApiResponse<Map<String, Object>> updateFree(
            @RequestBody FreeModelConfigService.UpdateRequest req,
            HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        freeConfig.update(req, operator(httpReq));
        recordFreeConfigAction(httpReq, "[配置操作] 修改免费模型配置");
        return ApiResponse.ok(freeSnapshot());
    }

    @PostMapping("/free/clear-key")
    public ApiResponse<Map<String, Object>> clearFreeKey(
            @RequestParam(value = "provider", required = false) String provider,
            HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        freeConfig.clearKey(provider, operator(httpReq));
        recordFreeConfigAction(httpReq, "[配置操作] 清除免费模型 Key");
        return ApiResponse.ok(freeSnapshot());
    }

    /** 免费模型配置审计：只记动作，不记 Key 内容。 */
    private void recordFreeConfigAction(HttpServletRequest req, String action) {
        try {
            audit.record(null, operator(req), action, "SYSTEM",
                true, null, null, null, null, 0);
        } catch (RuntimeException e) {
            log.warn("记录免费模型配置审计失败：{}", e.getMessage());
        }
    }

    /** 免费模型配置快照 + 今日汇总 + 每个注册用户的今日用量。 */
    private Map<String, Object> freeSnapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", freeConfig.snapshot());
        // 各厂商分别存着的模型/Key（只回掩码）：后台切换厂商时用它回填表单
        m.put("providers", freeConfig.savedByProvider());

        LocalDate today = LocalDate.now();
        List<UserLlmUsage> rows;
        try {
            rows = usageRepo.findByUsageDate(today);
        } catch (RuntimeException e) {
            // 未执行 sql/012 时不要让免费配置页整体 500，退化为空用量
            log.warn("读取免费模型用量失败（可能未执行 sql/012）：{}", e.getMessage());
            rows = List.of();
        }
        Map<Long, UserLlmUsage> byUserId = new LinkedHashMap<>();
        int totalRequests = 0;
        long totalTokens = 0L;
        int activeUsers = 0;
        for (UserLlmUsage row : rows) {
            byUserId.put(row.getUserId(), row);
            totalRequests += row.getRequests();
            totalTokens += row.getTokens();
            if (row.getRequests() > 0 || row.getTokens() > 0) {
                activeUsers++;
            }
        }
        Map<String, Object> todayUsage = new LinkedHashMap<>();
        todayUsage.put("date", today.toString());
        todayUsage.put("requests", totalRequests);
        todayUsage.put("tokens", totalTokens);
        todayUsage.put("users", activeUsers);
        m.put("today", todayUsage);

        List<Map<String, Object>> users = new ArrayList<>();
        for (SysUser u : userRepo.findAllByOrderByIdAsc()) {
            UserLlmUsage row = byUserId.get(u.getId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", u.getId());
            item.put("username", u.getUsername());
            item.put("nickname", u.getNickname());
            item.put("requests", row == null ? 0 : row.getRequests());
            item.put("tokens", row == null ? 0L : row.getTokens());
            users.add(item);
        }
        m.put("users", users);
        return m;
    }

    // ---------------- 普通用户自己的模型配置（只影响本人） ----------------

    @GetMapping("/my")
    public ApiResponse<Map<String, Object>> getMy(HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    @PostMapping("/my")
    public ApiResponse<Map<String, Object>> updateMy(@Valid @RequestBody UpdateRequest req,
                                                     HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        configService.updateForUser(userId, isAdmin(httpReq), new LlmConfigService.UpdateRequest(
            req.getProvider(), req.getModel(), req.getApiKey(), req.getCustomBaseUrl(),
            req.getContextWindow(), req.getEffort()), operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    @PostMapping("/my/reset")
    public ApiResponse<Map<String, Object>> resetMy(HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        configService.resetForUser(userId, operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    /**
     * 只清空本人某个厂商的配置，其它厂商不受影响。
     *
     * <p>{@code provider} 必填且必须是已知厂商：缺失或写错都直接拒绝，避免把「清一家」误做成「清全部」。
     */
    @PostMapping("/my/reset-provider")
    public ApiResponse<Map<String, Object>> resetMyProvider(
            @RequestParam(value = "provider", required = false) String provider,
            HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        if (provider == null || provider.isBlank()) {
            throw new BizException(400, "缺少 provider 参数");
        }
        configService.resetProviderForUser(userId, provider, operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    @PostMapping("/my/clear-key")
    public ApiResponse<Map<String, Object>> clearMyKey(
            @RequestParam(value = "provider", required = false) String provider, HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        configService.clearKeyForUser(userId, isAdmin(httpReq), provider, operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    public static class MyWebSearchToggle {
        @Getter @Setter
        private Boolean enabled;
    }

    public record SpeechSettings(@jakarta.validation.constraints.NotNull Boolean enabled,
                                 @Size(max = 1024) String apiKey) {}

    @PostMapping("/my/speech")
    public ApiResponse<Map<String, Object>> configureSpeech(@Valid @RequestBody SpeechSettings settings,
                                                            HttpServletRequest req) {
        Long userId = requireUserId(req);
        configService.configureSpeech(userId, settings.enabled(), settings.apiKey());
        return ApiResponse.ok(mySnapshot(userId, req));
    }

    @PostMapping(value = "/my/speech/transcribe", consumes = "multipart/form-data")
    public ApiResponse<Map<String, String>> transcribe(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (!configService.speechEnabled(userId)) throw new BizException(403, "请先在模型设置中开启语音输入");
        return ApiResponse.ok(Map.of("text", DeepSeekSpeech.transcribe(file, configService.speechKey(userId))));
    }

    @PostMapping("/my/web-search")
    public ApiResponse<Map<String, Object>> updateMyWebSearch(
            @RequestBody MyWebSearchToggle body, HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        if (body.getEnabled() == null) {
            throw new BizException(400, "缺少 enabled 参数");
        }
        configService.setWebSearchEnabledForUser(userId, body.getEnabled(), operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    public static class MyWebSearchKey {
        @Getter @Setter
        private String apiKey;
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/my/web-search/key")
    public ApiResponse<Map<String, Object>> clearMyWebSearchKey(HttpServletRequest req) {
        Long id = requireUserId(req);
        configService.clearUserSearchKey(id);
        return ApiResponse.ok(mySnapshot(id, req));
    }

    @PostMapping("/my/web-search/key")
    public ApiResponse<Map<String, Object>> saveMyWebSearchKey(
            @RequestBody MyWebSearchKey body, HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        configService.setWebSearchApiKeyForUser(userId, body.getApiKey(), operator(httpReq));
        return ApiResponse.ok(mySnapshot(userId, httpReq));
    }

    /** 管理员把旧版全局模型配置导入到自己的个人配置（只复制当前生效的那一套）。 */
    @PostMapping("/my/import-global")
    public ApiResponse<Map<String, Object>> importGlobalToMy(HttpServletRequest httpReq) {
        SysUser admin = requireAdminUser(httpReq);
        configService.importGlobalForUser(admin.getId(), operator(httpReq));
        return ApiResponse.ok(mySnapshot(admin.getId(), httpReq));
    }

    @PostMapping("/my/test")
    public ApiResponse<Map<String, Object>> testMy(HttpServletRequest httpReq) {
        Long userId = requireUserId(httpReq);
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, isAdmin(httpReq));
        try {
            return ApiResponse.ok(doTest());
        } finally {
            LlmUserContext.restore(prev);
        }
    }

    @PostMapping("/my/models")
    public ApiResponse<Map<String, Object>> listMyModels(
            @RequestBody(required = false) LlmConfigService.UpdateRequest draft, HttpServletRequest httpReq) {
        LlmTargetContext.Target previous = LlmTargetContext.current();
        Long userId = requireUserId(httpReq);
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, isAdmin(httpReq));
        try {
            if (draft != null) LlmTargetContext.set(configService.modelListTarget(userId, draft));
            return ApiResponse.ok(doListModels());
        } finally {
            LlmTargetContext.restore(previous);
            LlmUserContext.restore(prev);
        }
    }

    @PostMapping("/free/test")
    public ApiResponse<Map<String, Object>> testFree(
            @RequestBody(required = false) FreeModelConfigService.UpdateRequest req,
            HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        return ApiResponse.ok(doFreeTest(req));
    }

    /**
     * 用「界面上此刻填的值」去试平台免费模型，没填的字段回落到该厂商已保存的值。
     *
     * <p>测试不改配置、不落库：只把临时目标放进 {@link LlmTargetContext}，
     * 复用 {@link #doTest()} 那条真实调用链（拉模型列表 + 真发一条 ping），
     * 这样「测试通过」和「保存后能用」走的是同一段代码。
     */
    private Map<String, Object> doFreeTest(FreeModelConfigService.UpdateRequest req) {
        String provider = firstNonBlank(
            req == null ? null : req.getProvider(), freeConfig.provider());
        if (LlmConfigService.ProviderPreset.byId(provider) == null) {
            throw new BizException(400, "未知的厂商：" + provider);
        }
        String model = firstNonBlank(req == null ? null : req.getModel(), freeConfig.modelOf(provider));
        String base = firstNonBlank(req == null ? null : req.getCustomBaseUrl(),
            freeConfig.baseUrlOf(provider));
        String key = firstNonBlank(req == null ? null : req.getApiKey(),
            freeConfig.apiKeyOf(provider));

        Map<String, Object> m = new LinkedHashMap<>();
        if (model.isEmpty()) {
            m.put("ok", false);
            m.put("stage", "model");
            m.put("error", "还没填模型名，无法测试");
            return m;
        }
        if (key == null || key.isBlank()) {
            m.put("ok", false);
            m.put("stage", "key");
            m.put("error", "这个厂商还没有 API Key，填写后再测试");
            return m;
        }

        LlmTargetContext.Target previous = LlmTargetContext.current();
        LlmTargetContext.set(new LlmTargetContext.Target(provider, model, key, base));
        try {
            return doTest();
        } finally {
            LlmTargetContext.restore(previous);
        }
    }

    /** 当前这次调用真正用的厂商：测试连接时是临时目标，平时是已保存配置。 */
    private String activeProvider() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.provider() : configService.provider();
    }

    private String activeModel() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.model() : configService.model();
    }

    /** 取第一个非空白值；都没有就回空串。 */
    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        if (second != null && !second.isBlank()) {
            return second.trim();
        }
        return "";
    }

    private Map<String, Object> doTest() {
        Map<String, Object> m = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        m.put("provider", activeProvider());
        m.put("currentModel", activeModel());
        // 列表权限与对话权限独立，给真正的对话探测留出时间。
        try (var budget = new com.aiops.common.ExecutionBudget(6)) {
            List<String> models = client.listModels();
            m.put("models", models);
            m.put("count", models.size());
            m.put("currentModelAvailable", models.contains(activeModel()));
        } catch (LlmException e) {
            if (e.getStatusCode() < 0 && e.getKind() == LlmException.Kind.PERMANENT) {
                m.put("ok", false);
                m.put("stage", "models");
                m.put("error", e.friendlyMessage());
                m.put("durationMs", System.currentTimeMillis() - t0);
                return m;
            }
            m.put("hint", "未能获取模型列表。" + e.friendlyMessage());
        }

        try (var budget = new com.aiops.common.ExecutionBudget(60)) {
            String reply = client.chat(List.of(ChatMessage.user("ping")));
            m.put("ok", true);
            m.put("stage", "chat");
            m.put("chatProbe", true);
            m.put("chatReply", oneLine(reply, 60));
        } catch (LlmException e) {
            m.put("ok", false);
            m.put("stage", "chat");
            m.put("chatProbe", false);
            m.put("error", e.friendlyMessage());
            if (("未能获取模型列表。" + e.friendlyMessage()).equals(m.get("hint"))) m.remove("hint");
            log.warn("模型连接测试失败（真实对话）：{}", e.friendlyMessage());
        }
        m.put("durationMs", System.currentTimeMillis() - t0);
        return m;
    }

    /** 压成一行并截断，避免把模型的长回复塞进接口响应。 */
    private static String oneLine(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private Map<String, Object> doListModels() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            // 带上上游声明的上下文窗口：设置页「获取模型列表」时连窗口一起回填，
            // 就不用让用户自己去查某个模型支持多少 token。
            // client 声明的是接口类型，只有 OpenAI 兼容实现知道怎么读窗口字段，
            // 因此这里做一次类型判断，其它实现退回纯 id 列表。
            List<String> models;
            Map<String, Integer> windows = new LinkedHashMap<>();
            if (client instanceof OpenAiCompatibleClient openAi) {
                List<OpenAiCompatibleClient.ModelInfo> infos = openAi.listModelsWithContext();
                models = infos.stream().map(OpenAiCompatibleClient.ModelInfo::id).toList();
                for (OpenAiCompatibleClient.ModelInfo i : infos) {
                    if (i.contextLength() > 0) {
                        windows.put(i.id(), i.contextLength());
                    }
                }
            } else {
                models = client.listModels();
            }
            m.put("ok", true);
            m.put("models", models);
            m.put("contextWindows", windows);
        } catch (LlmException e) {
            m.put("ok", false);
            m.put("models", List.of());
            m.put("contextWindows", Map.of());
            m.put("error", e.friendlyMessage());
        }
        return m;
    }

    private Map<String, Object> mySnapshot(Long userId, HttpServletRequest req) {
        boolean admin = isAdmin(req);
        Map<String, Object> m = new LinkedHashMap<>(configService.snapshotForUser(userId, admin));
        m.put("providers", configService.providers());
        m.put("speechEnabled", configService.speechEnabled(userId));
        String speechKey = configService.speechKey(userId);
        m.put("speechKeyConfigured", speechKey != null && !speechKey.isBlank());
        m.put("globalImportAvailable", admin && configService.hasGlobalKey());
        Object free = m.get("freeModel");
        if (free instanceof Map<?, ?> raw) {
            Map<String, Object> freeModel = new LinkedHashMap<>();
            raw.forEach((k, v) -> freeModel.put(String.valueOf(k), v));
            Map<String, Object> today = quota.todayUsage(userId);
            freeModel.put("todayRequests", today.get("requests"));
            freeModel.put("todayTokens", today.get("tokens"));
            m.put("freeModel", freeModel);
        }
        return m;
    }

    /** 有效平台管理员：个人版没有管理员，全局模型配置一律拒绝，个人模型走自己的 key。 */
    private boolean isAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        return identity != null ? identity.canGovernPlatform(u) : (u != null && u.isAdmin());
    }

    private Long requireUserId(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u.getId();
    }

    private String operator(HttpServletRequest req) {
        return (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
    }

    private SysUser requireAdminUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!(identity != null ? identity.canGovernPlatform(u) : u.isAdmin())) {
            throw new BizException(403, "只有管理员可以修改模型配置");
        }
        return u;
    }

    private void requireAdmin(HttpServletRequest req) {
        requireAdminUser(req);
    }
}
