package com.aiops.llm;

import com.aiops.llm.OpenAiCompatibleClient.StreamChunkAssembler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 流式响应的分片拼装 —— 诊断台「一点点滚出来」的基础。
 *
 * <p>非流式时一次拿到完整 JSON；流式下模型把回复切成上百帧陆续吐出来，
 * 其中工具调用参数尤其碎（每帧可能只有半个参数的字符），必须按 index 攒齐再拼。
 */
class StreamChunkAssemblerTest {

    private StreamChunkAssembler assembler;

    @BeforeEach
    void setUp() {
        assembler = new StreamChunkAssembler();
    }

    /** 一帧增量。deltaJson 就是 choices[0].delta 的内容。 */
    private String chunk(String deltaJson) {
        return "{\"choices\":[{\"index\":0,\"delta\":" + deltaJson + "}]}";
    }

    /** 收尾帧：finish_reason 在 choices[0] 层，不在 delta 里（写进 delta 是协议错误）。 */
    private String finalChunk(String finishReason) {
        return "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\""
            + finishReason + "\"}]}";
    }

    private JsonNode message() {
        return assembler.buildResponse().path("choices").path(0).path("message");
    }

    /** 把 drain 出来的增量按正文拼起来。 */
    private String joinedContent() {
        return assembler.drain().stream()
            .map(StreamChunkAssembler.Delta::content)
            .filter(s -> s != null && !s.isEmpty())
            .reduce("", String::concat);
    }

    @Test
    void 正文分片逐帧透传_拼装后与一次性返回一致() {
        assembler.accept(chunk("{\"content\":\"你好\"}"));
        assembler.accept(chunk("{\"content\":\"，世界\"}"));
        assembler.accept(chunk("{\"content\":\"！\"}"));

        assertEquals("你好，世界！", joinedContent());
        assertEquals("你好，世界！", message().path("content").asText(""));
    }

    @Test
    void 思考内容单独累积_不与正文混在一起() {
        assembler.accept(chunk("{\"reasoning_content\":\"先看看日志\"}"));
        assembler.accept(chunk("{\"reasoning_content\":\"再看进程\"}"));
        assembler.accept(chunk("{\"content\":\"结论是磁盘满了\"}"));

        StringBuilder reasoning = new StringBuilder();
        assembler.drain().forEach(d -> {
            if (d.reasoning() != null) {
                reasoning.append(d.reasoning());
            }
        });

        assertEquals("先看看日志再看进程", reasoning.toString());
        assertEquals("先看看日志再看进程", message().path("reasoning_content").asText(""));
        assertEquals("结论是磁盘满了", message().path("content").asText(""));
    }

    @Test
    void 空帧不产生增量_但不算错误() {
        assertNull(assembler.accept(chunk("{}")));
        assertNull(assembler.accept(chunk("{\"content\":\"\"}")));
        assertNull(assembler.accept(null));
        assertTrue(assembler.drain().isEmpty());
    }

    @Test
    void DONE标记与结束哨兵返回空() {
        assertNull(assembler.accept("[DONE]"));
    }

    @Test
    void 工具参数按帧拼接_分片到达也能拼成完整JSON() {
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\","
            + "\"function\":{\"name\":\"exec_command\",\"arguments\":\"{\\\"command\\\":\"}}]}"));
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":0,"
            + "\"function\":{\"arguments\":\"\\\"df -h\\\"\"}}]}"));
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":0,"
            + "\"function\":{\"arguments\":\"}\"}}]}"));
        assembler.accept(finalChunk("tool_calls"));

        JsonNode calls = message().path("tool_calls");

        assertTrue(calls.isArray());
        assertEquals(1, calls.size());
        assertEquals("call_1", calls.path(0).path("id").asText(""));
        assertEquals("exec_command", calls.path(0).path("function").path("name").asText(""));
        assertEquals("{\"command\":\"df -h\"}", calls.path(0).path("function").path("arguments").asText(""));
        assertTrue(assembler.hasToolCalls());
    }

    @Test
    void 多个工具交错到达_按各自index归位() {
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"c0\","
            + "\"function\":{\"name\":\"a\",\"arguments\":\"{\\\"x\\\":\"}}]}"));
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":1,\"id\":\"c1\","
            + "\"function\":{\"name\":\"b\",\"arguments\":\"{\\\"y\\\":\"}}]}"));
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":0,"
            + "\"function\":{\"arguments\":\"1}\"}}]}"));
        assembler.accept(chunk("{\"tool_calls\":[{\"index\":1,"
            + "\"function\":{\"arguments\":\"2}\"}}]}"));

        JsonNode calls = message().path("tool_calls");

        assertEquals(2, calls.size());
        assertEquals("a", calls.path(0).path("function").path("name").asText(""));
        assertEquals("{\"x\":1}", calls.path(0).path("function").path("arguments").asText(""));
        assertEquals("b", calls.path(1).path("function").path("name").asText(""));
        assertEquals("{\"y\":2}", calls.path(1).path("function").path("arguments").asText(""));
    }

    @Test
    void 结束原因与用量从末帧带出() {
        assembler.accept(chunk("{\"content\":\"查完了\"}"));
        assembler.accept(finalChunk("stop"));
        // include_usage 的末帧：choices 是空数组，用量单独挂在根上
        assembler.accept("{\"choices\":[],\"usage\":{\"prompt_tokens\":120,"
            + "\"completion_tokens\":45,\"total_tokens\":165}}");

        JsonNode root = assembler.buildResponse();

        assertEquals("stop", root.path("choices").path(0).path("finish_reason").asText(""));
        assertEquals(165, root.path("usage").path("total_tokens").asInt());
    }

    @Test
    void 完全没有用量帧时_用量字段缺失而非报错() {
        assembler.accept(chunk("{\"content\":\"短回复\"}"));

        JsonNode usage = assembler.buildResponse().path("usage");

        assertFalse(usage.isMissingNode());
        assertEquals(0, usage.path("total_tokens").asInt(0));
    }

    @Test
    void 非法JSON帧不炸_当作噪声跳过继续() {
        assembler.accept(chunk("{\"content\":\"前\"}"));
        assembler.accept("这不是JSON");
        assembler.accept(chunk("{\"content\":\"后\"}"));

        assertEquals("前后", joinedContent());
    }
}
