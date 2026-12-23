package com.aiops.llm;

import lombok.Getter;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostAddressGuard;
import com.aiops.security.SecurityService;
import com.aiops.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** 按厂商分别保存模型名、API Key、接口地址，并负责从模型名推断上下文窗口、以及 Key 的脱敏回显。 */
@Service
public class LlmConfigService {
    private static final Logger log = LoggerFactory.getLogger(LlmConfigService.class);
    public static final String KEY_PROVIDER = "llm.provider";
    @Deprecated
    public static final String KEY_MODEL = "llm.model";
    @Deprecated
    public static final String KEY_API_KEY_ENC = "llm.api_key_enc";
    @Deprecated
    public static final String KEY_CUSTOM_BASE_URL = "llm.custom_base_url";
    public static String modelKey(String providerId) {
        return "llm.model." + providerId;
    }

    public static String keyKey(String providerId) {
        return "llm.key." + providerId;
    }

    static String baseKey(String providerId) {
        return "llm.base." + providerId;
    }

    static String ctxKey(String providerId) {
        return "llm.ctx." + providerId;
    }

    static String effortKey(String providerId) {
        return "llm.effort." + providerId;
    }

    public static String userKey(Long userId, String key) {
        return userKeyPrefix(userId) + (key.startsWith("llm.") ? key.substring(4) : key);
    }

    /** 搜索 Key 独立存储，不能与模型 Key 混用，否则会被当成「已自备模型」而失去免费资格。 */
    static String userSearchKey(Long userId, String providerId) {
        return userKeyPrefix(userId) + "search_key." + providerId;
    }

    private static String userKeyPrefix(Long userId) {
        return "llm.user." + userId + ".";
    }

    private static String prefixed(String prefix, String key) {
        if (prefix == null || prefix.isEmpty()) {
            return key;
        }
        return prefix + (key.startsWith("llm.") ? key.substring(4) : key);
    }

    /**
     * 有用户上下文时只读该用户自己的配置，绝不回退全局；
     * 无上下文时才读全局（只供旧接口/系统任务使用）。
     */
    private String get(String key) {
        Long userId = LlmUserContext.get();
        if (userId != null) {
            // 个人版里每个账号都有自己的一份配置，不再按"是否所有者"停掉别人的模型任务
            return configService.get(userKey(userId, key));
        }
        return configService.get(key);
    }

    /** 联网检索开关（仅 DeepSeek 渠道可开）：搜索接口复用 DeepSeek 的模型 Key */
    static final String SEARCH_CREDENTIAL = "llm.search_key.deepseek";
    public static final String KEY_WEB_SEARCH = "llm.web_search";
    public static final String DEEPSEEK_API_HOST = "api.deepseek.com";

    private static final java.util.Set<String> EFFORTS =
        java.util.Set.of("", "low", "medium", "high", "max");
    private final SystemConfigService configService;
    private final SecurityService crypto;
    private final AppProperties.Llm props;
    private final FreeModelConfigService freeConfig;
    private final TeamSearchPolicy searchPolicy;
    private final String envKey;
    private volatile String runtimeKey;

    public LlmConfigService(SystemConfigService configService, SecurityService crypto,
                            AppProperties.Llm props, FreeModelConfigService freeConfig, TeamSearchPolicy searchPolicy,
                            @Value("${AIOPS_LLM_API_KEY:}") String envKey) {
        this.configService = configService;
        this.crypto = crypto;
        this.props = props;
        this.freeConfig = freeConfig;
        this.searchPolicy = searchPolicy;
        this.envKey = envKey == null ? "" : envKey.trim();
        if (!this.envKey.isEmpty()) {
            log.info("已从环境变量 AIOPS_LLM_API_KEY 读取模型 API Key");
        }
    }

