package com.aiops.agent;

import com.aiops.agent.AgentLoop.Msg;
import com.aiops.agent.tool.AgentTool;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient.LlmException;
import com.aiops.llm.LlmConfigService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Conversation serialization, history limits and token accounting. */
@Component
public class ConversationWindowManager {
    private final AppProperties.Llm llmProps;
    private final LlmConfigService llmConfig;
    private final ObjectMapper mapper;

    public ConversationWindowManager(AppProperties.Llm llmProps, LlmConfigService llmConfig, ObjectMapper mapper) {
        this.llmProps = llmProps;
        this.llmConfig = llmConfig;
        this.mapper = mapper;
    }
    /** 思考模式下历史 assistant 消息缺 reasoning_content 时的兜底占位符（空串会被 API 拒绝）。 */
    static final String REASONING_PLACEHOLDER = "（历史思考内容不可用）";

    /** 额度快用完时给模型的收尾提醒（先提醒收敛，再硬停）。 */
    static final String BUDGET_WRAPUP_NOTICE = "[系统提醒] 本次任务已经用掉大部分时间/轮次额度。"
        + "请优先收尾：给出当前结论、已完成的部分、还没做完的部分和下一步建议，不要再开新的方向。";

    // 裁剪必须显式把头部 system 消息放回：keep 只统计非 system 条数，
    // 而 skip 在整个 list 上计算，直接 subList(total-keep, total) 会把开头一起裁掉。
    void trimHistory(List<Msg> history, int maxMessages) {
        if (maxMessages > 0 && history.size() > maxMessages) {
            trimByCount(history, maxMessages);
        }
        // 条数不是质量指标：一条工具结果就能到几千 token。
        // 再按 token 预算从尾部回填，避免长会话/多主机直接把模型打 400。
        trimByTokens(history, historyTokenBudget());
    }

    private static void trimByCount(List<Msg> history, int maxMessages) {
        boolean hasSystem = !history.isEmpty() && "system".equals(history.get(0).role);
        int systemCount = hasSystem ? 1 : 0;
        int keep = maxMessages - systemCount;
        if (keep <= 0) {
            while (history.size() > systemCount) {
                history.remove(history.size() - 1);
            }
            return;
        }

        int total = history.size();
        int skip = total - keep;

        while (skip < total && "tool".equals(history.get(skip).role)) {
            skip++;
        }

        List<Msg> kept = new ArrayList<>();
        if (hasSystem) {
            kept.add(history.get(0));
        }
        kept.addAll(history.subList(Math.max(skip, systemCount), total));
        history.clear();
        history.addAll(kept);
    }

    /** 留给历史的 token 预算：上下文窗口的 60%，扣除系统提示/工具定义/输出预留。 */
    private int historyTokenBudget() {
        int window = llmConfig == null ? 0 : llmConfig.contextWindow();
        if (window <= 0) window = llmProps.getContextWindow();
        if (window <= 0) {
            return 0;
        }
        return Math.max(4000, (int) (window * 0.6) - 12000);
    }

    static void trimByTokens(List<Msg> history, int maxTokens) {
        if (maxTokens <= 0 || history.isEmpty()) {
            return;
        }

        boolean hasSystem = "system".equals(history.get(0).role);
        int start = hasSystem ? 1 : 0;

        int budget = 0;
        int keepFrom = history.size();
        for (int i = history.size() - 1; i >= start; i--) {
            int cost = TokenEstimator.estimateMessage(history.get(i));
            if (budget + cost > maxTokens) {
                break;
            }
            budget += cost;
            keepFrom = i;
        }

        // 一条都放不下时至少保留最新一条，不能把本轮问题也裁掉。
        boolean nothingFits = keepFrom >= history.size();
        if (nothingFits && history.size() > start) {
            keepFrom = history.size() - 1;
        }

        // 不能从 tool 消息开始：把它对应的 assistant(tool_calls) 一起保留，
        // 否则模型会收到一条没有调用方的工具结果，直接报协议错误。
        while (keepFrom > start && "tool".equals(history.get(keepFrom).role)) {
            keepFrom--;
        }

        if (keepFrom > start || nothingFits) {
            List<Msg> kept = new ArrayList<>();
            if (hasSystem) {
                kept.add(history.get(0));
            }
            kept.addAll(history.subList(keepFrom, history.size()));
            history.clear();
            history.addAll(kept);
        }
    }

