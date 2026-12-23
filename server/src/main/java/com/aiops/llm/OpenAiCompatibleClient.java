package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.config.AppProperties;
import com.aiops.host.HostAddressGuard;
import com.aiops.common.ExecutionBudget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
/** 按 OpenAI 协议调用大模型的具体实现。 */
@Component
public class OpenAiCompatibleClient implements LlmClient {
    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);
    private static final String USER_AGENT = "aiops-diagnosis-agent/0.1";
    private static final Pattern THINK_BLOCK = Pattern.compile(
        "<think>.*?</think>", Pattern.DOTALL);
    private final AppProperties.Llm props;
    private final ObjectMapper mapper;
    private final LlmConfigService llmConfig;
    private final FreeModelQuotaService quota;
    private final CloseableHttpClient http;
    /** 已经确认「不认 stream_options」的网关（按 base URL 记）。 */
    private final java.util.Set<String> streamUsageUnsupportedBases =
        java.util.concurrent.ConcurrentHashMap.newKeySet();
    public OpenAiCompatibleClient(AppProperties.Llm props, ObjectMapper mapper,
                                  LlmConfigService llmConfig, FreeModelQuotaService quota) {
        this.props = props;
        this.mapper = mapper;
        this.llmConfig = llmConfig;
        this.quota = quota;
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(new ValidatedDnsResolver(props.isAllowInsecureBaseUrl()))
            .setMaxConnTotal(64)
            .setMaxConnPerRoute(32)
            .setDefaultConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(15))
                .setSocketTimeout(Timeout.ofSeconds(props.getTimeoutSeconds()))
                .build())
            .build();
        this.http = HttpClients.custom().setConnectionManager(connections)
            .disableRedirectHandling().disableAutomaticRetries().disableContentCompression().build();
    }

    @jakarta.annotation.PreDestroy
    public void close() throws java.io.IOException { http.close(); }

    @Override
    public List<String> listModels() {
        return listModelsWithContext().stream().map(ModelInfo::id).toList();
    }

    /**
     * 拉模型列表，并尽量带上上游声明的上下文窗口。
     *
     * <p>OpenAI 的 {@code GET /models} 只保证返回 {@code id}；上下文窗口属于各家的扩展：
     * 有的给 {@code context_length}，有的给 {@code context_window}，火山方舟给
     * {@code max_model_len}，还有些网关什么都不给。这里把常见字段都读一遍，
     * 读不到就留 0 —— 上层会退回模型名推断或部署默认值，不会凭空编一个数字。
     */
    public List<ModelInfo> listModelsWithContext() {
        String key = apiKeyValue();
        String base = resolveBaseUrl(true);
        HttpUriRequestBase req = request("GET", base, "/models", "application/json", null, key);

        JsonNode root = send(req, "/models");
        // 不能直接强转 ArrayNode：部分 OpenAI 兼容网关会用 200 返回一个错误对象，
        // 或把列表包在别的字段里。硬转会在设置页「测试连接 / 刷新模型」时抛出
        // 未捕获的 ClassCastException，界面只看到「服务端出错了」，无从排查。
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "模型列表接口返回的格式不符合预期（data 不是数组）。"
                    + "请确认接口地址填的是 OpenAI 兼容的 /v1 根路径，"
                    + "且该厂商支持 GET /models", 200, null);
        }
        List<ModelInfo> out = new ArrayList<>();
        for (JsonNode n : data) {
            String id = n.path("id").asText("");
            if (!id.isBlank()) {
                out.add(new ModelInfo(id, contextLengthOf(n)));
            }
        }
        out.sort(java.util.Comparator.comparing(ModelInfo::id));
        return out;
    }

    /** 上游声明的上下文长度；各家字段名不同，都没有就返回 0。 */
    private static int contextLengthOf(JsonNode model) {
        for (String field : new String[] {
            "context_length", "context_window", "max_context_length",
            "max_model_len", "max_input_tokens", "input_token_limit" }) {
            int v = model.path(field).asInt(0);
            if (v > 0) {
                return v;
            }
        }
        // 少数网关把元信息包在顶层对象里
        JsonNode meta = model.path("meta");
        for (String field : new String[] { "context_length", "n_ctx_train", "n_ctx" }) {
            int v = meta.path(field).asInt(0);
            if (v > 0) {
                return v;
            }
        }
        return 0;
    }

    /** 一个可用模型：id + 上游声明的上下文窗口（0 表示没说）。 */
    public record ModelInfo(String id, int contextLength) {
    }

    @Override
    public String chat(List<ChatMessage> messages) {
        String model = modelId();
        if (model == null || model.isBlank()) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "尚未选择模型，请在「模型设置 → 模型连接」选择或填写模型 ID");
        }
        String base = resolveBaseUrl(false);
        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", model);
        payload.put("temperature", props.getTemperature());
        payload.put("max_tokens", props.getMaxTokens());
        String effort = LlmThinkingContext.get();
        if (effort == null || effort.isBlank()) {
            effort = llmConfig.effort();
        }
        if (effort != null && !effort.isBlank()) {
            payload.put("reasoning_effort", effort);
        }

        ArrayNode msgs = payload.putArray("messages");
        for (ChatMessage m : messages) {
            ObjectNode o = msgs.addObject();
            o.put("role", m.getRole());
            o.put("content", m.getContent());
        }

        JsonNode root;
        // 百炼部分开源模型只接受流式思考，复用正式对话的流式解析和配额记录。
        if ("bailian".equals(wireProvider(providerId(), base)) && model.startsWith("qwen3")) {
            root = postStream("/chat/completions", payload, null, null);
        } else {
            root = postJson("/chat/completions", payload.toString());
        }

        JsonNode message = root.path("choices").path(0).path("message");

        // 思考内容有两处落点，两条路径都要处理：MiniMax M3 混在 content 的 <think> 块里，
        // M3.1-Flash 放在独立的 reasoning_content 字段。
        String reasoning = message.path("reasoning_content").asText("");

        String content = message.path("content").asText("");

        String answer = stripThink(content).trim();
        if (answer.isEmpty()) {
            answer = content.trim();
        }
        if (answer.isEmpty()) {
            String finish = root.path("choices").path(0).path("finish_reason").asText("");
            if ("length".equals(finish)) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "模型输出被 max_tokens(" + props.getMaxTokens() + ") 截断，思考过程占满了额度，"
                        + "正文为空。请调大 aiops.llm.max-tokens（推理模型建议 4096 以上）");
            }
            throw new LlmException(LlmException.Kind.UNPARSEABLE,
                "模型返回了空内容" + (reasoning.isBlank() ? "" : "（思考过程长度 " + reasoning.length() + "）"));
        }
        return answer;
    }

    public static String stripThink(String content) {
        if (content == null) {
            return "";
        }
        return THINK_BLOCK.matcher(content).replaceAll("").trim();
    }

    private void applyExtraHeaders(HttpUriRequestBase builder, String baseUrl) {
        LlmConfigService.ProviderPreset preset = "custom".equals(providerId())
            ? null
            : LlmConfigService.ProviderPreset.byId(providerId());
        if (preset == null) {
            return;
        }
        for (Map.Entry<String, String> e : preset.getExtraHeaders().entrySet()) {
            String value = e.getValue().replace("{random}",
                java.util.UUID.randomUUID().toString().substring(0, 16));
            builder.setHeader(e.getKey(), value);
        }
    }

    private HttpUriRequestBase request(String method, String base, String path, String accept, String body, String key) {
        var request = new HttpUriRequestBase(method, URI.create(base + path));
        request.setHeader("Authorization", "Bearer " + key);
        request.setHeader("Accept", accept);
        request.setHeader("User-Agent", USER_AGENT);
        if (body != null) {
            if ("/chat/completions".equals(path)) body = completionBody(wireProvider(providerId(), base), body);
            request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
        }
        Duration timeout = ExecutionBudget.limit(Duration.ofSeconds(props.getTimeoutSeconds()));
        request.setConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofMilliseconds(timeout.toMillis())).build());
        applyExtraHeaders(request, base);
        return request;
    }

    // 只匹配官方入口，第三方代理即使使用同名模型也保留其原有协议。
    static String wireProvider(String provider, String base) {
        if (!"custom".equals(provider)) return provider;
        URI uri = URI.create(base);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) return provider;
        String url = "https://" + uri.getHost().toLowerCase(java.util.Locale.ROOT)
            + uri.getRawPath().replaceFirst("/$", "");
        for (var preset : LlmConfigService.ProviderPreset.ALL) {
            if (url.equals(preset.getBaseUrl())) return preset.getId();
        }
        return switch (url) {
            case "https://api.deepseek.com/v1" -> "deepseek";
            case "https://api.moonshot.ai/v1" -> "kimi";
            case "https://api.minimax.io/v1" -> "minimax";
            case "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
                 "https://dashscope-us.aliyuncs.com/compatible-mode/v1" -> "bailian";
            default -> provider;
        };
    }

    String completionBody(String provider, String body) {
        if ("custom".equals(provider)) return body;
        if (!(mapper.readTree(body) instanceof ObjectNode request)) return body;
        String model = request.path("model").asText("");
        String effort = request.path("reasoning_effort").asText("");
        boolean gpt6 = model.startsWith("gpt-6");
        if ("openai".equals(provider)) {
            if (request.has("max_tokens")) {
                request.set("max_completion_tokens", request.get("max_tokens"));
                request.remove("max_tokens");
            }
            // 推理模型可能只支持默认采样参数，普通对话模型不接收推理档位。
            request.remove("temperature");
            if (!(gpt6 || model.startsWith("gpt-5") || model.startsWith("o3") || model.startsWith("o4")
                    || "o1".equals(model) || model.startsWith("o1-20"))) {
                request.remove("reasoning_effort");
            }
            if (!gpt6 && ThinkingEffort.MAX.equals(effort) && request.has("reasoning_effort")) {
                request.put("reasoning_effort", ThinkingEffort.HIGH);
            }
        } else if ("gemini".equals(provider)) {
            request.remove("temperature");
            if (ThinkingEffort.MAX.equals(effort)) request.put("reasoning_effort", ThinkingEffort.HIGH);
            if (model.startsWith("gemini-2.0") || model.startsWith("gemini-1.")) request.remove("reasoning_effort");
        } else if ("deepseek".equals(provider)) {
            if (ThinkingEffort.MEDIUM.equals(effort) && (model.startsWith("deepseek-v4")
                    || "deepseek-flash".equals(model) || "deepseek-pro".equals(model))) {
                request.put("reasoning_effort", ThinkingEffort.HIGH);
            } else return body;
        } else if ("volcengine".equals(provider) && model.startsWith("doubao-seed-2")) {
            if (ThinkingEffort.MAX.equals(effort)) request.put("reasoning_effort", ThinkingEffort.HIGH);
        } else {
            request.remove("reasoning_effort");
            if ("kimi".equals(provider) || "grok".equals(provider) || "opencode-go".equals(provider)) request.remove("temperature");
        }
        return request.toString();
    }

    /** Reserve UTF-8 request bytes plus the configured maximum output before dispatch. */
    private FreeModelQuotaService.Reservation reserveFreeQuota(String body) {
        Long userId = LlmUserContext.get();
        if (userId != null && llmConfig.usingFreeModel()) {
            JsonNode payload = mapper.readTree(body);
            int outputLimit = payload.path("max_tokens").asInt(0);
            if (outputLimit <= 0 || outputLimit > props.getMaxTokens()) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "免费模型请求必须设置不超过平台上限的输出 Token 数");
            }
            long estimate = (long) body.getBytes(StandardCharsets.UTF_8).length
                + outputLimit;
            return quota.reserveRequest(userId, estimate);
        }
        return null;
    }

    /** Missing usage or interrupted calls retain the conservative reservation. */
    private void recordFreeTokens(JsonNode root, FreeModelQuotaService.Reservation reservation) {
        if (reservation == null) return;
        JsonNode usage = root == null ? null : root.path("usage");
        int total = usage == null ? 0 : usage.path("total_tokens").asInt(0);
        if (total <= 0) {
            total = (usage == null ? 0 : usage.path("prompt_tokens").asInt(0))
                + (usage == null ? 0 : usage.path("completion_tokens").asInt(0));
        }
        if (total > 0) {
            quota.settle(reservation, total);
        }
    }

    public JsonNode postJson(String path, String jsonBody) {
        String base = resolveBaseUrl(false);
        if (LlmUserContext.get() != null && llmConfig.usingFreeModel()) {
            JsonNode parsed = mapper.readTree(jsonBody);
            if (!(parsed instanceof ObjectNode object)) {
                throw new LlmException(LlmException.Kind.PERMANENT, "免费模型请求格式不正确");
            }
            if (!object.has("max_tokens")) object.put("max_tokens", props.getMaxTokens());
            jsonBody = object.toString();
        }
        FreeModelQuotaService.Reservation reservation = reserveFreeQuota(jsonBody);
        if ("/chat/completions".equals(path)) {
            ObjectNode payload = (ObjectNode) mapper.readTree(jsonBody);
            if (OpenAiResponses.applies(wireProvider(providerId(), base), payload)) {
                path = "/responses";
                jsonBody = OpenAiResponses.request(payload).toString();
            } else if (jsonBody.contains("_responseOutput")) {
                removeReplayItems(payload);
                jsonBody = payload.toString();
            }
        }
        HttpUriRequestBase req = request("POST", base, path, "application/json", jsonBody, apiKeyValue());
        JsonNode root = send(req, path);
        if ("/responses".equals(path)) root = OpenAiResponses.result(root);
        recordFreeTokens(root, reservation);
        return root;
    }

    private static void removeReplayItems(ObjectNode payload) {
        for (JsonNode msg : payload.path("messages")) {
            if (msg instanceof ObjectNode object) object.remove("_responseOutput");
        }
    }

    /**
     * 流式调用：模型边生成边吐帧，每来一块就回调一次，返回值仍是拼好的完整响应。
     *
     * <p>返回值与 {@link #postJson} 的结构一致，因此取 tool_calls、记录历史、
     * 统计用量的逻辑可以直接复用，同时增加一条实时推送给前端的通路。
     *
     * @param cancelled 用户叫停标志；置位后立刻停止读流，已收到的部分照样拼装返回
     */
    public ObjectNode postStream(String path, ObjectNode payload, BooleanSupplier cancelled,
                                 Consumer<StreamChunkAssembler.Delta> onDelta) {
        String base = resolveBaseUrl(false);
        // 有些 OpenAI 兼容网关不认 stream_options（也会直接 400），
        // 以前这会一路走到 AgentLoop 的「不支持流式」降级分支，整轮变回一次性调用 ——
        // 用户看到的就是「很久没字 → 一大段突然出现」。这里记住是哪个网关拒的，
        // 下一次只去掉用量统计字段、仍然走流式。
        boolean responses = "/chat/completions".equals(path)
            && OpenAiResponses.applies(wireProvider(providerId(), base), payload);
        boolean withUsage = !responses && !streamUsageUnsupportedBases.contains(base);
        payload.put("stream", true);
        if (withUsage) {
            ObjectNode opts = mapper.createObjectNode();
            opts.put("include_usage", true);
            payload.set("stream_options", opts);
        }

        if (LlmUserContext.get() != null && llmConfig.usingFreeModel() && !payload.has("max_tokens")) {
            payload.put("max_tokens", props.getMaxTokens());
        }
        FreeModelQuotaService.Reservation reservation = reserveFreeQuota(payload.toString());
        if (responses) {
            path = "/responses";
            payload = OpenAiResponses.request(payload);
        } else {
            removeReplayItems(payload);
        }
        StreamResponse resp = sendStreamRequest(base, path, payload, cancelled);
        int code = resp.statusCode();
        if (code == 400 && withUsage) {
            String body;
            try (var in = guardedBody(resp.body(), cancelled, resp.abort())) {
                body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                in.checkTimeout();
            } catch (java.io.IOException e) {
                throw new LlmException(LlmException.Kind.TRANSIENT,
                    "读取错误响应失败：" + e.getMessage(), code, e);
            }
            if (cancelled != null && cancelled.getAsBoolean()) {
                return new StreamChunkAssembler().buildResponse();
            }
            if (!mentionsStreamOptions(body)) {
                throwHttpError(code, body, path);
            }
            streamUsageUnsupportedBases.add(base);
            payload.remove("stream_options");
            log.warn("渠道 {} 不支持 stream_options，改为不带用量统计的流式调用", providerId());
            // 重试一次：配额已经计过，不重复计费
            resp = sendStreamRequest(base, path, payload, cancelled);
            code = resp.statusCode();
        }

        StreamChunkAssembler assembler = new StreamChunkAssembler();
        try (var in = guardedBody(resp.body(), cancelled, resp.abort())) {
            try {
                if (code < 200 || code >= 300) {
                    String errorBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    in.checkTimeout();
                    if (!in.cancelled()) throwHttpError(code, errorBody, path);
                    return assembler.buildResponse();
                }
                var reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while (!in.cancelled() && (line = reader.readLine()) != null) {
                    if (in.cancelled()) {
                        log.debug("用户已叫停，停止读取模型流");
                        break;
                    }
                    String s = line.trim();
                    // 上游用心跳注释行保活，以及 data: 之外的 event:/id: 行，都不是内容
                    if (s.isEmpty() || s.startsWith(":") || !s.startsWith("data:")) {
                        continue;
                    }
                    String data = s.substring("data:".length()).trim();
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    if (data.startsWith("{\"error\"")) {
                        throw new LlmException(LlmException.Kind.TRANSIENT,
                            "模型流中途报错：" + extractErrorMessage(data), code, null);
                    }
                    if (responses) {
                        JsonNode event = mapper.readTree(data);
                        switch (event.path("type").asText("")) {
                            case "response.output_text.delta", "response.refusal.delta" -> {
                                String text = event.path("delta").asText("");
                                assembler.content.append(text);
                                if (onDelta != null) onDelta.accept(new StreamChunkAssembler.Delta(text, ""));
                            }
                            case "response.completed", "response.incomplete" -> {
                                ObjectNode result = OpenAiResponses.result(event.path("response"));
                                recordFreeTokens(result, reservation);
                                return result;
                            }
                            case "response.failed", "error" -> throw new LlmException(LlmException.Kind.PERMANENT,
                                "Responses 调用失败：" + extractErrorMessage(event.has("response") ? event.get("response").toString() : data));
                        }
                        continue;
                    }
                    StreamChunkAssembler.Delta d = assembler.accept(data);
                    if (d != null && onDelta != null) {
                        onDelta.accept(d);
                    }
                }
            } catch (java.io.IOException e) {
                in.checkTimeout();
                if (e instanceof java.net.SocketTimeoutException && !in.cancelled()) {
                    throw new LlmException(LlmException.Kind.TRANSIENT, "读取模型流超时：上游长时间未返回数据", -1, e);
                }
                if (!in.cancelled()) throw e;
            }
            in.checkTimeout();
            if (responses && !in.cancelled()) {
                throw new LlmException(LlmException.Kind.TRANSIENT, "Responses 流中断，未收到完成事件");
            }
            ObjectNode response = assembler.buildResponse();
            recordFreeTokens(response, reservation);
            return response;
        } catch (java.io.IOException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT,
                "读取模型流失败：" + e.getMessage(), -1, e);
        }
    }

    /** 发一次流式请求；网络层异常统一转成 LlmException。 */
    private record StreamResponse(int statusCode, java.io.InputStream body, Runnable abort) {}

    private StreamResponse sendStreamRequest(
        String base, String path, ObjectNode payload, BooleanSupplier cancelled) {
        HttpUriRequestBase req = request("POST", base, path, "text/event-stream", payload.toString(), apiKeyValue());
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new LlmException(LlmException.Kind.PERMANENT, "调用已取消");
        }
        var abandoned = new java.util.concurrent.atomic.AtomicBoolean();
        var opened = new java.util.concurrent.atomic.AtomicReference<CloseableHttpResponse>();
        var response = new java.util.concurrent.FutureTask<CloseableHttpResponse>(() -> {
            CloseableHttpResponse result = http.execute(req);
            opened.set(result);
            if (abandoned.get()) {
                CloseableHttpResponse late = opened.getAndSet(null);
                if (late != null) late.close();
            }
            return result;
        });
        Thread.ofVirtual().name("llm-connect").start(response);
        boolean handedOff = false;
        try {
            while (true) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new LlmException(LlmException.Kind.PERMANENT, "调用已取消");
                }
                ExecutionBudget.check();
                try {
                    CloseableHttpResponse result = response.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                    java.io.InputStream body = result.getEntity() == null
                        ? java.io.InputStream.nullInputStream() : result.getEntity().getContent();
                    java.io.InputStream managed = new java.io.FilterInputStream(body) {
                        @Override public void close() throws java.io.IOException {
                            try { super.close(); } finally { result.close(); }
                        }
                    };
                    handedOff = true;
                    opened.set(null);
                    return new StreamResponse(result.getCode(), managed, req::cancel);
                } catch (java.util.concurrent.TimeoutException ignored) {
                    // 等待响应头期间也响应取消，不等整个请求超时。
                }
            }
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            String message = cause instanceof java.net.SocketTimeoutException
                ? "调用 " + path + " 超时（" + props.getTimeoutSeconds() + " 秒）"
                : "网络异常，无法连接模型服务：" + cause.getMessage();
            throw new LlmException(LlmException.Kind.TRANSIENT, message, -1, cause);
        } catch (java.io.IOException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT, "读取模型响应失败", -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(LlmException.Kind.TRANSIENT, "调用被中断", -1, e);
        } finally {
            if (!handedOff) {
                abandoned.set(true);
                req.cancel();
                response.cancel(true);
                CloseableHttpResponse late = opened.getAndSet(null);
                if (late != null) try { late.close(); } catch (java.io.IOException ignored) { }
            }
        }
    }

    private StreamReadGuard guardedBody(java.io.InputStream body, BooleanSupplier cancelled, Runnable abort) {
        return new StreamReadGuard(body, Duration.ofSeconds(props.getTimeoutSeconds()),
            cancelled, ExecutionBudget.expirySignal(), abort);
    }

    private static void closeQuietly(java.io.InputStream in) {
        try { in.close(); } catch (java.io.IOException ignored) { }
    }

    /** 请求级超时不覆盖 ofInputStream 的正文，由独立监视器关闭停滞或取消的流。 */
    private static final class StreamReadGuard extends java.io.FilterInputStream {
        private final BooleanSupplier cancellation;
        private final BooleanSupplier budgetExpired;
        private final Thread owner = Thread.currentThread();
        private final long idleNanos;
        private final java.util.concurrent.atomic.AtomicLong lastRead =
            new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        private final java.util.concurrent.atomic.AtomicReference<String> stopped =
            new java.util.concurrent.atomic.AtomicReference<>();
        private volatile boolean closed;
        private final Thread watcher;

        StreamReadGuard(java.io.InputStream in, Duration idleTimeout, BooleanSupplier cancellation,
                        BooleanSupplier budgetExpired, Runnable abort) {
            super(in);
            this.cancellation = cancellation;
            this.budgetExpired = budgetExpired;
            this.idleNanos = idleTimeout.toNanos();
            watcher = Thread.ofVirtual().name("llm-stream-guard").start(() -> {
                try {
                    while (!closed) {
                        String reason = cancelled() ? "cancelled" : budgetExpired.getAsBoolean()
                            ? "budget" : System.nanoTime() - lastRead.get() >= idleNanos ? "idle" : null;
                        if (reason != null && stopped.compareAndSet(null, reason)) {
                            abort.run();
                            closeQuietly(in);
                            return;
                        }
                        Thread.sleep(50);
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        boolean cancelled() {
            return "cancelled".equals(stopped.get()) || owner.isInterrupted()
                || (cancellation != null && cancellation.getAsBoolean());
        }

        void checkTimeout() {
            String reason = stopped.get();
            if ("budget".equals(reason) || budgetExpired.getAsBoolean()) {
                throw new LlmException(LlmException.Kind.TRANSIENT, "本次任务总时长已达上限，模型流已中断");
            }
            if ("idle".equals(reason)) {
                throw new LlmException(LlmException.Kind.TRANSIENT, "读取模型流超时：上游长时间未返回数据");
            }
        }

        @Override public int read() throws java.io.IOException {
            int value = in.read();
            if (value >= 0) lastRead.set(System.nanoTime());
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws java.io.IOException {
            int count = in.read(bytes, offset, length);
            if (count > 0) lastRead.set(System.nanoTime());
            return count;
        }

        @Override public void close() throws java.io.IOException {
            closed = true;
            watcher.interrupt();
            try {
                super.close();
            } catch (java.io.IOException e) {
                // 取消/超时监听器已主动关闭底层流；收尾的二次关闭不能覆盖已收到的响应。
                if (!cancelled() && stopped.get() == null) throw e;
            }
        }
    }

    /** 400 的报错文本里是不是在抱怨 stream_options / include_usage。 */
    private static boolean mentionsStreamOptions(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String s = body.toLowerCase(java.util.Locale.ROOT);
        return s.contains("stream_options") || s.contains("include_usage");
    }

    /**
     * 「测试连接」可能带着还没保存的厂商/模型/Key/地址来试，这时以
     * {@link LlmTargetContext} 里临时给的目标为准，其余情况照旧读已保存配置。
     */
    private String providerId() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.provider() : llmConfig.provider();
    }

    private String modelId() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.model() : llmConfig.model();
    }

    private String apiKeyValue() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.apiKey() : llmConfig.apiKey();
    }

    private String customBaseUrlValue() {
        LlmTargetContext.Target target = LlmTargetContext.current();
        return target != null ? target.customBaseUrl() : llmConfig.customBaseUrl();
    }

    private String resolveBaseUrl(boolean modelList) {
        String base;
        if ("custom".equals(providerId())) {
            base = customBaseUrlValue();
            if (base == null || base.isBlank()) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "选择了自定义渠道，但没有填写接口地址");
            }
        } else {
            LlmConfigService.ProviderPreset preset = LlmConfigService.ProviderPreset.byId(providerId());
            if (preset == null) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "未知的厂商预设：" + providerId());
            }
            if (!preset.isUsable()) {
                throw new LlmException(LlmException.Kind.PERMANENT,
                    "厂商「" + preset.getDisplayName() + "」尚未配置接口地址，暂时不可用");
            }
            base = preset.getBaseUrl();
        }

        base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (modelList && "opencode-go".equals(wireProvider(providerId(), base))) {
            base = "https://opencode.ai/inference/go/v1";
        }
        HostAddressGuard.assertLlmUrlAllowed(base, props.isAllowInsecureBaseUrl());
        return base;
    }

    private JsonNode send(HttpUriRequestBase req, String what) {
        int code;
        String body;
        Thread owner = Thread.currentThread();
        if (owner.isInterrupted()) throw new LlmException(LlmException.Kind.PERMANENT, "调用已取消");
        var finished = new java.util.concurrent.atomic.AtomicBoolean();
        var budgetExpired = ExecutionBudget.expirySignal();
        Thread watcher = Thread.ofVirtual().name("llm-request-guard").start(() -> {
            try {
                while (!finished.get()) {
                    if (owner.isInterrupted() || budgetExpired.getAsBoolean()) { req.cancel(); return; }
                    Thread.sleep(25);
                }
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        });
        try (CloseableHttpResponse resp = http.execute(req)) {
            code = resp.getCode();
            byte[] bytes = resp.getEntity() == null ? new byte[0]
                : resp.getEntity().getContent().readNBytes(8 * 1024 * 1024 + 1);
            if (bytes.length > 8 * 1024 * 1024) {
                throw new LlmException(LlmException.Kind.PERMANENT, "模型响应超过大小限制");
            }
            body = new String(bytes, StandardCharsets.UTF_8);
        } catch (javax.net.ssl.SSLException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT,
                "TLS 握手失败，请检查服务器到模型服务的网络与证书", -1, e);
        } catch (java.net.SocketTimeoutException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT,
                "调用 " + what + " 超时（" + props.getTimeoutSeconds() + " 秒）", -1, e);
        } catch (java.io.IOException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT,
                "网络异常，无法连接模型服务：" + e.getMessage(), -1, e);
        } finally {
            finished.set(true);
            watcher.interrupt();
        }

        if (code < 200 || code >= 300) {
            throwHttpError(code, body, what);
        }

        try {
            return mapper.readTree(body);
        } catch (RuntimeException e) {
            throw new LlmException(LlmException.Kind.UNPARSEABLE,
                "响应不是合法 JSON，请检查模型接口地址和协议", -1, e);
        }
    }

    /** 非 2xx 的分类口径：流式与非流式必须一致，否则同一种故障在两条路上表现不同。 */
    private void throwHttpError(int code, String body, String what) {
        String msg = extractErrorMessage(body);
        LlmException.Kind kind = looksPermanent(msg)
            ? LlmException.Kind.PERMANENT
            : (code == 429 || code >= 500)
                ? LlmException.Kind.TRANSIENT
                : LlmException.Kind.PERMANENT;
        log.warn("调用 {} 失败 HTTP {}: {}", what, code, msg);
        throw new LlmException(kind, msg, code, null);
    }

    private static boolean looksPermanent(String msg) {
        if (msg == null) {
            return false;
        }
        String lower = msg.toLowerCase();
        // 额度耗尽（MiniMax 业务码 2056）是以 429/5xx 出现的，按 HTTP 码会误判成「可重试」。
        // 只能按消息关键词识别为永久错误。
        return lower.contains("额度") || lower.contains("余额")
            || lower.contains("用量上限") || lower.contains("配额")
            || lower.contains("quota") || lower.contains("insufficient")
            || lower.contains("balance") || lower.contains("billing")
            || lower.contains("升级") || lower.contains("套餐");
    }

    private String extractErrorMessage(String body) {
        String msg = errorText(body);
        String key = apiKeyValue();
        if (key != null && !key.isBlank()) msg = msg.replace(key, "[已隐藏]");
        return preview(msg.replaceAll("(?i)(?:Bearer\\s+|(?:sk|xai)-)[a-z0-9_.*/+~-]+", "[已隐藏]"));
    }

    private String errorText(String body) {
        if (body == null || body.isBlank()) {
            return "（响应体为空）";
        }
        try {
            JsonNode root = mapper.readTree(body);
            JsonNode err = root.path("error");
            if (err.isObject()) {
                String msg = err.path("message").asText("");
                if (!msg.isBlank()) {
                    return msg;
                }
            }
            String msg = root.path("message").asText("");
            if (!msg.isBlank()) {
                return msg;
            }
        } catch (RuntimeException ignored) {
        }
        return body;
    }

    private static String preview(String s) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= 300 ? one : one.substring(0, 300) + "…";
    }


