package com.aiops.ssh;

import com.aiops.llm.LlmClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 把管理员的口语化需求翻译成命令护栏规则。
 *
 * <p><b>只产出建议，不落库、不生效。</b> 规则过宽会拦掉正常运维、过窄又形同虚设，
 * 必须由管理员看过再决定要不要加 —— 所以这里返回的是候选，不是最终配置。
 */
@Component
public class GuardRuleAdvisor {

    private static final Logger log = LoggerFactory.getLogger(GuardRuleAdvisor.class);

    private static final String SYSTEM_PROMPT = """
        你是命令护栏规则助手。管理员会用日常口语描述想拦截或放行的操作，
        你要把它翻译成护栏规则。

        三类规则：
        - deny（永不执行）：命中的命令任何模式都拒绝。只用于绝对不允许的操作。
        - ask（必须确认）：命中的命令需要人工确认后才执行。用于危险但有时确实需要做的操作。
        - allow（预先放行）：只有「不打扰」模式会用到，用来放行本需确认的普通写操作。

        规则是一段**命令子串**，运行时判断命令行里是否包含这段文字。要求：
        1. 覆盖该操作的常见写法；不同服务名、不同路径要分别列出来。
        2. 不要用过宽的词——只写 "rm" 会拦掉所有删除操作，应该写 "rm -rf /var/lib/mysql" 这种具体形态。
        3. 拿不准算不算绝对禁止时放进 ask，不要放进 deny。
        4. 宁可少而准：覆盖不到最多是漏拦，规则过宽会直接让正常运维做不下去。

        只输出 JSON，不要任何解释文字，格式：
        {"explain":"一句话复述你理解的需求","deny":[],"ask":[],"allow":[]}
        """;

    private final LlmClient llm;
    private final ObjectMapper json = new ObjectMapper();

    public GuardRuleAdvisor(LlmClient llm) {
        this.llm = llm;
    }

    /** 建议结果。explain 用来让管理员确认「AI 理解得对不对」。 */
    public record Suggestion(String explain, List<String> deny,
                             List<String> ask, List<String> allow) {
    }

    public Suggestion advise(String requirement) {
        if (requirement == null || requirement.isBlank()) {
            throw new IllegalArgumentException("请先描述你要拦截或放行的操作");
        }
        String text = llm.chat(List.of(
            LlmClient.ChatMessage.system(SYSTEM_PROMPT),
            LlmClient.ChatMessage.user("管理员的需求：" + requirement.trim())
        ));
        return parse(text);
    }

    /** 模型可能包一层 ```json 代码块或带前后缀文字，这里只取第一个 JSON 对象。 */
    Suggestion parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("模型没有返回内容");
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("模型返回的内容里没有找到规则（不是合法 JSON）");
        }
        String body = text.substring(start, end + 1);
        try {
            JsonNode root = json.readTree(body);
            return new Suggestion(
                root.path("explain").asText(""),
                readList(root, "deny"),
                readList(root, "ask"),
                readList(root, "allow"));
        } catch (Exception e) {
            log.warn("解析护栏建议失败：{}", e.getMessage());
            throw new IllegalStateException("模型返回的规则无法解析，请换一种说法重试");
        }
    }

    private static List<String> readList(JsonNode root, String field) {
        List<String> out = new ArrayList<>();
        JsonNode arr = root.path(field);
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                String s = n.asText("").trim();
                if (!s.isEmpty() && out.size() < MAX_PER_LIST) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    /** 单类规则最多接受多少条：再多就不是「简单说说」能覆盖的范围了。 */
    private static final int MAX_PER_LIST = 20;
}
