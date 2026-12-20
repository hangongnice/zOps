package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 模型列表接口的容错。
 *
 * <p>{@code data} 不能直接强转成 ArrayNode。OpenAI 兼容网关并不都规规矩矩返回
 * 数组：有的在 200 里塞一个错误对象，有的把列表包在别的字段里。一强转就抛
 * 未捕获的 ClassCastException，设置页「测试连接 / 刷新模型」只看到「服务端出错了」，
 * 用户无从判断是地址填错还是厂商不支持。
 *
 * <p>真起一个本地 HTTP 服务来测，因为要验的正是「上游返回怪东西时我们怎么表现」。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpenAiCompatibleClientModelsTest {

    @Mock
    private LlmConfigService llmConfig;

    private final FreeModelQuotaService quota =
        org.mockito.Mockito.mock(FreeModelQuotaService.class);

    private HttpServer server;
    private String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        when(llmConfig.provider()).thenReturn("custom");
        when(llmConfig.customBaseUrl()).thenReturn(baseUrl);
        when(llmConfig.apiKey()).thenReturn("test-key");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 让 /models 固定返回一段 JSON 原文。 */
    private void serveModels(String json) {
        server.createContext("/models", exchange -> {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
    }

    private OpenAiCompatibleClient client() {
        AppProperties.Llm props = new AppProperties.Llm();
        props.setAllowInsecureBaseUrl(true);
        return new OpenAiCompatibleClient(props, mapper, llmConfig, quota);
    }

    @Test
    @DisplayName("正常返回：解析出模型 id 并排序")
    void listModels_parsesArray() {
        serveModels("{\"data\":[{\"id\":\"z-model\"},{\"id\":\"a-model\"}]}");

        List<String> ids = client().listModels();

        assertEquals(List.of("a-model", "z-model"), ids);
    }

    @Test
    @DisplayName("data 不是数组：给可行动提示，而不是 ClassCastException")
    void listModels_dataIsNotArray_friendlyError() {
        serveModels("{\"data\":{\"message\":\"bad request\"}}");

        LlmException e = assertThrows(LlmException.class, () -> client().listModels());

        assertEquals(LlmException.Kind.PERMANENT, e.getKind());
        assertTrue(e.getMessage().contains("data 不是数组"),
            "提示要说清是返回格式不对，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("data 缺失：同样给可行动提示，不崩")
    void listModels_dataMissing_friendlyError() {
        serveModels("{\"error\":{\"message\":\"invalid api key\"}}");

        LlmException e = assertThrows(LlmException.class, () -> client().listModels());

        assertEquals(LlmException.Kind.PERMANENT, e.getKind());
        assertFalse(e.getMessage() == null || e.getMessage().isBlank(), "必须有可读的提示");
    }

    @Test
    @DisplayName("数组里混着没有 id 的条目：跳过，不塞空串")
    void listModels_skipsEntriesWithoutId() {
        serveModels("{\"data\":[{\"id\":\"good\"},{\"object\":\"model\"},{\"id\":\"\"}]}");

        assertEquals(List.of("good"), client().listModels());
    }
}
