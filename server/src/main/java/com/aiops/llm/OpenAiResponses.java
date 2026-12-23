package com.aiops.llm;

import com.aiops.llm.LlmClient.LlmException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** GPT-6 的函数调用使用 Responses，应用内部仍使用原有消息和工具格式。 */
final class OpenAiResponses {
    private static final ObjectMapper JSON = new ObjectMapper();

    static boolean applies(String provider, JsonNode payload) {
        return "openai".equals(provider) && payload.path("model").asText("").startsWith("gpt-6");
    }

    static ObjectNode request(JsonNode source) {
        ObjectNode body = JSON.createObjectNode();
        body.set("model", source.path("model"));
        body.put("store", false);
        body.putArray("include").add("reasoning.encrypted_content");
        if (source.has("max_tokens")) body.set("max_output_tokens", source.get("max_tokens"));
        if (source.has("reasoning_effort")) body.putObject("reasoning").set("effort", source.get("reasoning_effort"));
        if (source.path("stream").asBoolean(false)) body.put("stream", true);
        ArrayNode input = body.putArray("input");
        for (JsonNode msg : source.path("messages")) {
            String role = msg.path("role").asText("");
            if ("tool".equals(role)) {
                ObjectNode result = input.addObject().put("type", "function_call_output");
                result.set("call_id", msg.path("tool_call_id"));
                result.put("output", msg.path("content").asText(""));
                continue;
            }
            if ("assistant".equals(role) && msg.path("_responseOutput") instanceof ArrayNode items) {
                input.addAll(items);
                continue;
            }
            JsonNode content = msg.path("content");
            if (content.isArray()) {
                ArrayNode parts = input.addObject().put("role", role).putArray("content");
                for (JsonNode part : content) {
                    if ("image_url".equals(part.path("type").asText(""))) {
                        parts.addObject().put("type", "input_image").set("image_url", part.path("image_url").path("url"));
                    } else {
                        parts.addObject().put("type", "input_text").set("text", part.path("text"));
                    }
                }
            } else if (!content.asText("").isEmpty()) {
                input.addObject().put("role", role).set("content", content);
            }
            for (JsonNode call : msg.path("tool_calls")) {
                ObjectNode item = input.addObject().put("type", "function_call");
                item.set("call_id", call.path("id"));
                item.set("name", call.path("function").path("name"));
                item.set("arguments", call.path("function").path("arguments"));
            }
        }
        if (source.has("tools")) {
            ArrayNode tools = body.putArray("tools");
            for (JsonNode tool : source.path("tools")) {
                ObjectNode fn = (ObjectNode) tool.path("function").deepCopy();
                tools.add(fn.put("type", "function").put("strict", false));
            }
            if (source.has("tool_choice")) body.set("tool_choice", source.get("tool_choice"));
        }
        return body;
    }

    static ObjectNode result(JsonNode response) {
        boolean truncated = "incomplete".equals(response.path("status").asText(""));
        if (!response.path("output").isArray() || (!truncated && !"completed".equals(response.path("status").asText("")))) {
            throw new LlmException(LlmException.Kind.UNPARSEABLE, "Responses 未返回完整结果");
        }
        ObjectNode root = JSON.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        ObjectNode message = choice.putObject("message").put("role", "assistant");
        StringBuilder text = new StringBuilder();
        ArrayNode calls = JSON.createArrayNode();
        for (JsonNode item : response.path("output")) {
            switch (item.path("type").asText("")) {
                case "message" -> {
                    for (JsonNode part : item.path("content")) {
                        text.append(part.path("text").asText(part.path("refusal").asText("")));
                    }
                }
                case "function_call" -> {
                    if (truncated || !"completed".equals(item.path("status").asText("completed"))) {
                        throw new LlmException(LlmException.Kind.PERMANENT, "模型工具请求被截断，已停止执行");
                    }
                    ObjectNode call = calls.addObject().put("type", "function");
                    call.set("id", item.path("call_id"));
                    ObjectNode fn = call.putObject("function");
                    fn.set("name", item.path("name"));
                    fn.set("arguments", item.path("arguments"));
                }
            }
        }
        if (!calls.isEmpty()) {
            message.set("tool_calls", calls);
            message.set("_responseOutput", response.path("output"));
        }
        message.put("content", text.toString());
        choice.put("finish_reason", truncated ? "length" : calls.isEmpty() ? "stop" : "tool_calls");
        JsonNode usage = response.path("usage");
        if (usage.isObject()) {
            root.putObject("usage").put("prompt_tokens", usage.path("input_tokens").asLong(0))
                .put("completion_tokens", usage.path("output_tokens").asLong(0))
                .put("total_tokens", usage.path("total_tokens").asLong(0));
        }
        return root;
    }
}
