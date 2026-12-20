package com.aiops.llm;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostAddressGuard;
import com.aiops.security.SecurityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 平台免费模型的配置读写：普通用户没有自己的 API Key 时使用这份配置。
 *
 * <p>Key 与用户的 Key 一样加密入库，接口只回显掩码；日志绝不打印明文。
 */
@Service
public class FreeModelConfigService {
    private static final Logger log = LoggerFactory.getLogger(FreeModelConfigService.class);

    public static final String KEY_ENABLED = "free.llm.enabled";
    public static final String KEY_PROVIDER = "free.llm.provider";
    public static final String KEY_DAILY_REQUESTS = "free.llm.daily_requests";
    public static final String KEY_DAILY_TOKENS = "free.llm.daily_tokens";
    public static final String KEY_RATE_PER_MINUTE = "free.llm.rate_per_minute";

    static String modelKey(String providerId) {
        return "free.llm.model." + providerId;
    }

    static String baseKey(String providerId) {
        return "free.llm.base." + providerId;
    }

    static String keyKey(String providerId) {
        return "free.llm.key." + providerId;
    }

    static String ctxKey(String providerId) {
        return "free.llm.ctx." + providerId;
    }

    static String effortKey(String providerId) {
        return "free.llm.effort." + providerId;
    }

    private static final Set<String> EFFORTS = Set.of("", "low", "medium", "high", "max");

    private final SystemConfigService configService;
    private final SecurityService crypto;
    private final AppProperties.Llm props;

    public FreeModelConfigService(SystemConfigService configService, SecurityService crypto,
                                  AppProperties.Llm props) {
        this.configService = configService;
        this.crypto = crypto;
        this.props = props;
    }

    /** 配置里的开关原值；即使填了完全不完整也返回 true。 */
    public boolean rawEnabled() {
        return "true".equalsIgnoreCase(trimToEmpty(configService.get(KEY_ENABLED)));
    }

    /** 厂商、模型、Key 与三项限额是否齐全。 */
    public boolean configured() {
        String p = provider();
        String key = apiKey();
        return !p.isEmpty()
            && !model().isEmpty()
            && key != null && !key.isBlank()
            && (!"custom".equals(p) || !customBaseUrl().isEmpty())
            && dailyRequests() > 0
            && dailyTokens() > 0
            && ratePerMinute() > 0;
    }

    /** 开关打开且配置完整，才算真正可用。 */
    public boolean enabled() {
        return rawEnabled() && configured();
    }

    public String provider() {
        return trimToEmpty(configService.get(KEY_PROVIDER));
    }

    public String model() {
        return trimToEmpty(configService.get(modelKey(provider())));
    }

    public String customBaseUrl() {
        return trimToEmpty(configService.get(baseKey(provider())));
    }