/**
 * 把 OpenAI 兼容协议的流式分片拼回成一次性的完整响应。
 *
 * <p>非流式调用一次就拿到完整 JSON；流式下同一段回复被切成上百帧陆续到达，
 * 其中工具调用参数最碎（每帧可能只有 JSON 参数字符串的几个字符），
 * 所以必须按 {@code index} 就地攒、结束时才拼。
 *
 * <p>{@link #buildResponse()} 产出的结构与非流式的 {@code chat()} 一致，
 * AgentLoop 中取 tool_calls、记录历史与统计用量的逻辑可以直接复用。
 */
public static final class StreamChunkAssembler {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一帧带来的增量。content / reasoning 任一可能为空串（表示该帧只带另一路）。 */
    public record Delta(String content, String reasoning) {
        public boolean isEmpty() {
            return (content == null || content.isEmpty())
                && (reasoning == null || reasoning.isEmpty());
        }
    }

    private static final class ToolCallAcc {
        final int index;
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();

        ToolCallAcc(int index) {
            this.index = index;
        }
    }

    private final StringBuilder content = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    /** TreeMap：工具调用分片可能乱序到达，按 index 归位后自然升序输出。 */
    private final TreeMap<Integer, ToolCallAcc> toolCalls = new TreeMap<>();
    private final List<Delta> pending = new ArrayList<>();

