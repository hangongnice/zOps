package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.llm.LlmConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
/**
 * 联网检索（DeepSeek /v1/tools/search）。
 * 只对 DeepSeek 渠道开放：该接口是 DeepSeek 独有，密钥直接复用模型 Key，零额外配置。
 * 搜索词会发到公网，必须先拦内网地址——诊断场景的日志里全是客户内网信息，泄出去就是事故。
 */
@Component
public class WebSearchTool implements AgentTool {
    private static final Logger log = LoggerFactory.getLogger(WebSearchTool.class);
    /** 回环/内网/链路本地地址一律不许出现在搜索词里 */
    static final Pattern PRIVATE_ADDR = Pattern.compile(
        "(?<!\\d)(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"
            + "|172\\.(1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}"
            + "|192\\.168\\.\\d{1,3}\\.\\d{1,3}"
            + "|127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"
            + "|169\\.254\\.\\d{1,3}\\.\\d{1,3}"
            + "|\\[::1\\])(?!\\d)");

    /**
     * 内网主机名与 IPv6 私有段（评审 §4）：
     * 上面的正则只能看到 IPv4 字面量，漏了 localhost / *.local / *.internal 这类写法。
     */
    static final Pattern PRIVATE_NAME = Pattern.compile(
        "(?i)(?<![a-z0-9.-])(localhost|(?:[a-z0-9-]+\\.)+(?:local|internal|lan|corp))(?![a-z0-9-])"
            + "|(?:^|[\\s\\[\"'])(?:fe80|fc[0-9a-f]{2}|fd[0-9a-f]{2}):");
    static final String SEARCH_URL = "https://api.deepseek.com/v1/tools/search";
    /** 测试用：子类覆写把请求引到本地桩，避免单测连公网 */
    protected String searchUrl() {
        return SEARCH_URL;
    }
    private static final int MAX_QUERY = 128;
    /** 响应体上限：搜索结果页再长也不该超过这个量级，防止被超大响应打爆内存。 */
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private static String readCapped(java.io.InputStream in, int cap) {
        if (in == null) {
            return "";
        }
        try (java.io.InputStream stream = in) {
            byte[] buf = stream.readNBytes(cap + 1);
            if (buf.length > cap) {
                log.warn("联网检索响应超过 {} 字节，已截断", cap);
                return new String(buf, 0, cap, StandardCharsets.UTF_8);
            }
            return new String(buf, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private final LlmConfigService llmConfig;
    private final ObjectMapper mapper;
    public WebSearchTool(LlmConfigService llmConfig, ObjectMapper mapper) {
        this.llmConfig = llmConfig;
        this.mapper = mapper;
    }

    // 普通对话无需启动联网搜索连接，首次搜索时再创建客户端。
    private static class SearchHttp {
        static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public String name() {
        return "web_search";
    }

    @Override
    public String description() {
        return "联网搜索公开资料（报错原因、官方文档、社区解决方案）。"
            + "遇到没见过的报错、版本相关的兼容问题、告警码/错误码含义时用它；"
            + "常见问题不必搜。"
            + "query 只能写报错关键词、组件名、错误码等脱敏信息，"
            + "禁止包含主机名、内网 IP、日志原文、账号、客户名等任何内部信息。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "query", Map.of("type", "string",
                "description", "搜索词，1~128 字符，只写脱敏后的报错关键词与组件名"),
            "count", Map.of("type", "integer",
                "description", "返回条数 1~50，默认 5"),
            "min_authority", Map.of("type", "integer",
                "description", "只保留权威性 ≥ 该值的结果（0~4，3 以上为官方级信源），默认不过滤"));
    }

    @Override
    public List<String> requiredParams() {
        return List.of("query");
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    /** 按搜索词去重：同一个词重复搜没有意义，但换关键词重搜是正常排查 */
    @Override
    public String guardKey(Map<String, Object> args) {
        return name() + "::" + ToolContext.str(args, "query");
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (!llmConfig.webSearchEnabledForTargets(ctx == null ? null : ctx.defaultHostId(), ctx == null ? null : ctx.hostScope())) {
            return "联网检索未开启或当前模型渠道不支持，跳过这步，基于已有信息继续。";
        }
        String query = ToolContext.str(args, "query");
        if (query == null || query.isBlank()) {
            return "query 不能为空";
        }
        query = query.trim();
        String cleaned = com.aiops.audit.AuditQueryService.redactOnly(query);
        if (!query.equals(cleaned) || query.matches("(?is).*(?:\\b0\\.0\\.0\\.0\\b|\\b100\\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.|::1\\b).*"))
            return "请移除敏感内容和内网地址后再检索";
        if (query.length() > MAX_QUERY) {
            query = query.substring(0, MAX_QUERY);
        }
        if (PRIVATE_ADDR.matcher(query).find() || PRIVATE_NAME.matcher(query).find()) {
            return "搜索词含内网地址，禁止发往公网。"
                + "请去掉 IP/主机信息，只保留报错关键词后重试。";
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("query", query);
        payload.put("count", Math.clamp(intArg(args, "count", 5), 1, 50));
        String body;
        try {
            // 搜索与当前模型解耦：固定用 DeepSeek 密钥，用户选什么模型都能检索
            String key = llmConfig.webSearchApiKey();
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(searchUrl()))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                    mapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                .build();
            HttpResponse<java.io.InputStream> resp = SearchHttp.CLIENT.send(
                req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() != 200) {
                // 错误体只取前 2KB 用于日志，避免被超大响应拖垮
                return friendlyHttpError(resp.statusCode(), readCapped(resp.body(), 2048));
            }
            body = readCapped(resp.body(), MAX_RESPONSE_BYTES);
        } catch (Exception e) {
            log.warn("联网检索失败：{}", e.getMessage());
            return "联网检索暂时不可用（" + e.getClass().getSimpleName()
                + "），跳过这步，基于已有信息继续。";
        }

        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (Exception e) {
            return "联网检索返回了无法解析的内容，跳过这步。";
        }
        JsonNode results = root.path("results");
        if (!results.isArray() || results.isEmpty()) {
            return "没搜到相关资料。换个更短的关键词，或去掉版本号再试一次。";
        }
        int minAuthority = intArg(args, "min_authority", -1);
        StringBuilder out = new StringBuilder("找到相关资料：\n");
        int shown = 0;
        for (JsonNode r : results) {
            int authority = r.path("authority").asInt(-1);
            if (authority >= 0 && minAuthority >= 0 && authority < minAuthority) {
                continue;
            }
            shown++;
            out.append("\n[").append(shown).append("] ").append(r.path("title").asText(""));
            out.append("\n    来源: ").append(r.path("url").asText(""));
            out.append("  权威: ").append(authority).append("/4");
            if (!r.path("site_name").isNull() && !r.path("site_name").asText("").isEmpty()) {
                out.append("  站点: ").append(r.path("site_name").asText());
            }
            if (!r.path("date").isNull() && r.path("date").asText("").length() >= 10) {
                out.append("  发布: ").append(r.path("date").asText(), 0, 10);
            }
            String summary = firstNonBlank(r.path("summary").asText(""),
                r.path("snippet").asText(""));
            if (!summary.isEmpty()) {
                out.append("\n    内容: ").append(summarize(summary));
            }
            if (shown >= 8) {
                break;
            }
        }
        if (shown == 0) {
            return "只有低权威信源（疑似博客灌水）。降低 min_authority 或换个关键词再试。";
        }
        return out.toString();
    }

    /** 摘要压到 400 字：够模型判断相关性，又不至于把整页塞进上下文 */
    private static String summarize(String s) {
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() <= 400 ? s : s.substring(0, 400) + "…";
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return b == null ? "" : b;
    }

    private static int intArg(Map<String, Object> args, String key, int def) {
        Object v = args.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    /** 官方错误码 → 可行动的提示；402/429 是用户自己能解决的，必须说人话 */
    static String friendlyHttpError(int code, String body) {
        return switch (code) {
            case 401 -> "联网检索失败：DeepSeek API Key 无效，请到系统设置检查。";
            case 402 -> "联网检索失败：DeepSeek 账户余额不足，请充值后重试。";
            case 429 -> "联网检索触发限速（每秒 5 次上限），稍后自动恢复。";
            case 504, 503 -> "联网检索上游超时，稍后重试。";
            default -> {
                log.warn("联网检索 HTTP {}: {}", code, body == null ? "" : body.substring(0,
                    Math.min(body.length(), 200)));
                yield "联网检索暂时不可用（HTTP " + code + "），跳过这步。";
            }
        };
    }
}