    /** 解密后的免费 Key；未配置或解密失败返回 null。 */
    public String apiKey() {
        String enc = configService.get(keyKey(provider()));
        if (enc == null || enc.isBlank()) {
            return null;
        }
        try {
            return crypto.decrypt(enc);
        } catch (RuntimeException e) {
            log.warn("免费模型 API Key 解密失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 某个厂商的免费 Key（不限当前选中的厂商）。
     *
     * <p>语音识别固定用 MiniMax，而平台的免费对话模型未必是 MiniMax ——
     * 这时也要能取到 MiniMax 那把 Key。
     */
    public String apiKeyOf(String providerId) {
        String enc = configService.get(keyKey(providerId));
        if (enc == null || enc.isBlank()) {
            return null;
        }
        try {
            return crypto.decrypt(enc);
        } catch (RuntimeException e) {
            log.warn("免费模型 API Key 解密失败（厂商 {}）：{}", providerId, e.getMessage());
            return null;
        }
    }

    public String maskedKey() {
        return mask(apiKey());
    }

    /** 某个厂商已保存的模型名；没有就回空串。 */
    public String modelOf(String providerId) {
        return trimToEmpty(configService.get(modelKey(providerId)));
    }

    /** 某个厂商已保存的接口地址（只有自定义渠道会有）；没有就回空串。 */
    public String baseUrlOf(String providerId) {
        return trimToEmpty(configService.get(baseKey(providerId)));
    }

    /**
     * 每个厂商各自存着的配置（只回掩码、不回明文），供后台切换厂商时回填。
     *
     * <p>模型、地址、Key 都是按厂商分开存的（{@code free.llm.model.<id>} 等），
     * 但只有当前选中的厂商会出现在 {@link #snapshot()} 里；换厂商时表单要靠这份映射
     * 才能显示「那个厂商已保存的 Key」，否则会一直沿用上一个厂商的掩码。
     */
    public Map<String, Object> savedByProvider() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            out.put(p.getId(), savedEntry(p.getId()));
        }
        out.put("custom", savedEntry("custom"));
        return out;
    }

    private Map<String, Object> savedEntry(String providerId) {
        String model = trimToEmpty(configService.get(modelKey(providerId)));
        String masked = mask(apiKeyOf(providerId));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("model", model);
        m.put("customBaseUrl", trimToEmpty(configService.get(baseKey(providerId))));
        m.put("maskedKey", masked);
        m.put("configured", !model.isEmpty() && !masked.isEmpty());
        return m;
    }

    public int contextWindow() {
        return parseIntOrZero(configService.get(ctxKey(provider())));
    }

    public String effort() {
        String v = trimToEmpty(configService.get(effortKey(provider()))).toLowerCase();
        // 与个人模型配置保持一致：没配过就用默认档「中」
        return EFFORTS.contains(v) ? v : ThinkingEffort.DEFAULT;
    }

    public int dailyRequests() {
        return parseIntOrZero(configService.get(KEY_DAILY_REQUESTS));
    }

    public long dailyTokens() {
        return parseLongOrZero(configService.get(KEY_DAILY_TOKENS));
    }

    public int ratePerMinute() {
        return parseIntOrZero(configService.get(KEY_RATE_PER_MINUTE));
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled());
        m.put("configured", configured());
        m.put("provider", provider());
        m.put("model", model());
        m.put("customBaseUrl", customBaseUrl());
        m.put("maskedKey", maskedKey());
        m.put("dailyRequests", dailyRequests());
        m.put("dailyTokens", dailyTokens());
        m.put("ratePerMinute", ratePerMinute());
        return m;
    }

    /** 保存配置。启用时按「保存后的最终值」校验，不完整直接 400。 */
    @Transactional
    public void update(UpdateRequest req, String operator) {
        if (req == null) {
            throw new BizException(400, "缺少配置内容");
        }

        String target = provider();
        String currentProvider = target;
        String reqProvider = req.getProvider() == null ? null : req.getProvider().trim();
        if (reqProvider != null && !reqProvider.isEmpty()) {
            if (LlmConfigService.ProviderPreset.byId(reqProvider) == null) {
                throw new BizException(400, "未知的厂商：" + reqProvider);
            }
            target = reqProvider;
        }

        // 切换厂商时，空串代表“沿用该厂商已经存好的值”，防止开关关闭时把旧配置覆盖成空；
        // 同一厂商下清空输入框仍照常写空串，保留显式清除的能力（Key 一直是这个策略）。
        boolean switching = reqProvider != null && !reqProvider.isEmpty()
            && !reqProvider.equals(currentProvider);
        boolean blankModel = req.getModel() != null && req.getModel().trim().isEmpty();
        boolean writeModel = req.getModel() != null && !(blankModel && switching);
        String finalModel = writeModel
            ? req.getModel().trim() : trimToEmpty(configService.get(modelKey(target)));
        boolean blankBase = req.getCustomBaseUrl() != null
            && req.getCustomBaseUrl().trim().isEmpty();
        boolean writeBase = req.getCustomBaseUrl() != null && !(blankBase && switching);
        String finalBase = writeBase
            ? req.getCustomBaseUrl().trim() : trimToEmpty(configService.get(baseKey(target)));
        String finalKey = req.getApiKey() != null && !req.getApiKey().isBlank()
            ? req.getApiKey().trim() : decryptQuietly(configService.get(keyKey(target)));
        Integer ctxValue = req.getContextWindow() != null
            ? Math.max(0, req.getContextWindow()) : contextWindowOf(target);
        String effortValue = req.getEffort() != null
            ? req.getEffort().trim().toLowerCase() : trimToEmpty(
                configService.get(effortKey(target))).toLowerCase();
        if (req.getEffort() != null && !EFFORTS.contains(effortValue)) {
            throw new BizException(400, "不支持的思考强度：" + req.getEffort()
                + "（可选：" + ThinkingEffort.options() + "）");
        }
        int finalRequests = req.getDailyRequests() != null
            ? Math.max(0, req.getDailyRequests()) : dailyRequests();
        long finalTokens = req.getDailyTokens() != null
            ? Math.max(0L, req.getDailyTokens()) : dailyTokens();
        int finalRate = req.getRatePerMinute() != null
            ? Math.max(0, req.getRatePerMinute()) : ratePerMinute();

        Map<String, String> values = new LinkedHashMap<>();
        if (reqProvider != null && !reqProvider.isEmpty()) {
            values.put(KEY_PROVIDER, target);
        }
        if (writeModel) {
            values.put(modelKey(target), finalModel);
        }
        if ("custom".equals(target)) {
            if (writeBase) {
                if (!finalBase.isEmpty()) {
                    HostAddressGuard.assertLlmUrlAllowedLenient(
                        finalBase, props.isAllowInsecureBaseUrl());
                }
                values.put(baseKey(target), finalBase);
            }
        } else {
            // 非自定义厂商不使用 base；清掉历史遗留值，避免切厂商后串用旧地址
            values.put(baseKey(target), "");
        }
        if (req.getEffort() != null) {
            values.put(effortKey(target), effortValue);
        }
        if (req.getContextWindow() != null) {
            values.put(ctxKey(target), ctxValue > 0 ? String.valueOf(ctxValue) : "");
        }
        if (req.getApiKey() != null && !req.getApiKey().isBlank()) {
            values.put(keyKey(target), crypto.encrypt(finalKey));
        }
        if (req.getDailyRequests() != null) {
            values.put(KEY_DAILY_REQUESTS, String.valueOf(finalRequests));
        }
        if (req.getDailyTokens() != null) {
            values.put(KEY_DAILY_TOKENS, String.valueOf(finalTokens));
        }
        if (req.getRatePerMinute() != null) {
            values.put(KEY_RATE_PER_MINUTE, String.valueOf(finalRate));
        }
        if (!values.isEmpty()) {
            configService.setAll(values);
        }

        if (req.getEnabled() != null) {
            if (req.getEnabled()) {
                if ("custom".equals(target) && finalBase.isBlank()) {
                    throw new BizException(400, "使用自定义渠道启用免费模型前必须填写接口地址");
                }
                boolean complete = !target.isEmpty()
                    && LlmConfigService.ProviderPreset.byId(target) != null
                    && !finalModel.isEmpty()
                    && finalKey != null && !finalKey.isBlank()
                    && finalRequests > 0 && finalTokens > 0 && finalRate > 0;
                if (!complete) {
                    throw new BizException(400,
                        "启用免费模型前必须填写厂商、模型、API Key 和三项限额");
                }
                configService.set(KEY_ENABLED, "true");
            } else {
                configService.set(KEY_ENABLED, "false");
            }
        }
        log.info("{} 更新了免费模型配置（厂商 {}）：{}", operator, target, values.keySet());
    }