    /**
     * 当前模型是不是「思考模式」：这类模型要求把历史 assistant 消息的
     * reasoning_content 原样回传，缺一条就 400。
     *
     * <p>按厂商 / 模型名判断，避免给普通模型发它不认识的字段。
     */
    private boolean needsReasoningEcho() {
        String provider = llmConfig.provider() == null ? "" : llmConfig.provider().toLowerCase();
        String model = llmConfig.model() == null ? "" : llmConfig.model().toLowerCase();
        String effort = llmConfig.effort() == null ? "" : llmConfig.effort();
        return provider.contains("deepseek")
            || model.contains("deepseek-v4")
            || model.contains("deepseek-reasoner")
            || model.contains("deepseek-r1")
            || model.contains("qwq")
            || model.contains("kimi-k")
            || model.contains("glm") && model.contains("think")
            || !effort.isBlank();
    }

    /** 把提醒追加到最近一条工具结果里（不新增消息，不破坏角色交替，缓存也安全）。 */
    static boolean injectControlNotice(List<Msg> history, String notice) {
        for (int i = history.size() - 1; i >= 0; i--) {
            Msg m = history.get(i);
            if ("tool".equals(m.role) && m.content != null) {
                if (m.content.contains(notice)) {
                    return false;
                }
                m.content = m.content + "\n\n" + notice;
                return true;
            }
        }
        return false;
    }
    /** 给历史里所有缺 reasoning_content 的 assistant 消息补非空占位符；返回是否有改动。 */
    static boolean backfillReasoning(List<Msg> history) {
        boolean changed = false;
        for (Msg m : history) {
            if ("assistant".equals(m.role)
                && (m.reasoningContent == null || m.reasoningContent.isBlank())) {
                m.reasoningContent = REASONING_PLACEHOLDER;
                changed = true;
            }
        }
        return changed;
    }