    private String finishReason = "";
    private JsonNode usage;

    /**
     * 喂一帧（已剥掉 {@code data: } 前缀）。
     *
     * @return 本帧的增量；注释行、{@code [DONE]}、空帧、无内容的帧一律返回 {@code null}
     */
    public Delta accept(String frame) {
        if (frame == null) {
            return null;
        }
        String s = frame.trim();
        if (s.isEmpty() || "[DONE]".equals(s)) {
            return null;
        }

        JsonNode root;
        try {
            root = MAPPER.readTree(s);
        } catch (RuntimeException e) {
            // 网关偶发的非 JSON 心跳行，跳过即可，不该让整轮排查失败
            return null;
        }

        // 带 usage 的末帧（stream_options.include_usage）choices 是空数组，
        // 必须在 choices 判空之前取。
        JsonNode usageNode = root.path("usage");
        if (usageNode.isObject()) {
            usage = usageNode;
        }

        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return null;
        }
        JsonNode choice = choices.path(0);

        String finish = choice.path("finish_reason").asText("");
        if (!finish.isEmpty()) {
            finishReason = finish;
        }

        JsonNode delta = choice.path("delta");
        if (!delta.isObject()) {
            return null;
        }

        String c = delta.path("content").asText("");
        // 推理模型的思考内容字段名各家不统一：M3.1-Flash 用 reasoning_content，
        // 部分实现用 reasoning。两个都认，省得换渠道就哑火。
        String r = delta.path("reasoning_content").asText("");
        if (r.isEmpty()) {
            r = delta.path("reasoning").asText("");
        }

