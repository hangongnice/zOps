package com.aiops.llm;

import com.aiops.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 「测试连接」用临时目标调模型。
 *
 * <p>测试连接允许带上界面上还没保存的厂商、模型、Key、地址去试，所以这三样
 * 必须压过已保存的配置；试完还得还原，免得线程池复用时串到真正的业务请求。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpenAiCompatibleClientTargetTest {

    @Mock
    private LlmConfigService llmConfig;

    private final FreeModelQuotaService quota = mock(FreeModelQuotaService.class);

    private HttpServer server;
    private String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        when(llmConfig.provider()).thenReturn("deepseek");
        when(llmConfig.model()).thenReturn("deepseek-chat");
        when(llmConfig.apiKey()).thenReturn("saved-key");
        when(llmConfig.customBaseUrl()).thenReturn(null);

        server.createContext("/chat/completions", exchange -> {
            authHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"choices\":[{\"message\":{\"content\":\"pong\"},\"finish_reason\":\"stop\"}]}");
        });
        server.createContext("/models", exchange -> {
            authHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            respond(exchange, "{\"data\":[{\"id\":\"target-model\"}]}");
        });
        server.start();
    }

    @Test
    void deniedCatalogStillTestsChatAndRedactsKey() throws Exception {
        server.removeContext("/models");
        server.createContext("/models", exchange -> {
            byte[] body = "{\"error\":{\"message\":\"denied target-key\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(403, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        LlmTargetContext.set(new LlmTargetContext.Target("custom", "target-model", "target-key", baseUrl));
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        var user = new com.aiops.user.SysUser();
        user.setId(123L);
        req.setAttribute(com.aiops.security.AuthInterceptor.ATTR_USER, user);
        var client = client();
        try {
            var controller = new LlmConfigController(llmConfig, client, null, null, quota, null, null);
            var result = controller.testMy(req).getData();
            assertEquals(true, result.get("ok"));
            assertEquals("pong", result.get("chatReply"));
            assertTrue(result.get("hint").toString().contains("403"));
            assertTrue(!result.toString().contains("target-key"));
            assertEquals(1, bodies.size());
        } finally {
            client.close();
        }
    }

    @Test
    void gpt6StreamsToolsAndReplaysResultsWithoutServerStorage() throws Exception {
        String tool = """
            {"status":"completed","output":[{"type":"reasoning","encrypted_content":"opaque","summary":[]},
              {"type":"function_call","status":"completed","call_id":"call_1","name":"list_hosts","arguments":"{}"}],
              "usage":{"input_tokens":10,"output_tokens":4,"total_tokens":14}}
            """.replace("\n", "");
        String answer = """
            {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"pong"}]}]}
            """.trim();
        server.createContext("/responses", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            if (!mapper.readTree(body).path("stream").asBoolean(false)) {
                respond(exchange, answer);
                return;
            }
            boolean second = body.contains("function_call_output");
            String delta = second ? "data: {\"type\":\"response.output_text.delta\",\"delta\":\"pong\"}\n\n" : "";
            respond(exchange, delta + "data: {\"type\":\"response.completed\",\"response\":" + (second ? answer : tool) + "}\n\n");
        });
        when(llmConfig.provider()).thenReturn("openai");
        when(llmConfig.model()).thenReturn("gpt-6.3-astra");
        var client = client();
        try (var presets = org.mockito.Mockito.mockStatic(LlmConfigService.ProviderPreset.class)) {
            presets.when(() -> LlmConfigService.ProviderPreset.byId("openai")).thenReturn(
                new LlmConfigService.ProviderPreset("openai", "test", baseUrl, "", true, "", java.util.Map.of()));
            assertEquals("pong", client.chat(List.of(LlmClient.ChatMessage.user("ping"))));
            var payload = (tools.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"model":"gpt-6.3-astra","reasoning_effort":"max","temperature":0.1,"max_tokens":4096,
                 "messages":[{"role":"user","content":[{"type":"text","text":"check"},{"type":"image_url","image_url":{"url":"data:image/png;base64,YQ=="}}]}],
                 "tools":[{"type":"function","function":{"name":"list_hosts","parameters":{"type":"object"}}}]}
                """);
            var first = client.postStream("/chat/completions", payload, null, null);
            var sent = mapper.readTree(bodies.get(1));
            assertEquals("max", sent.at("/reasoning/effort").asText());
            assertEquals(4096, sent.path("max_output_tokens").asInt());
            assertEquals("list_hosts", sent.at("/tools/0/name").asText());
            assertEquals("input_image", sent.at("/input/0/content/1/type").asText());
            assertTrue(!sent.has("temperature") && !sent.has("stream_options") && !sent.path("store").asBoolean(true));
            assertEquals(14, first.at("/usage/total_tokens").asInt());
            var msg = first.at("/choices/0/message");
            assertEquals("call_1", msg.at("/tool_calls/0/id").asText());
            var messages = (tools.jackson.databind.node.ArrayNode) payload.path("messages");
            messages.add(msg);
            messages.addObject().put("role", "tool").put("tool_call_id", "call_1").put("content", "ok");
            var visible = new StringBuilder();
            var second = client.postStream("/chat/completions", payload, null, delta -> visible.append(delta.content()));
            assertEquals("pong", visible.toString());
            assertEquals("pong", second.at("/choices/0/message/content").asText());
            var replay = mapper.readTree(bodies.get(2)).path("input");
            assertEquals("opaque", replay.at("/1/encrypted_content").asText());
            assertEquals("call_1", replay.at("/3/call_id").asText());
            assertEquals("ok", replay.at("/3/output").asText());
            var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
            var partial = client.postStream("/chat/completions", payload, cancelled::get, delta -> cancelled.set(true));
            assertTrue(cancelled.get());
            assertEquals("pong", partial.at("/choices/0/message/content").asText());
            assertTrue(!partial.at("/choices/0/message").has("tool_calls"));
            org.junit.jupiter.api.Assertions.assertThrows(LlmClient.LlmException.class,
                () -> OpenAiResponses.result(mapper.readTree(tool.replace("completed", "incomplete"))));
        } finally {
            client.close();
        }
    }

    @AfterEach
    void tearDown() {
        LlmTargetContext.clear();
        if (server != null) {
            server.stop(0);
        }
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, String json) throws java.io.IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private OpenAiCompatibleClient client() {
        AppProperties.Llm props = new AppProperties.Llm();
        props.setAllowInsecureBaseUrl(true);
        return new OpenAiCompatibleClient(props, mapper, llmConfig, quota);
    }

    @Test
    @DisplayName("临时目标压过已保存配置：地址、模型、Key 都用传进来的那份")
    void chat_usesTargetInsteadOfSavedConfig() {
        LlmTargetContext.set(new LlmTargetContext.Target(
            "custom", "target-model", "target-key", baseUrl));

        String reply = client().chat(List.of(LlmClient.ChatMessage.user("ping")));

        assertEquals("pong", reply);
        assertEquals(List.of("Bearer target-key"), authHeaders);
        assertTrue(bodies.get(0).contains("\"model\":\"target-model\""),
            "请求体里的模型要是临时目标，实际：" + bodies.get(0));
    }

    @Test
    @DisplayName("临时目标也决定拉模型列表用的是哪个地址")
    void listModels_usesTargetBaseUrl() {
        LlmTargetContext.set(new LlmTargetContext.Target(
            "custom", "target-model", "target-key", baseUrl));

        assertEquals(List.of("target-model"), client().listModels());
        assertEquals(List.of("Bearer target-key"), authHeaders);
    }

    @Test
    @DisplayName("还原后回到已保存配置，不会把临时目标漏给下一个请求")
    void restore_bringsBackSavedConfig() {
        when(llmConfig.provider()).thenReturn("custom");
        when(llmConfig.customBaseUrl()).thenReturn(baseUrl);
        when(llmConfig.model()).thenReturn("saved-model");

        LlmTargetContext.Target previous = LlmTargetContext.current();
        LlmTargetContext.set(new LlmTargetContext.Target(
            "custom", "target-model", "target-key", baseUrl));
        LlmTargetContext.restore(previous);

        assertNull(LlmTargetContext.current());
        client().chat(List.of(LlmClient.ChatMessage.user("ping")));

        assertEquals(List.of("Bearer saved-key"), authHeaders);
        assertTrue(bodies.get(0).contains("\"model\":\"saved-model\""),
            "还原后要用已保存的模型，实际：" + bodies.get(0));
    }
}