    /** 环境变量优先，其次是运行时临时填写的 Key。 */
    public String currentKey() {
        String k = runtimeKey;
        if (k != null && !k.isBlank()) {
            return k;
        }
        if (envKey.isEmpty()) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "尚未配置模型 API Key：请设置环境变量 AIOPS_LLM_API_KEY，或在系统设置页填写");
        }
        return envKey;
    }

    public void setRuntimeKey(String key) {
        this.runtimeKey = key == null || key.isBlank() ? null : key.trim();
    }

    public String provider() {
        if (usingFreeModel()) {
            return freeConfig.provider();
        }
        String v = get(KEY_PROVIDER);
        return (v == null || v.isBlank()) ? props.getProvider() : v;
    }

    /** 常见支持图片输入的模型关键词。 */
    private static final java.util.List<String> VISION_HINTS = java.util.List.of(
        "gpt-4o", "gpt-4.1", "gpt-5", "gpt-6", "glm-5.3-flash", "claude", "gemini",
        "qwen-vl", "qwen2-vl", "qwen2.5-vl", "qwen3-vl", "qwen2.5-omni",
        "glm-4v", "glm-4.5v", "internvl", "llava", "minimax-vl",
        "deepseek-vl", "step-1v", "doubao-vision", "vision", "-vl-"
    );

    /**
     * 当前模型是否可能支持图片输入。
     *
     * <p>按模型名关键词判断：宁可漏判，也不要误判成"支持" ——
     * 漏判时用户会看到明确的"当前模型不支持查看图片"，而不是把图片发过去后
     * 收到一堆看不懂的格式错误。
     */
    public boolean supportsVision() {
        String m = model();
        if (m == null || m.isBlank()) {
            return false;
        }
        String lower = m.toLowerCase(java.util.Locale.ROOT);
        return VISION_HINTS.stream().anyMatch(lower::contains);
    }

    public String model() {
        // 子代理可以指定单独的模型（例如用更便宜的模型做并行调查）
        String override = LlmModelContext.get();
        if (override != null && !override.isBlank()) {
            return override;
        }
        if (usingFreeModel()) {
            return freeConfig.model();
        }
        String p = provider();
        String v = modelOf(p);
        Long userId = LlmUserContext.get();
        if (v.isEmpty() && userId == null) {
            v = trimToEmpty(configService.get(KEY_MODEL));
        }
        if (v.isEmpty() && p.equals(props.getProvider())) {
            v = trimToEmpty(props.getModel());
        }
        // 同一个 Flash 型号在官方接口与 OpenCode Go 使用不同的请求 ID。
        boolean official = ProviderPreset.DEEPSEEK_ID.equals(p) || ("custom".equals(p)
            && customBaseUrl().matches("(?i)https://api[.]deepseek[.]com(?::443)?(?:/v1)?/?"));
        if (official && (v.isEmpty() || "deepseek-v4.1-flash".equalsIgnoreCase(v))) {
            return "deepseek-flash";
        }
        if (v.isEmpty() && "opencode-go".equals(p)) {
            return "deepseek-v4.1-flash";
        }
        return v;
    }

    public String modelOf(String providerId) {
        return trimToEmpty(get(modelKey(providerId)));
    }

    public String customBaseUrl() {
        if (usingFreeModel()) {
            return freeConfig.customBaseUrl();
        }
        String p = provider();
        String v = customBaseUrlOf(p);
        Long userId = LlmUserContext.get();
        if (!v.isBlank()) {
            return v;
        }
        if (userId == null) {
            v = trimToEmpty(configService.get(KEY_CUSTOM_BASE_URL));
            if (!v.isBlank()) {
                return v;
            }
            return trimToEmpty(props.getCustomBaseUrl());
        }
        return p.equals(props.getProvider()) ? trimToEmpty(props.getCustomBaseUrl()) : "";
    }

    public String customBaseUrlOf(String providerId) {
        return trimToEmpty(get(baseKey(providerId)));
    }

    public String apiKey() {
        if (usingFreeModel()) {
            String k = freeConfig.apiKey();
            if (k == null || k.isBlank()) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "平台免费模型未配置 API Key");
            }
            return k;
        }
        String p = provider();
        Long userId = LlmUserContext.get();
        // 有用户上下文时只认该用户自己的 Key，绝不回退全局 / 环境变量 / 旧版 Key。
        // 自定义地址可能是任意第三方服务，同样只认用户自己的地址和 Key。
        if (userId != null) {
            String encrypted = trimToEmpty(configService.get(userKey(userId, keyKey(p))));
            String own = decryptQuietly(encrypted);
            if (!encrypted.isEmpty() && own == null) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "当前账号保存的 " + p + " API Key 无法解密，请在「模型设置 → 模型连接」重新保存密钥");
            }
            if (own == null || own.isBlank()) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "请先在「我的 AI 模型」里填写你自己的 API Key");
            }
            if ("custom".equals(p)) {
                String ownBase = trimToEmpty(
                    configService.get(userKey(userId, baseKey(p))));
                if (ownBase.isBlank()) {
                    throw new LlmException(LlmException.Kind.PERMANENT,
                        "请先在「我的 AI 模型」里填写你自己的自定义接口地址");
                }
            }
            return own;
        }
        String plain = apiKeyOf(p);
        return plain != null ? plain : currentKey();
    }

    private String decryptQuietly(String enc) {
        if (enc == null || enc.isBlank()) {
            return null;
        }
        try {
            return crypto.decrypt(enc);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public String apiKeyOf(String providerId) {
        String enc = get(keyKey(providerId));
        if (enc == null || enc.isBlank()) {
            if (providerId.equals(provider())) {
                enc = get(KEY_API_KEY_ENC);
            }
            if (enc == null || enc.isBlank()) {
                return null;
            }
        }
        try {
            return crypto.decrypt(enc);
        } catch (RuntimeException e) {
            log.warn("库里的模型 API Key 解密失败（厂商 {}），回退：{}", providerId, e.getMessage());
            return null;
        }
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    public int contextWindow() {
        if (usingFreeModel()) {
            int explicit = freeConfig.contextWindow();
            if (explicit > 0) {
                return explicit;
            }
            Integer inferred = inferContextWindow(freeConfig.model());
            if (inferred != null) {
                return inferred;
            }
            int knownFree = ModelContextWindows.known(freeConfig.model());
            return knownFree > 0 ? knownFree : props.getContextWindow();
        }
        String explicit = trimToEmpty(get(ctxKey(provider())));
        if (!explicit.isBlank()) {
            try {
                int n = Integer.parseInt(explicit);
                if (n > 0) {
                    return n;
                }
            } catch (NumberFormatException ignored) {
                log.warn("上下文窗口配置不是数字（厂商 {}）：{}，改用推断值", provider(), explicit);
            }
        }
        Integer inferred = inferContextWindow(model());
        if (inferred != null) {
            return inferred;
        }
        // 模型名没带「128k」这类标记时，查已知规格表（DeepSeek / GLM / Kimi 等公开值），
        // 比直接掉到部署默认值更接近真实可用窗口。
        int known = ModelContextWindows.known(model());
        return known > 0 ? known : props.getContextWindow();
    }

    public int contextWindowOf(String providerId) {
        String v = trimToEmpty(get(ctxKey(providerId)));
        if (v.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(v));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static Integer inferContextWindow(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(?i)(?<![a-z0-9])(\\d+)\\s*([mk])(?![a-z0-9])")
            .matcher(modelName);
        if (m.find()) {
            try {
                int n = Integer.parseInt(m.group(1));
                int mul = "m".equalsIgnoreCase(m.group(2)) ? 1_048_576 : 1024;
                return n * mul;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public String effort() {
        if (usingFreeModel()) {
            return freeConfig.effort();
        }
        String v = trimToEmpty(get(effortKey(provider()))).toLowerCase();
        // 没配过就用默认档「中」，而不是「不传」：各厂商对缺省思考深度的
        // 处理不一致，统一成显式的中档，同一个问题在不同厂商上才可比。
        return EFFORTS.contains(v) ? v : ThinkingEffort.DEFAULT;
    }

    /**
     * 当前用户是否启用子代理团队。
     *
     * <p><b>默认关闭</b>：这是实验性能力，用户显式开启后模型才会拿到
     * spawn_subagents 工具。没有用户上下文（定时任务等）同样按关闭处理。
     */
    public boolean subagentsEnabled() {
        Long userId = LlmUserContext.get();
        if (userId == null) {
            return false;
        }
        String v = trimToEmpty(configService.get(
            com.aiops.config.SystemConfigService.userSubagentsKey(userId)));
        return "true".equalsIgnoreCase(v);
    }

    /** 子代理最多并行几个（1–8，默认 4）。 */
    public int subagentsMax() {
        return subagentInt("max", 1, 8, 4);
    }

    /** 递归层级：0 = 子代理不能再派子代理（默认），最多 2 层。 */
    public int subagentsDepth() {
        return subagentInt("depth", 0, 2, 0);
    }

    /** 每个子代理最多几轮（2–12，默认 4）。 */
    public int subagentsRounds() {
        return subagentInt("rounds", 2, 12, 4);
    }

    /** 子代理使用的模型；空 = 跟随主模型。 */
    public String subagentsModel() {
        return subagentPref("model");
    }

    /** 是否允许 Agent 在授权模型里自己给子代理挑模型。 */
    public boolean subagentsAutoModel() {
        return "true".equalsIgnoreCase(subagentPref("autoModel"));
    }

    /** Agent 可授权的模型白名单（最多 20 个，去重、保序）。 */
    public List<String> subagentsModels() {
        String raw = subagentPref("models");
        if (raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String m = part.trim();
            if (!m.isEmpty() && m.length() <= 120 && !out.contains(m)) {
                out.add(m);
            }
        }
        return out.size() > 20 ? List.copyOf(out.subList(0, 20)) : List.copyOf(out);
    }

    private int subagentInt(String name, int min, int max, int def) {
        try {
            int v = Integer.parseInt(subagentPref(name));
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private String subagentPref(String name) {
        Long userId = LlmUserContext.get();
        if (userId == null) {
            return "";
        }
        return trimToEmpty(configService.get(
            com.aiops.config.SystemConfigService.userSubagentsSettingKey(userId, name)));
    }

    public String effortOf(String providerId) {
        String v = trimToEmpty(get(effortKey(providerId))).toLowerCase();
        return EFFORTS.contains(v) ? v : ThinkingEffort.DEFAULT;
    }

    public boolean hasKey() {
        try {
            String k = apiKey();
            return k != null && !k.isBlank();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public String maskedKey() {
        try {
            return mask(apiKey());
        } catch (RuntimeException e) {
            return "";
        }
    }

    public String keySource() {
        if (usingFreeModel()) {
            return "free";
        }
        Long userId = LlmUserContext.get();
        if (userId != null) {
            String userEnc = configService.get(userKey(userId, keyKey(provider())));
            return (userEnc != null && !userEnc.isBlank()) ? "user" : "none";
        }

        String enc = get(keyKey(provider()));
        if (enc != null && !enc.isBlank()) {
            return "database";
        }

        String legacy = get(KEY_API_KEY_ENC);
        if (legacy != null && !legacy.isBlank()) {
            return "database";
        }
        try {
            String k = currentKey();
            return (k != null && !k.isBlank()) ? "environment" : "none";
        } catch (RuntimeException e) {
            return "none";
        }
    }

    /**
     * 当前是否在使用平台免费模型：仅普通用户、免费配置完整、且自己没有配过任何 Key。
     * 管理员与已有自备 Key 的用户永远走自己的配置。
     */
    public boolean usingFreeModel() {
        Long userId = LlmUserContext.get();
        if (userId == null || LlmUserContext.isAdmin()) {
            return false;
        }
        if (!freeConfig.enabled()) {
            return false;
        }
        return !hasAnyOwnKey(userId);
    }

    private boolean hasAnyOwnKey(Long userId) {
        for (ProviderPreset p : ProviderPreset.ALL) {
            String enc = configService.get(userKey(userId, keyKey(p.getId())));
            if (enc != null && !enc.isBlank()) {
                return true;
            }
        }
        return false;
    }

    public List<Map<String, Object>> providers() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProviderPreset p : ProviderPreset.ALL) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("displayName", p.getDisplayName());
            m.put("baseUrl", p.getBaseUrl() == null ? "" : p.getBaseUrl());
            m.put("usable", p.isUsable());
            m.put("note", p.getNote() == null ? "" : p.getNote());
            out.add(m);
        }
        return out;
    }

    public static class UpdateRequest {
        @Getter
        private final String provider;
        @Getter
        private final String model;
        @Getter
        private final String apiKey;
        @Getter
        private final String customBaseUrl;
        @Getter
        private final Integer contextWindow;
        @Getter
        private final String effort;

        public UpdateRequest(String provider, String model, String apiKey,
                             String customBaseUrl,
                             Integer contextWindow,
                             String effort) {
            this.provider = provider;
            this.model = model;
            this.apiKey = apiKey;
            this.customBaseUrl = customBaseUrl;
            this.contextWindow = contextWindow;
            this.effort = effort;
        }
    }

    @Transactional
    public void update(UpdateRequest req, String operator) {
        updateWithPrefix("", req, operator);
    }

    /** 只读取本人的同厂商密钥，临时查询不能借用平台凭据。 */
    LlmTargetContext.Target modelListTarget(Long userId, UpdateRequest req) {
        String provider = trimToEmpty(req.getProvider());
        if (ProviderPreset.byId(provider) == null) throw new BizException(400, "请选择有效厂商");
        String key = trimToEmpty(req.getApiKey());
        String base = "";
        if ("custom".equals(provider)) {
            base = trimToEmpty(req.getCustomBaseUrl());
            if (base.isEmpty()) throw new BizException(400, "请填写接口地址");
            if (key.isEmpty() && !base.equals(trimToEmpty(configService.get(userKey(userId, baseKey(provider)))))) {
                throw new BizException(400, "更换接口地址后，请重新输入 API Key");
            }
        }
        if (key.isEmpty()) key = trimToEmpty(decryptQuietly(configService.get(userKey(userId, keyKey(provider)))));
        if (key.isEmpty()) throw new BizException(400, "请填写个人 API Key");
        return new LlmTargetContext.Target(provider, "", key, base);
    }

    @Transactional
    public void updateForUser(Long userId, UpdateRequest req, String operator) {
        updateForUser(userId, false, req, operator);
    }

    @Transactional
    public void updateForUser(Long userId, boolean admin, UpdateRequest req, String operator) {
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, admin);
        try {
            String target = trimToEmpty(req.getProvider());
            if (target.isEmpty()) {
                target = provider();
            }
            if ("custom".equals(target)) {
                // 按「保存后的最终值」校验：本次没填时沿用用户已保存的值
                String existingBase = trimToEmpty(
                    configService.get(userKey(userId, baseKey("custom"))));
                String finalBase = req.getCustomBaseUrl() != null
                    ? req.getCustomBaseUrl().trim() : existingBase;
                String existingKeyEnc = configService.get(userKey(userId, keyKey("custom")));
                String finalKey = req.getApiKey() != null && !req.getApiKey().isBlank()
                    ? req.getApiKey().trim() : decryptQuietly(existingKeyEnc);
                if (finalBase.isBlank()) {
                    throw new BizException(400, "使用自定义接口地址时，必须填写你自己的接口地址");
                }
                if (finalKey == null || finalKey.isBlank()) {
                    throw new BizException(400, "使用自定义接口地址时，必须填写你自己的 API Key");
                }
            }
            updateWithPrefix(userKeyPrefix(userId), req, operator);
        } finally {
            LlmUserContext.restore(prev);
        }
    }

    private void updateWithPrefix(String prefix, UpdateRequest req, String operator) {
        Map<String, String> values = new LinkedHashMap<>();

        String target = req.getProvider();
        if (target != null && !target.isBlank()) {
            if (ProviderPreset.byId(target) == null) {
                throw new BizException(400, "未知的厂商：" + target);
            }
            values.put(prefixed(prefix, KEY_PROVIDER), target);
        } else {
            target = provider();
        }

        // 个人配置每次都写入实际生效的厂商：只填模型/Key 首次保存后，
        // 重新加载也能按这个键把表单回填回来。
        if (prefix != null && !prefix.isEmpty()) {
            values.put(prefixed(prefix, KEY_PROVIDER), target);
        }

        if (req.getModel() != null) {
            values.put(prefixed(prefix, modelKey(target)), req.getModel().trim());
        }

        if (req.getCustomBaseUrl() != null) {
            String base = req.getCustomBaseUrl().trim();
            // 保存时就拦住内网/元数据地址，而不是等到真正调用才报错
            if ("custom".equals(target) && !base.isEmpty()) {
                HostAddressGuard.assertLlmUrlAllowedLenient(base, props.isAllowInsecureBaseUrl());
            }
            values.put(prefixed(prefix, baseKey(target)), base);
        }

        if (req.getEffort() != null) {
            String e = req.getEffort().trim().toLowerCase();
            if (!EFFORTS.contains(e)) {
                throw new BizException(400, "不支持的思考强度：" + req.getEffort()
                    + "（可选：" + ThinkingEffort.options() + "）");
            }
            values.put(prefixed(prefix, effortKey(target)), e);
        }

        if (req.getContextWindow() != null) {
            values.put(prefixed(prefix, ctxKey(target)), req.getContextWindow() > 0
                ? String.valueOf(req.getContextWindow()) : "");
        }

        if (req.getApiKey() != null && !req.getApiKey().isBlank()) {
            String key = req.getApiKey().trim();
            values.put(prefixed(prefix, keyKey(target)), crypto.encrypt(key));
            log.info("{} 更新了厂商 {} 的 API Key（已加密入库）", operator, target);
        }

        if (values.isEmpty()) {
            return;
        }
        configService.setAll(values);
        log.info("{} 更新了模型配置（厂商 {}）：{}", operator, target, values.keySet());
    }

    @Transactional
    public void clearKeyForUser(Long userId, boolean admin, String providerId, String operator) {
        String target = trimToEmpty(providerId);
        if (ProviderPreset.byId(target) == null) {
            throw new BizException(400, "请先确认要清除密钥的模型厂商");
        }
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, admin);
        try {
            if (!target.equals(provider())) {
                throw new BizException(409, "当前模型厂商已变更，请刷新后重新确认");
            }
            configService.set(userKey(userId, keyKey(target)), "");
            // 有地址无 Key 会停在不可用状态：自定义渠道下把用户自己的地址一起清掉
            if ("custom".equals(target)) {
                configService.set(userKey(userId, baseKey("custom")), "");
            }
        } finally {
            LlmUserContext.restore(prev);
        }
        log.warn("{} 清除了自己的模型 API Key", operator);
    }

    /** 管理员是否还有旧版全局 Key 可导入（临时清空上下文，按全局视角判断）。 */
    public boolean hasGlobalKey() {
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.clear();
        try {
            return hasKey();
        } finally {
            LlmUserContext.restore(prev);
        }
    }

    /** 把当前生效的全局模型配置复制一份给指定用户，Key 加密入库。 */
    @Transactional
    public void importGlobalForUser(Long userId, String operator) {
        if (hasAnyUserConfig(userId)) {
            throw new BizException(400, "你已配置自己的模型，请先清空后再导入");
        }
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.clear();
        String provider;
        String model;
        String base;
        int ctx;
        String effort;
        String key;
        try {
            provider = provider();
            model = model();
            base = customBaseUrl();
            ctx = contextWindow();
            effort = effort();
            key = hasKey() ? apiKey() : null;
        } finally {
            LlmUserContext.restore(prev);
        }
        if (key == null || key.isBlank()) {
            throw new BizException(400, "没有可导入的全局模型配置");
        }

        Map<String, String> values = new LinkedHashMap<>();
        values.put(userKey(userId, KEY_PROVIDER), provider);
        values.put(userKey(userId, modelKey(provider)), model);
        values.put(userKey(userId, baseKey(provider)), base);
        values.put(userKey(userId, ctxKey(provider)), ctx > 0 ? String.valueOf(ctx) : "");
        values.put(userKey(userId, effortKey(provider)), effort);
        values.put(userKey(userId, keyKey(provider)), crypto.encrypt(key));
        configService.setAll(values);
        // 全局凭据只能被导入一次，避免多个管理员反复复制同一份 Key
        configService.set(keyKey(provider), "");
        configService.set(KEY_API_KEY_ENC, "");
        log.warn("{} 把旧全局配置导入到自己的配置（用户 {}）", operator, userId);
    }

    /** 该用户是否已经有任何个人模型配置（厂商或任一 Key/模型/地址）。 */
    private boolean hasAnyUserConfig(Long userId) {
        if (!trimToEmpty(configService.get(userKey(userId, KEY_PROVIDER))).isBlank()) {
            return true;
        }
        for (ProviderPreset p : ProviderPreset.ALL) {
            if (!trimToEmpty(configService.get(userKey(userId, modelKey(p.getId())))).isBlank()
                || !trimToEmpty(configService.get(userKey(userId, keyKey(p.getId())))).isBlank()
                || !trimToEmpty(configService.get(userKey(userId, baseKey(p.getId())))).isBlank()) {
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> snapshotForUser(Long userId) {
        return snapshotForUser(userId, false);
    }

    public Map<String, Object> snapshotForUser(Long userId, boolean admin) {
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, admin);
        try {
            Map<String, Object> m = snapshot();
            m.put("webSearchMasterEnabled", webSearchAllowedByEdition());
            m.put("webSearchPreference", "true".equalsIgnoreCase(configService.get(userKey(userId, KEY_WEB_SEARCH))));
            m.put("webSearchTeams", searchPolicy.forUser(userId, admin));
            m.put("webSearchPlatformAdmin", admin && !configService.personalMode());
            if (usingFreeModel()) {
                // 平台免费 Key 属于管理员配置，普通用户只应有「可用」状态，
                // 不应看到平台 Key 掩码（hasKey 保留 true 表示有可用 Key）；
                // 搜索 Key 是用户自己填的，掩码仍由 webSearchApiKey() 正常给出。
                m.put("maskedKey", "");
            }

            SavedConfig own = savedConfig(userId);
            m.put("savedByUser", own.byUser());
            m.put("userConfigured", own.configured());
            m.put("freeModel", freeModelStatus());
            return m;
        } finally {
            LlmUserContext.restore(prev);
        }
    }

    /** 用户自己保存的值（不含全局回退）；前端据此区分「已保存」和「当前生效」。 */
    private record SavedConfig(Map<String, Object> byUser, boolean configured) {
    }

    private SavedConfig savedConfig(Long userId) {
        String ownProvider = trimToEmpty(
            configService.get(userKey(userId, KEY_PROVIDER)));
        boolean configured = !ownProvider.isEmpty();
        Map<String, Object> saved = new LinkedHashMap<>();
        for (ProviderPreset p : ProviderPreset.ALL) {
            Map<String, Object> item = new LinkedHashMap<>();
            String model = trimToEmpty(configService.get(
                userKey(userId, modelKey(p.getId()))));
            String base = trimToEmpty(configService.get(
                userKey(userId, baseKey(p.getId()))));
            String encrypted = trimToEmpty(configService.get(userKey(userId, keyKey(p.getId()))));
            String key = decryptQuietly(encrypted);
            item.put("keyUnreadable", !encrypted.isEmpty() && key == null);
            int ctx = parseIntOrZero(configService.get(
                userKey(userId, ctxKey(p.getId()))));
            String effort = trimToEmpty(configService.get(
                userKey(userId, effortKey(p.getId())))).toLowerCase();
            if (!EFFORTS.contains(effort)) {
                effort = "";
            }

            item.put("model", model);
            item.put("customBaseUrl", base);
            item.put("hasKey", key != null && !key.isBlank());
            item.put("maskedKey", mask(key));
            item.put("contextWindow", ctx);
            item.put("effort", effort);
            saved.put(p.getId(), item);

            if (!model.isEmpty() || !base.isEmpty()
                || (key != null && !key.isBlank()) || ctx > 0 || !effort.isEmpty()) {
                configured = true;
            }
        }

        Map<String, Object> byUser = new LinkedHashMap<>();
        byUser.put("provider", ownProvider);
        byUser.put("saved", saved);
        return new SavedConfig(byUser, configured);
    }

    /** 平台免费模型的展示快照；与用户自己保存的配置分开。 */
    private Map<String, Object> freeModelStatus() {
        Map<String, Object> free = new LinkedHashMap<>();
        free.put("available", freeConfig.enabled());
        free.put("provider", freeConfig.provider());
        free.put("model", freeConfig.model());
        free.put("usingFree", usingFreeModel());
        free.put("dailyRequests", freeConfig.dailyRequests());
        free.put("dailyTokens", freeConfig.dailyTokens());
        free.put("ratePerMinute", freeConfig.ratePerMinute());
        return free;
    }

    /** 清空该用户的全部模型配置，之后不再有任何可用的 Key。 */
    @Transactional
    public void resetForUser(Long userId, String operator) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(userKey(userId, KEY_PROVIDER), "");
        for (ProviderPreset p : ProviderPreset.ALL) {
            values.put(userKey(userId, modelKey(p.getId())), "");
            values.put(userKey(userId, keyKey(p.getId())), "");
            values.put(userKey(userId, baseKey(p.getId())), "");
            values.put(userKey(userId, ctxKey(p.getId())), "");
            values.put(userKey(userId, effortKey(p.getId())), "");
        }
        configService.setAll(values);
        log.warn("{} 清空了自己的模型配置", operator);
    }

    /**
     * 只清空该用户在某个厂商下的配置（Key / 模型 / 地址 / 窗口 / 强度），其它厂商原样保留。
     *
     * <p>清的恰好是当前生效厂商时，连同当前厂商指针一起清掉，让调用方退回部署默认厂商，
     * 而不是停在一个「已无密钥」的厂商上。厂商未知时直接拒绝，绝不退化成清空全部。
     */
    @Transactional
    public void resetProviderForUser(Long userId, String providerId, String operator) {
        String target = trimToEmpty(providerId);
        if (ProviderPreset.byId(target) == null) {
            throw new BizException(400, "未知的厂商：" + target);
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put(userKey(userId, modelKey(target)), "");
        values.put(userKey(userId, keyKey(target)), "");
        values.put(userKey(userId, baseKey(target)), "");
        values.put(userKey(userId, ctxKey(target)), "");
        values.put(userKey(userId, effortKey(target)), "");
        boolean active = target.equals(trimToEmpty(configService.get(userKey(userId, KEY_PROVIDER))));
        if (active) {
            values.put(userKey(userId, KEY_PROVIDER), "");
        }
        configService.setAll(values);
        log.warn("{} 清空了自己在厂商 {} 下的模型配置{}", operator, target,
            active ? "，当前厂商退回部署默认" : "");
    }

    private static int parseIntOrZero(String v) {
        try {
            return Math.max(0, Integer.parseInt(trimToEmpty(v)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Transactional
    public void clearKey(String operator) {
        configService.set(keyKey(provider()), "");
        if (provider().equals(props.getProvider())) {
            configService.set(KEY_API_KEY_ENC, "");
        }
        log.warn("{} 清除了厂商 {} 保存的 API Key", operator, provider());
    }

    /** 语音识别只使用当前账号明确保存的 DeepSeek 密钥，与对话模型厂商独立。 */
    String speechKey(Long userId) {
        String key = decryptQuietly(configService.get(userSearchKey(userId, ProviderPreset.DEEPSEEK_ID)));
        return key == null || key.isBlank()
            ? decryptQuietly(configService.get(userKey(userId, keyKey(ProviderPreset.DEEPSEEK_ID)))) : key;
    }

    boolean speechEnabled(Long userId) {
        return "true".equals(configService.get(userKey(userId, "speech_enabled")));
    }

    public boolean isSpeechEnabled(Long userId) {
        return userId != null && speechEnabled(userId);
    }

    public String transcribeAudioForUser(Long userId, byte[] audioBytes, String filename) {
        if (!isSpeechEnabled(userId)) throw new BizException(403, "请先在模型设置中开启语音输入");
        return DeepSeekSpeech.transcribeBytes(audioBytes, filename, speechKey(userId));
    }

    @Transactional
    public void configureSpeech(Long userId, boolean enabled, String apiKey) {
        String supplied = trimToEmpty(apiKey);
        Map<String, String> values = new LinkedHashMap<>();
        if (!supplied.isEmpty()) {
            values.put(userSearchKey(userId, ProviderPreset.DEEPSEEK_ID), crypto.encrypt(supplied));
        } else if (enabled && trimToEmpty(speechKey(userId)).isEmpty()) {
            throw new BizException(400, "请先填写个人 DeepSeek API Key");
        }
        values.put(userKey(userId, "speech_enabled"), Boolean.toString(enabled));
        configService.setAll(values);
    }

    /**
     * 联网检索用的 DeepSeek 密钥 —— 与当前选用的模型渠道无关。
     *
     * <p>搜索接口是 DeepSeek 独有能力：无论用户在用什么模型，检索都必须借 DeepSeek 的密钥。
     * 优先取用户单独保存的搜索 Key；没有时退到用户自己的 DeepSeek 模型 Key；
     * 自定义渠道指向 api.deepseek.com 时再退回当前渠道的 Key。
     */
    private static void checkSearchKey(String key) {
        if (key == null || key.isBlank() || key.length() > 2048) throw new BizException(400,"请填写有效的搜索密钥（最多 2048 字符）");
    }

    @Transactional
    public void clearUserSearchKey(Long userId) {
        configService.set(userSearchKey(userId, ProviderPreset.DEEPSEEK_ID), "");
        configService.set(userKey(userId, "search_key_cleared"), "true");
        configService.set(userKey(userId, KEY_WEB_SEARCH), "false");
    }

    public String webSearchApiKey() {
        Long userId = LlmUserContext.get();
        if (userId != null && "true".equals(configService.get(userKey(userId, "search_key_cleared")))) return null;
        if (userId != null) {
            String k = decryptQuietly(configService.get(
                userSearchKey(userId, ProviderPreset.DEEPSEEK_ID)));
            if (k != null && !k.isBlank()) {
                return k;
            }
            // 兼容「模型本来就是 DeepSeek」的用户：模型 Key 可以直接用于搜索
            k = decryptQuietly(configService.get(
                userKey(userId, keyKey(ProviderPreset.DEEPSEEK_ID))));
            if (k != null && !k.isBlank()) {
                return k;
            }
            if (usingFreeModel()) {
                // 平台免费模型不包含联网检索：不把平台 Key 借给搜索接口
                return null;
            }
            if (usesDeepSeekCustomEndpoint()) {
                return apiKey();
            }
            return null;
        }
        String explicit = decryptQuietly(configService.get(SEARCH_CREDENTIAL));
        if (explicit != null && !explicit.isBlank()) return explicit;
        String k = apiKeyOf(ProviderPreset.DEEPSEEK_ID);
        if (k != null && !k.isBlank()) {
            return k;
        }
        if (usesDeepSeekCustomEndpoint()) {
            return apiKey();
        }
        return null;
    }

    private boolean usesDeepSeekCustomEndpoint() {
        if (!"custom".equals(provider())) return false;
        try {
            URI uri = URI.create(customBaseUrl());
            return "https".equalsIgnoreCase(uri.getScheme()) && DEEPSEEK_API_HOST.equalsIgnoreCase(uri.getHost())
                && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 有可用的 DeepSeek 搜索密钥才算具备开启条件 */
    public boolean webSearchSupported() {
        try {
            String k = webSearchApiKey();
            return k != null && !k.isBlank();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean webSearchEnabled() {
        if (!webSearchSupported()) {
            return false;
        }
        Long userId = LlmUserContext.get();
        if (userId != null) {
            return webSearchAllowedByEdition()
                && "true".equalsIgnoreCase(configService.get(userKey(userId, KEY_WEB_SEARCH)));
        }
        return "true".equalsIgnoreCase(configService.get(KEY_WEB_SEARCH));
    }

    public boolean webSearchEnabledForTargets(Long hostId, java.util.Set<Long> scope) {
        Long userId = LlmUserContext.get();
        if (userId == null) return (hostId == null && (scope == null || scope.isEmpty())) && webSearchEnabled();
        if (configService.personalMode()) return webSearchEnabled();
        return "true".equalsIgnoreCase(configService.get(userKey(userId, KEY_WEB_SEARCH)))
                && webSearchSupported() && searchPolicy.allowsTargets(userId, hostId, scope);
    }

    public void updateTeamSearch(long teamId, TeamSearchPolicy.TeamMode mode, long userId, boolean admin) {
        searchPolicy.update(teamId, mode, userId, admin);
    }

    @Transactional
    public void delegateSearchToTeams(String operator) {
        configService.set(KEY_WEB_SEARCH, "");
        log.info("{} 将联网检索权限交由各组管理", operator);
    }

    public boolean webSearchRawEnabled() {
        return "true".equalsIgnoreCase(configService.get(KEY_WEB_SEARCH));
    }

    public boolean webSearchAllowedByEdition() {
        return configService.personalMode() || webSearchRawEnabled();
    }

    /** 普通用户自己的联网检索开关（还需管理员总开关打开）。 */
    @Transactional
    public void setWebSearchEnabledForUser(Long userId, boolean enabled, String operator) {
        LlmUserContext.Identity prev = LlmUserContext.current();
        LlmUserContext.set(userId, false);
        try {
            if (enabled && !webSearchSupported()) {
                throw new BizException(400, "请先在模型设置中保存个人 DeepSeek API Key，才能启用智能搜索");
            }
            configService.set(userKey(userId, KEY_WEB_SEARCH), enabled ? "true" : "false");
        } finally {
            LlmUserContext.restore(prev);
        }
        log.info("{} 设置了自己的联网检索开关：{}", operator, enabled);
    }

    /** 保存用户自己的 DeepSeek 搜索 Key（不影响当前模型厂商）。 */
    @Transactional
    public void setWebSearchApiKeyForUser(Long userId, String key, String operator) {
        if (key == null || key.isBlank()) {
            throw new BizException(400, "搜索 Key 不能为空");
        }
        checkSearchKey(key);
        configService.set(userKey(userId, "search_key_cleared"), "");
        configService.set(userSearchKey(userId, ProviderPreset.DEEPSEEK_ID),
            crypto.encrypt(key.trim()));
        log.info("{} 保存了自己的 DeepSeek 搜索 Key（已加密）", operator);
    }

    /** 全局功能总闸：不校验 Key，实际能否检索由各用户自己的 DeepSeek Key 决定。 */
    @Transactional
    public void setWebSearchEnabled(boolean enabled) {
        configService.set(KEY_WEB_SEARCH, enabled ? "true" : "false");
    }

    /** 单独保存 DeepSeek 搜索密钥，不改动当前模型厂商 */
    @Transactional
    public void setWebSearchApiKey(String key) {
        checkSearchKey(key);
        configService.set(SEARCH_CREDENTIAL, crypto.encrypt(key.trim()));
    }

    /** DeepSeek 搜索密钥的脱敏回显 */
    public String webSearchMaskedKey() {
        try {
            return mask(webSearchApiKey());
        } catch (RuntimeException e) {
            return "";
        }
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", provider());
        m.put("model", model());
        m.put("customBaseUrl", customBaseUrl());

        m.put("contextWindow", contextWindow());
        m.put("effort", effort());
        Map<String, Object> efforts = new LinkedHashMap<>();
        for (ProviderPreset p : ProviderPreset.ALL) {
            efforts.put(p.getId(), effortOf(p.getId()));
        }
        m.put("efforts", efforts);

        Map<String, Object> ctxs = new LinkedHashMap<>();
        for (ProviderPreset p : ProviderPreset.ALL) {
            ctxs.put(p.getId(), contextWindowOf(p.getId()));
        }
        m.put("contextWindows", ctxs);
        m.put("hasKey", hasKey());
        m.put("maskedKey", maskedKey());
        m.put("keySource", keySource());
        m.put("webSearchSupported", webSearchSupported());
        m.put("webSearchEnabled", webSearchEnabled());
        m.put("webSearchRawEnabled", webSearchRawEnabled());
        m.put("webSearchPlatformMode", searchPolicy.platformMode());
        m.put("webSearchMaskedKey", webSearchMaskedKey());

        Map<String, Object> saved = new LinkedHashMap<>();
        for (ProviderPreset p : ProviderPreset.ALL) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("model", modelOf(p.getId()));
            item.put("customBaseUrl", customBaseUrlOf(p.getId()));
            String key = apiKeyOf(p.getId());
            item.put("hasKey", key != null && !key.isBlank());
            item.put("maskedKey", mask(key));
            saved.put(p.getId(), item);
        }
        m.put("saved", saved);
        return m;
    }

    private static String mask(String k) {
        if (k == null || k.isBlank()) {
            return "";
        }
        if (k.length() <= 12) {
            return "****";
        }
        return k.substring(0, 6) + "****" + k.substring(k.length() - 4);
    }

    /** 内置的大模型厂商预设（接口地址、文档地址、备注）。 */
    public static class ProviderPreset {
        public static final String DEEPSEEK_ID = "deepseek";
        @Getter
        private final String id;
        @Getter
        private final String displayName;
        @Getter
        private final String baseUrl;
        @Getter
        private final String docsUrl;
        @Getter
        private final boolean builtIn;
        @Getter
        private final String note;
        @Getter
        private final Map<String, String> extraHeaders;

        public ProviderPreset(String id, String displayName, String baseUrl, String docsUrl,
                              boolean builtIn, String note, Map<String, String> extraHeaders) {
            this.id = id;
            this.displayName = displayName;
            this.baseUrl = baseUrl;
            this.docsUrl = docsUrl;
            this.builtIn = builtIn;
            this.note = note;
            this.extraHeaders = extraHeaders == null ? Map.of() : Map.copyOf(extraHeaders);
        }

        private static ProviderPreset preset(String id, String name, String baseUrl,
                                             String docsUrl, String note) {
            return new ProviderPreset(id, name, baseUrl, docsUrl, true, note, Map.of());
        }

        public static final List<ProviderPreset> ALL = List.of(
            preset("deepseek", "DeepSeek",
                "https://api.deepseek.com",
                "https://api-docs.deepseek.com/",
                "注意 base_url 不含 /v1，OpenAI SDK 与本项目都按此写法"),
            preset("bailian", "阿里云百炼",
                "https://dashscope.aliyuncs.com/compatible-mode/v1",
                "https://help.aliyun.com/zh/model-studio/base-url",
                "默认使用北京地域 DashScope 兼容入口。业务空间专属域名和其他地域请使用自定义 OpenAI 兼容。"),
            preset("mimo", "小米 MiMo",
                "https://api.xiaomimimo.com/v1",
                "https://mimo.mi.com/platform/docs/integration/tools-overview",
                "使用小米 MiMo 开放平台的 OpenAI 兼容接口。"),
            preset("kimi", "Kimi",
                "https://api.moonshot.cn/v1",
                "https://platform.moonshot.cn/docs/overview",
                "月之暗面 Kimi 国内站。国际站请使用自定义 OpenAI 兼容。"),
            preset("minimax", "MiniMax",
                "https://api.minimaxi.com/v1",
                "https://platform.minimaxi.com/document/guides/chat",
                "国内站。海外站为 https://api.minimax.io/v1，需通过自定义渠道添加"),
            preset("volcengine", "火山方舟",
                "https://ark.cn-beijing.volces.com/api/v3",
                "https://www.volcengine.com/docs/82379",
                "模型标识可以填接入点 ID 或模型 ID，例如 ep-xxx、doubao-xxx"),
            preset("zhipu", "GLM 智谱",
                "https://open.bigmodel.cn/api/paas/v4",
                "https://open.bigmodel.cn/dev/api",
                null),
            new ProviderPreset("opencode-go", "OpenCode Go",
                "https://opencode.ai/inference/go/openai/v1",
                "https://opencode.ai/docs/console/go/",
                true,
                "通过 OpenAI 兼容接口使用 Go 订阅支持的模型。",
                Map.of("x-opencode-session", "aiops-{random}")),
            preset("gemini", "Google Gemini",
                "https://generativelanguage.googleapis.com/v1beta/openai",
                "https://ai.google.dev/gemini-api/docs/openai",
                "Google AI Studio 的 Gemini API，使用 OpenAI 兼容接口。"),
            preset("openai", "OpenAI",
                "https://api.openai.com/v1",
                "https://developers.openai.com/api/docs/",
                "OpenAI 官方 API，使用支持 Chat Completions 的模型。"),
            preset("grok", "Grok · xAI",
                "https://api.x.ai/v1",
                "https://docs.x.ai/developers/quickstart",
                "使用 xAI 开发者 API Key，选择支持对话的 Grok 模型。"),
            preset("custom", "自定义 OpenAI 兼容",
                null,
                null,
                "任何兼容 OpenAI 协议的服务都可以填在这里")
        );

        public static ProviderPreset byId(String id) {
            for (int i = 0; i < ALL.size(); i++) {
                ProviderPreset p = ALL.get(i);
                if (p.getId().equals(id)) {
                    return p;
                }
            }
            return null;
        }

        public boolean isUsable() {
            return baseUrl != null && !baseUrl.isBlank();
        }
    }
}
