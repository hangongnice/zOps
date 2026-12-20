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
