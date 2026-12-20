package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 流式调用的端到端行为：真起一个本地 HTTP 服务按 SSE 格式吐帧，
 * 验证「逐块回调 + 拼回完整响应 + 请求确实带了 stream:true」这条链是通的。
 *
 * <p>只测拼装器不够 —— 真实上游的帧以换行分隔、data: 前缀、心跳注释混在其中，
 * 这些都要在 HTTP 层走一遍才算数。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpenAiCompatibleClientStreamTest {

    @Mock
    private LlmConfigService llmConfig;

    private final FreeModelQuotaService quota =
        org.mockito.Mockito.mock(FreeModelQuotaService.class);

    private HttpServer server;
    private String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();
    private final AtomicInteger requestCount = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        when(llmConfig.provider()).thenReturn("custom");
        when(llmConfig.customBaseUrl()).thenReturn(baseUrl);
        when(llmConfig.apiKey()).thenReturn("test-key");
        when(llmConfig.model()).thenReturn("test-model");
        when(quota.reserveRequest(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
            .thenAnswer(inv -> new FreeModelQuotaService.Reservation(inv.getArgument(0),
                java.time.LocalDate.now(), inv.getArgument(1)));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private OpenAiCompatibleClient client() {
        AppProperties.Llm props = new AppProperties.Llm();
        // 测试用本地 HTTP 服务，模拟开发环境
        props.setAllowInsecureBaseUrl(true);
        return new OpenAiCompatibleClient(props, mapper, llmConfig, quota);
    }

    /** 起一个按给定 SSE 行吐出内容的服务；每行之间刻意 sleep，让分片真的分开到达。 */
    private void serveSse(String... dataLines) {
        server.createContext("/chat/completions", exchange -> {
            requestCount.incrementAndGet();
            lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8));

            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                for (String line : dataLines) {
                    os.write(("data: " + line + "\n\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } catch (Exception ignored) {
                // 客户端提前断开（取消用例）属于预期
            }
        });
        server.start();
    }

    private static String frame(String deltaJson) {
        return "{\"choices\":[{\"index\":0,\"delta\":" + deltaJson + "}]}";
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void 非流式专家请求挂住时_中断会关闭连接而非等待整段超时() throws Exception {
        var headers = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var finished = new java.util.concurrent.CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        server.createContext("/chat/completions", exchange -> {
            requestCount.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            headers.countDown();
            try { release.await(4, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        OpenAiCompatibleClient client = client();
        Thread worker = Thread.ofVirtual().start(() -> {
            try { client.chat(List.of(LlmClient.ChatMessage.user("检查资源"))); }
            catch (Throwable error) { failure.set(error); }
            finally { finished.countDown(); }
        });
        try {
            assertTrue(headers.await(2, java.util.concurrent.TimeUnit.SECONDS));
            worker.interrupt();
            assertTrue(finished.await(2, java.util.concurrent.TimeUnit.SECONDS), "停止不得等待上游正文自然结束");
            assertTrue(failure.get() instanceof LlmException);
            assertEquals(1, requestCount.get(), "取消不能触发模型重试");
        } finally {
            release.countDown(); worker.interrupt(); worker.join(1000); client.close();
        }
    }

    @Test
    void 逐块回调正文增量_拼回后与非流式一致() {
        serveSse(
            frame("{\"content\":\"正在看磁盘\"}"),
            frame("{\"content\":\"：已用 98%\"}"),
            "[DONE]");

        List<String> chunks = new ArrayList<>();
        ObjectNode result = client().postStream("/chat/completions",
            mapper.createObjectNode(), null, d -> chunks.add(d.content()));

        assertEquals(List.of("正在看磁盘", "：已用 98%"), chunks);
        assertEquals("正在看磁盘：已用 98%",
            result.path("choices").path(0).path("message").path("content").asText(""));
    }

    @Test
    void 请求体自动带上流式开关与用量统计() {
        serveSse(frame("{\"content\":\"好\"}"), "[DONE]");

        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", "test-model");
        client().postStream("/chat/completions", payload, null, d -> {
        });

        JsonNode sent = mapper.readTree(lastRequestBody.get());
        assertTrue(sent.path("stream").asBoolean(false));
        assertTrue(sent.path("stream_options").path("include_usage").asBoolean(false));
        assertEquals("test-model", sent.path("model").asText(""));
    }

    @Test
    void 渠道不认stream_options时自动改发不带用量统计的流式请求() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/chat/completions", exchange -> {
            calls.incrementAndGet();
            lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8));
            if (calls.get() == 1) {
                byte[] err = ("{\"error\":{\"message\":"
                    + "\"Unrecognized request argument: stream_options\"}}")
                    .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(("data: " + frame("{\"content\":\"仍然流式\"}") + "\n\n" + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();

        List<String> chunks = new ArrayList<>();
        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", "test-model");
        ObjectNode result = client().postStream("/chat/completions", payload, null,
            d -> chunks.add(d.content()));

        assertEquals(List.of("仍然流式"), chunks, "重试后必须仍然走流式");
        assertEquals(2, calls.get(), "只应重试一次");
        JsonNode second = mapper.readTree(lastRequestBody.get());
        assertTrue(second.path("stream").asBoolean(false));
        assertFalse(second.has("stream_options"), "第二次请求不应再带 stream_options");
        assertEquals("仍然流式",
            result.path("choices").path(0).path("message").path("content").asText(""));
    }

    @Test
    void 思考与正文分路回调_不会混在一起() {
        serveSse(
            frame("{\"reasoning_content\":\"先看日志\"}"),
            frame("{\"content\":\"磁盘满了\"}"),
            "[DONE]");

        List<String> thinking = new ArrayList<>();
        List<String> content = new ArrayList<>();
        client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {
            if (!d.reasoning().isEmpty()) {
                thinking.add(d.reasoning());
            }
            if (!d.content().isEmpty()) {
                content.add(d.content());
            }
        });

        assertEquals(List.of("先看日志"), thinking);
        assertEquals(List.of("磁盘满了"), content);
    }

    @Test
    void 心跳注释与空行被跳过_不打断回调() {
        serveSse(
            ": keep-alive",
            "",
            frame("{\"content\":\"甲\"}"),
            ": ping",
            frame("{\"content\":\"乙\"}"),
            "[DONE]");

        List<String> chunks = new ArrayList<>();
        client().postStream("/chat/completions", mapper.createObjectNode(), null,
            d -> chunks.add(d.content()));

        assertEquals(List.of("甲", "乙"), chunks);
    }

    @Test
    void 取消标志置位后立刻停止读取_不再回调后续分片() {
        serveSse(
            frame("{\"content\":\"第一片\"}"),
            frame("{\"content\":\"第二片\"}"),
            frame("{\"content\":\"第三片\"}"),
            "[DONE]");

        AtomicBoolean stop = new AtomicBoolean(false);
        List<String> chunks = new ArrayList<>();
        ObjectNode result = client().postStream("/chat/completions",
            mapper.createObjectNode(), stop::get, d -> {
                chunks.add(d.content());
                stop.set(true);
            });

        assertEquals(List.of("第一片"), chunks);
        // 已到达的部分仍要拼装出来，AgentLoop 才能把它记进对话历史
        assertEquals("第一片",
            result.path("choices").path(0).path("message").path("content").asText(""));
    }

    @Test
    void 非2xx按原口径分类并抛出_瞬时错误可重试() {
        server.createContext("/chat/completions", exchange -> {
            byte[] body = "{\"error\":{\"message\":\"rate limited\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        LlmException e = assertThrows(LlmException.class, () ->
            client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {
            }));

        assertEquals(LlmException.Kind.TRANSIENT, e.getKind());
        assertEquals(429, e.getStatusCode());
    }

    @Test
    void 流中途收到错误帧_抛出而不是静默返回空() {
        serveSse(
            frame("{\"content\":\"开头\"}"),
            "{\"error\":{\"message\":\"上游连接被重置\"}}",
            "[DONE]");

        LlmException e = assertThrows(LlmException.class, () ->
            client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {
            }));

        assertTrue(e.getMessage().contains("上游连接被重置"));
    }

    @Test
    void 缺DONE哨兵但流自然断开_照样拿得到已收内容() {
        serveSse(frame("{\"content\":\"说了一半\"}"));

        List<String> chunks = new ArrayList<>();
        ObjectNode result = client().postStream("/chat/completions",
            mapper.createObjectNode(), null, d -> chunks.add(d.content()));

        assertEquals(List.of("说了一半"), chunks);
        assertEquals("说了一半",
            result.path("choices").path(0).path("message").path("content").asText(""));
    }

    /**
     * 上游发完响应头就不吐数据（网关半死、长思考卡住）。
     * HttpRequest.timeout 只覆盖到响应头，读 body 必须另有截止时间，
     * 否则虚拟线程永久阻塞、并发名额不归还，几个这样的请求就能拖垮全站。
     */
    @Test
    @org.junit.jupiter.api.Timeout(value = 5, unit = java.util.concurrent.TimeUnit.SECONDS)
    void 上游挂住不吐数据时_到点中断而不是永久阻塞() {
        server.createContext("/chat/completions", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            // 只发响应头，不写 body、也不主动关闭
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();

        AppProperties.Llm props = new AppProperties.Llm();
        props.setTimeoutSeconds(1);
        props.setAllowInsecureBaseUrl(true);
        OpenAiCompatibleClient c = new OpenAiCompatibleClient(props, mapper, llmConfig, quota);

        LlmException e = assertThrows(LlmException.class, () ->
            c.postStream("/chat/completions", mapper.createObjectNode(), () -> false, d -> {
            }));

        assertTrue(e.getMessage().contains("中断") || e.getMessage().contains("超时"),
            "应给出可行动的失败原因，实际：" + e.getMessage());
    }

    @Test
    void 免费模型用户_流式请求前计数_拿到usage后累计token() {
        serveSse(
            frame("{\"content\":\"好\"}"),
            "{\"choices\":[],\"usage\":{\"prompt_tokens\":10,"
                + "\"completion_tokens\":5,\"total_tokens\":15}}",
            "[DONE]");

        when(llmConfig.usingFreeModel()).thenReturn(true);
        LlmUserContext.set(42L);
        try {
            client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {
            });

            verify(quota).reserveRequest(org.mockito.ArgumentMatchers.eq(42L), org.mockito.ArgumentMatchers.anyLong());
            verify(quota).settle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(15L));
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void missingUsageKeepsTheReservation() {
        serveSse(frame("{\"content\":\"ok\"}"), "[DONE]");
        when(llmConfig.usingFreeModel()).thenReturn(true);
        LlmUserContext.set(42L);
        try {
            client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {});
            verify(quota).reserveRequest(org.mockito.ArgumentMatchers.eq(42L), org.mockito.ArgumentMatchers.anyLong());
            verify(quota, never()).settle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());
        } finally { LlmUserContext.clear(); }
    }

    @Test
    @org.junit.jupiter.api.Timeout(6)
    void 收到内容后上游停滞_正文空闲超时生效() {
        var finish = new java.util.concurrent.CountDownLatch(1);
        serveStalledStream(finish);
        AppProperties.Llm props = new AppProperties.Llm();
        props.setTimeoutSeconds(1);
        props.setAllowInsecureBaseUrl(true);
        AtomicBoolean received = new AtomicBoolean();
        try {
            LlmException failure = assertThrows(LlmException.class, () ->
                new OpenAiCompatibleClient(props, mapper, llmConfig, quota).postStream(
                    "/chat/completions", mapper.createObjectNode(), () -> false,
                    delta -> received.set(true)));
            assertTrue(received.get(), "必须先收到正文，才能验证正文读取而非响应头超时");
            assertTrue(failure.getMessage().contains("超时"));
        } finally { finish.countDown(); }
    }

    @Test
    @org.junit.jupiter.api.Timeout(6)
    void 正文已阻塞时取消_立即关闭流并保留已收到的内容() throws Exception {
        var finish = new java.util.concurrent.CountDownLatch(1);
        var received = new java.util.concurrent.CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        serveStalledStream(finish);
        try {
            var response = workers.submit(() -> client().postStream("/chat/completions",
                mapper.createObjectNode(), cancelled::get, delta -> received.countDown()));
            assertTrue(received.await(2, java.util.concurrent.TimeUnit.SECONDS));
            Thread.sleep(100); // 让读取端进入下一次 readLine 后再取消。
            cancelled.set(true);
            ObjectNode result = response.get(2, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("已收到", result.path("choices").path(0).path("message").path("content").asText());
        } finally {
            finish.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(6)
    void 上游持续心跳时_仍遵守整个任务的总预算() {
        var finish = new AtomicBoolean();
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                while (!finish.get()) {
                    out.write(": heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    try { Thread.sleep(50); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
            } finally { exchange.close(); }
        });
        server.start();
        try (var budget = new com.aiops.common.ExecutionBudget(1)) {
            LlmException failure = assertThrows(LlmException.class, () -> client().postStream(
                "/chat/completions", mapper.createObjectNode(), () -> false, delta -> {}));
            assertTrue(failure.getMessage().contains("总时长"));
        } finally { finish.set(true); }
    }

    private void serveStalledStream(java.util.concurrent.CountDownLatch finish) {
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(("data: " + frame("{\"content\":\"已收到\"}") + "\n\n")
                    .getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { finish.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            } finally { exchange.close(); }
        });
        server.start();
    }

    @Test
    void 免费模型用户_非流式chat也计数并记录token() {
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                + "\"content\":\"ok\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":8,\"completion_tokens\":4,"
                + "\"total_tokens\":12}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        when(llmConfig.usingFreeModel()).thenReturn(true);
        LlmUserContext.set(7L);
        try {
            String answer = client().chat(List.of(LlmClient.ChatMessage.user("你好")));

            assertEquals("ok", answer);
            verify(quota).reserveRequest(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.anyLong());
            verify(quota).settle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(12L));
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void 免费额度不足时_非流式请求不会发出() {
        server.createContext("/chat/completions", exchange -> {
            requestCount.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            exchange.close();
        });
        server.start();

        long userId = 11L;
        when(llmConfig.usingFreeModel()).thenReturn(true);
        when(quota.reserveRequest(org.mockito.ArgumentMatchers.eq(userId), org.mockito.ArgumentMatchers.anyLong()))
            .thenThrow(new LlmException(LlmException.Kind.PERMANENT,
                "今日免费模型调用次数已用完，请在设置里填写自己的 API Key"));
        LlmUserContext.set(userId);
        try {
            LlmException e = assertThrows(LlmException.class,
                () -> client().postJson("/chat/completions", "{}"));

            assertTrue(e.getMessage().contains("今日免费模型"));
            assertEquals(0, requestCount.get(), "额度检查失败时不应发出上游请求");
            verify(quota).reserveRequest(org.mockito.ArgumentMatchers.eq(userId), org.mockito.ArgumentMatchers.anyLong());
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void 免费模型用户_非流式postJson也计数并记录token() {
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                + "\"content\":\"ok\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":6,\"completion_tokens\":3,"
                + "\"total_tokens\":9}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        when(llmConfig.usingFreeModel()).thenReturn(true);
        LlmUserContext.set(13L);
        try {
            JsonNode root = client().postJson("/chat/completions", "{}");

            assertEquals(9, root.path("usage").path("total_tokens").asInt());
            verify(quota).reserveRequest(org.mockito.ArgumentMatchers.eq(13L), org.mockito.ArgumentMatchers.anyLong());
            verify(quota).settle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(9L));
        } finally {
            LlmUserContext.clear();
        }
    }

    @Test
    void 非免费模型用户不占用额度() {
        serveSse(frame("{\"content\":\"好\"}"), "[DONE]");

        LlmUserContext.set(9L);
        try {
            client().postStream("/chat/completions", mapper.createObjectNode(), null, d -> {
            });

            verify(quota, never()).reserveRequest(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong());
            verify(quota, never()).settle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());
        } finally {
            LlmUserContext.clear();
        }
    }
}