    ObjectNode buildModelPayload(List<Msg> history, Map<String, AgentTool> tools) {
        String model = llmConfig.model();
        if (model == null || model.isBlank()) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "尚未选择模型，请在「模型设置 → 模型连接」选择或填写模型 ID");
        }
        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", model);
        payload.put("temperature", llmProps.getTemperature());
        payload.put("max_tokens", llmProps.getMaxTokens());

        String effort = com.aiops.llm.LlmThinkingContext.get();
        if (effort == null || effort.isBlank()) {
            effort = llmConfig.effort();
        }
        if (effort != null && !effort.isBlank()) {
            payload.put("reasoning_effort", effort);
        }

        ArrayNode msgs = payload.putArray("messages");
        for (Msg m : history) {
            ObjectNode o = msgs.addObject();
            o.put("role", m.role);
            if (m.toolCallId != null) {
                o.put("tool_call_id", m.toolCallId);
            }
            if (m.images != null && !m.images.isEmpty()) {
                // 多模态消息：文本 + 图片（OpenAI 兼容的 content 数组）
                ArrayNode parts = o.putArray("content");
                if (m.content != null && !m.content.isBlank()) {
                    ObjectNode textPart = parts.addObject();
                    textPart.put("type", "text");
                    textPart.put("text", m.content);
                }
                for (String url : m.images) {
                    ObjectNode imgPart = parts.addObject();
                    imgPart.put("type", "image_url");
                    ObjectNode imageUrl = imgPart.putObject("image_url");
                    imageUrl.put("url", url);
                }
            } else if (m.content != null) {
                o.put("content", m.content);
            } else {
                o.putNull("content");
            }
            if (m.toolCallsJson != null) {
                o.set("tool_calls", mapper.readTree(m.toolCallsJson));
                if (m.responseOutput != null) o.set("_responseOutput", m.responseOutput);
            }

            if (m.reasoningContent != null && !m.reasoningContent.isBlank()) {
                o.put("reasoning_content", m.reasoningContent);
            } else if ("assistant".equals(m.role) && needsReasoningEcho()) {
                // DeepSeek V4 / Kimi 等思考模式：历史里的 assistant 消息必须带
                // 非空的 reasoning_content，否则整轮请求 400。旧会话（升级前或换过
                // 非思考模型）里没有这段内容，只能用非空占位符兜底 —— 空串会被拒。
                o.put("reasoning_content", REASONING_PLACEHOLDER);
            }
        }

        if (!tools.isEmpty()) {
            payload.set("tools", buildToolsArray(tools));
            payload.put("tool_choice", "auto");
        }
        return payload;
    }

    private ArrayNode buildToolsArray(Map<String, AgentTool> tools) {
        ArrayNode toolArr = mapper.createArrayNode();
        for (AgentTool t : tools.values()) {
            ObjectNode item = toolArr.addObject();
            item.put("type", "function");
            ObjectNode fn = item.putObject("function");
            fn.put("name", t.name());
            fn.put("description", t.description());
            ObjectNode params = fn.putObject("parameters");
            params.put("type", "object");
            ObjectNode propsNode = params.putObject("properties");
            for (Map.Entry<String, Object> e : t.parameters().entrySet()) {
                propsNode.set(e.getKey(), mapper.valueToTree(e.getValue()));
            }
            ArrayNode req = params.putArray("required");
            List<String> requiredNames = t.requiredParams();
            for (int i = 0; i < requiredNames.size(); i++) {
                req.add(requiredNames.get(i));
            }
        }
        return toolArr;
    }

    UsageStat computeUsageStat(UsageAccumulator acc, List<Msg> history,
                                       Map<String, AgentTool> tools) {
        TokenEstimator.Breakdown bd =
            TokenEstimator.estimateContext(history, buildToolsArray(tools).toString());
        return new UsageStat(
            llmConfig.model(),
            acc.promptSum(),
            acc.completionSum(),
            acc.promptSum() + acc.completionSum(),
            acc.cachedTokens(),
            acc.reasoningTokens(),
            acc.lastPromptTokens(),
            llmConfig.contextWindow(),
            bd.getSystemTokens(),
            bd.getToolsTokens(),
            bd.getMessageTokens());
    }

    UsageStat finalStat(UsageAccumulator acc, List<Msg> history, Map<String, AgentTool> tools) {
        return acc.last() != null ? acc.last() : computeUsageStat(acc, history, tools);
    }

    static final class UsageAccumulator {
        private int rounds;
        private int promptSum;
        private int completionSum;
        private int lastPromptTokens;
        private int cachedSum;
        private int reasoningSum;
        private UsageStat last;
        private boolean cachedMissing;
        private boolean reasoningMissing;

        void remember(UsageStat stat) {
            this.last = stat;
        }

        UsageStat last() {
            return last;
        }

        void addRound(JsonNode usage) {
            if (usage == null || !usage.isObject()) {
                return;
            }
            rounds++;
            lastPromptTokens = usage.path("prompt_tokens").asInt(0);
            promptSum += lastPromptTokens;
            completionSum += usage.path("completion_tokens").asInt(0);

            Integer cached = optInt(usage, "prompt_cache_hit_tokens");
            if (cached == null) {
                cached = optInt(usage.path("prompt_tokens_details"), "cached_tokens");
            }
            if (cached == null) {
                cachedMissing = true;
            } else {
                cachedSum += cached;
            }

            Integer reasoning = optInt(usage.path("completion_tokens_details"), "reasoning_tokens");
            if (reasoning == null) {
                reasoningMissing = true;
            } else {
                reasoningSum += reasoning;
            }
        }

        int promptSum() {
            return promptSum;
        }

        int completionSum() {
            return completionSum;
        }

        int lastPromptTokens() {
            return lastPromptTokens;
        }

        Integer cachedTokens() {
            return rounds > 0 && !cachedMissing ? cachedSum : null;
        }

        Integer reasoningTokens() {
            return rounds > 0 && !reasoningMissing ? reasoningSum : null;
        }
    }

    private static Integer optInt(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode v = node.path(field);
        return v.isNumber() ? v.asInt() : null;
    }
}