    @Transactional
    public void clearKey(String operator) {
        clearKey(null, operator);
    }

    /**
     * 清除某个厂商的 Key；不传厂商时清当前选中的那个。
     *
     * <p>清的不是当前厂商时不动开关 —— 平台仍在用另一个厂商的 Key 服务用户。
     */
    @Transactional
    public void clearKey(String providerId, String operator) {
        String target = trimToEmpty(providerId).isEmpty() ? provider() : providerId.trim();
        if (LlmConfigService.ProviderPreset.byId(target) == null) {
            throw new BizException(400, "未知的厂商：" + target);
        }
        configService.set(keyKey(target), "");
        boolean active = target.equals(provider());
        if (active) {
            // 没 Key 时开着开关只会让所有普通用户调用失败，一并关掉
            configService.set(KEY_ENABLED, "false");
        }
        log.warn("{} 清除了免费模型（厂商 {}）的 API Key{}", operator, target,
            active ? "，并关闭了免费模型" : "");
    }

    private int contextWindowOf(String providerId) {
        return parseIntOrZero(configService.get(ctxKey(providerId)));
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

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private static int parseIntOrZero(String v) {
        try {
            return Math.max(0, Integer.parseInt(trimToEmpty(v)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long parseLongOrZero(String v) {
        try {
            return Math.max(0L, Long.parseLong(trimToEmpty(v)));
        } catch (NumberFormatException e) {
            return 0L;
        }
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

    public static class UpdateRequest {
        @Getter @Setter
        private Boolean enabled;
        @Getter @Setter
        private String provider;
        @Getter @Setter
        private String model;
        @Getter @Setter
        private String apiKey;
        @Getter @Setter
        private String customBaseUrl;
        @Getter @Setter
        private Integer contextWindow;
        @Getter @Setter
        private String effort;
        @Getter @Setter
        private Integer dailyRequests;
        @Getter @Setter
        private Long dailyTokens;
        @Getter @Setter
        private Integer ratePerMinute;

        public UpdateRequest() {
        }
    }
}