        if (!c.isEmpty()) {
            content.append(c);
        }
        if (!r.isEmpty()) {
            reasoning.append(r);
        }
        accumulateToolCalls(delta.path("tool_calls"));

        if (c.isEmpty() && r.isEmpty()) {
            return null;
        }
        Delta d = new Delta(c, r);
        pending.add(d);
        return d;
    }

    private void accumulateToolCalls(JsonNode arr) {
        if (!arr.isArray()) {
            return;
        }
        for (JsonNode tc : arr) {
            int index = tc.path("index").asInt(toolCalls.size());
            ToolCallAcc acc = toolCalls.computeIfAbsent(index, ToolCallAcc::new);

            String id = tc.path("id").asText("");
            if (!id.isEmpty()) {
                acc.id = id;
            }
            JsonNode fn = tc.path("function");
            String name = fn.path("name").asText("");
            if (!name.isEmpty()) {
                acc.name = name;
            }
            String args = fn.path("arguments").asText("");
            if (!args.isEmpty()) {
                acc.arguments.append(args);
            }
        }
    }

    /** 取走并清空累积的增量。 */
    public List<Delta> drain() {
        if (pending.isEmpty()) {
            return List.of();
        }
        List<Delta> out = List.copyOf(pending);
        pending.clear();
        return out;
    }

    /** 拼装结果，结构与非流式响应一致。 */
    public ObjectNode buildResponse() {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode choicesArr = root.putArray("choices");
        ObjectNode choice = choicesArr.addObject();
        choice.put("index", 0);
        choice.put("finish_reason", finishReason);

        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        message.put("content", content.toString());
        if (reasoning.length() > 0) {
            message.put("reasoning_content", reasoning.toString());
        }
        if (!toolCalls.isEmpty()) {
            ArrayNode arr = message.putArray("tool_calls");
            for (ToolCallAcc acc : toolCalls.values()) {
                ObjectNode tc = arr.addObject();
                tc.put("index", acc.index);
                tc.put("id", acc.id);
                tc.put("type", "function");
                ObjectNode fn = tc.putObject("function");
                fn.put("name", acc.name);
                fn.put("arguments", acc.arguments.toString());
            }
        }

        if (usage != null) {
            root.set("usage", usage);
        } else {
            // 不支持 include_usage 的渠道也保证字段在，下游取值不必判空
            ObjectNode u = root.putObject("usage");
            u.put("prompt_tokens", 0);
            u.put("completion_tokens", 0);
            u.put("total_tokens", 0);
        }
        return root;
    }

    /** 是否有任何工具调用分片到达。 */
    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    /** 供测试与排查查看内部状态。 */
    Map<String, Object> debugState() {
        return Map.of(
            "content", content.toString(),
            "reasoning", reasoning.toString(),
            "toolCalls", toolCalls.size(),
            "finishReason", finishReason,
            "usage", String.valueOf(usage));
    }
}
}
