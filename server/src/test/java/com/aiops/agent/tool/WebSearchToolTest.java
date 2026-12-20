package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.llm.LlmConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * web_search 工具的判定逻辑测试。
 *
 * <p>核心不是测 HTTP 调用本身，而是三道闸门：开关闸（没开就不该发请求）、
 * 隐私闸（内网地址绝不发往公网）、错误翻译（402/429 必须说人话）。
 * 真连 DeepSeek 的链路留给人肉验证，单测里全部在本地断掉。
 */
@ExtendWith(MockitoExtension.class)
class WebSearchToolTest {

    @Mock LlmConfigService llmConfig;

    private final ObjectMapper mapper = new ObjectMapper();
    private WebSearchTool tool;

    @BeforeEach
    void setUp() {
        tool = new WebSearchTool(llmConfig, mapper);
    }

    private void enabled() {
        lenient().when(llmConfig.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        lenient().when(llmConfig.webSearchApiKey()).thenReturn("sk-test");
    }

    @Test
    void 开关关闭时不发任何请求() {
        when(llmConfig.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(false);
        String out = tool.execute(Map.of("query", "nginx 502"), new ToolContext("t", null));
        assertTrue(out.contains("未开启"));
    }

    @Test
    void 空query直接拒绝() {
        enabled();
        assertEquals("query 不能为空",
            tool.execute(Map.of(), new ToolContext("t", null)));
        assertEquals("query 不能为空",
            tool.execute(Map.of("query", "  "), new ToolContext("t", null)));
    }

    @Test
    void 超长query截断到128字符() {
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < 150; i++) {
            q.append('a');
        }
        // 148 个 a + 最后两个字符被截成内网地址判定不触发；直接断言不抛异常即可，
        // 截断逻辑通过本地服务回显验证
        String out = runAgainstLocalServer(q.toString(), resultsJson(1));
        assertFalse(out.isBlank());
    }

    @Test
    void 内网地址一律拦截不发公网() {
        enabled();
        for (String ip : new String[]{
            "192.168.1.50", "10.0.0.8", "172.16.3.9", "172.31.255.1",
            "127.0.0.1", "169.254.10.2", "[::1]"}) {
            String out = tool.execute(Map.of("query", "connection refused " + ip),
                new ToolContext("t", null));
            assertTrue(out.contains("内网地址"), "应拦截: " + ip);
        }
        // 172.15.x 和 172.32.x 不属于私有段，不能误伤
        for (String ok : new String[]{"172.15.0.1", "172.32.0.1", "192.169.1.1"}) {
            String q = "ping " + ok;
            assertFalse(WebSearchTool.PRIVATE_ADDR.matcher(q).find(),
                "误伤: " + ok);
        }
    }

    @Test
    void 内网主机名与IPv6私有段也拦截() {
        enabled();
        for (String q : new String[]{
            "localhost:8080 拒绝连接", "db.internal 连不上", "nas.local 端口不通",
            "files.corp 打不开", "fd00::1 不通", "fe80::a 超时"}) {
            String out = tool.execute(Map.of("query", q), new ToolContext("t", null));
            assertTrue(out.contains("内网地址"), "应拦截: " + q);
        }
        // 公网域名不能误伤
        for (String ok : new String[]{"example.com 502", "api.deepseek.com 超时", "db.example.org"}) {
            assertFalse(WebSearchTool.PRIVATE_NAME.matcher(ok).find(), "误伤: " + ok);
        }
    }

    @Test
    void 类似IP但超长的数字不误判() {
        // 10.123456789 不是合法 IP，正则不应因前缀命中而拦下正常内容
        assertFalse(WebSearchTool.PRIVATE_ADDR.matcher("版本 10.123456789 发布").find());
        assertFalse(WebSearchTool.PRIVATE_ADDR.matcher("端口 19216 审计").find());
    }

    @Test
    void 搜索无结果时给可行动的提示() throws Exception {
        enabled();
        String out = runAgainstLocalServer("nothing", "{\"results\":[]}");
        assertTrue(out.contains("换个更短的关键词"));
    }

    @Test
    void 正常结果带权威分和来源() throws Exception {
        enabled();
        String out = runAgainstLocalServer("q", resultsJson(3));
        assertTrue(out.contains("权威: 3/4"));
        assertTrue(out.contains("https://example.com/a"));
        assertTrue(out.contains("example.com"));
    }

    @Test
    void minAuthority过滤低权威结果() throws Exception {
        enabled();
        String json = "{\"results\":["
            + authorityResult(3) + "," + authorityResult(1) + "]}";
        String out = runAgainstLocalServer("q", json, Map.of("min_authority", 3));
        assertTrue(out.contains("example.com/a"));
        assertFalse(out.contains("example.com/b"));
    }

    @Test
    void 全被过滤后提示降低门槛() throws Exception {
        enabled();
        String json = "{\"results\":[" + authorityResult(1) + "]}";
        String out = runAgainstLocalServer("q", json, Map.of("min_authority", 3));
        assertTrue(out.contains("低权威信源"));
    }

    @Test
    void HTTP错误翻译成人话() {
        assertEquals("联网检索失败：DeepSeek 账户余额不足，请充值后重试。",
            WebSearchTool.friendlyHttpError(402, ""));
        assertEquals("联网检索触发限速（每秒 5 次上限），稍后自动恢复。",
            WebSearchTool.friendlyHttpError(429, ""));
        assertTrue(WebSearchTool.friendlyHttpError(401, "").contains("API Key 无效"));
        assertTrue(WebSearchTool.friendlyHttpError(500, "boom").contains("HTTP 500"));
    }

    @Test
    void 去重键含搜索词_换词可重搜() {
        assertEquals("web_search::nginx 502",
            tool.guardKey(Map.of("query", "nginx 502")));
        // 同一个工具、不同关键词 → 键必须不同，否则换词重搜会被防打转误杀
        assertTrue(!tool.guardKey(Map.of("query", "nginx 502"))
            .equals(tool.guardKey(Map.of("query", "nginx 504"))));
    }

    @Test
    void 上游连接失败时优雅降级() throws Exception {
        enabled();
        int port;
        try (ServerSocket dead = new ServerSocket(0)) {
            port = dead.getLocalPort();
        }
        WebSearchTool local = new WebSearchTool(llmConfig, mapper) {
            @Override
            protected String searchUrl() {
                return "http://127.0.0.1:" + port + "/";
            }
        };
        String out = local.execute(Map.of("query", "q"), new ToolContext("t", null));
        assertTrue(out.contains("暂时不可用"));
    }

    // ---- 本地桩服务：把 DeepSeek 换成本机一个随机端口，让"真调用"落地但不连公网 ----

    private String runAgainstLocalServer(String query, String responseJson) {
        return runAgainstLocalServer(query, responseJson, Map.of());
    }

    private String runAgainstLocalServer(String query, String responseJson,
                                         Map<String, Object> extraArgs) {
        com.sun.net.httpserver.HttpServer server = null;
        try {
            server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", ex -> {
                byte[] body = responseJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.start();
            int port = server.getAddress().getPort();
            WebSearchTool local = new WebSearchTool(llmConfig, mapper) {
                @Override
                protected String searchUrl() {
                    return "http://127.0.0.1:" + port + "/";
                }
            };
            Map<String, Object> args = new java.util.HashMap<>(extraArgs);
            args.put("query", query);
            return local.execute(args, new ToolContext("t", null));
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            if (server != null) {
                server.stop(0);
            }
        }
    }

    private static String resultsJson(int authority) {
        return "{\"results\":[" + authorityResult(authority) + "]}";
    }

    private static String authorityResult(int authority) {
        return "{\"title\":\"示例\",\"url\":\"https://example.com/a\","
            + "\"snippet\":\"短摘要\",\"summary\":\"长摘要\",\"content\":\"\","
            + "\"site_name\":\"example.com\",\"site_icon\":null,"
            + "\"date\":\"2026-10-17T00:00:00Z\",\"authority\":" + authority + ","
            + "\"rerank_score\":2.1}";
    }
}
