package com.aiops.agent;

import com.aiops.agent.AgentLoop.Msg;
import com.aiops.agent.AgentLoop.ApprovalHandler;
import com.aiops.agent.AgentLoop.RoundListener;
import com.aiops.agent.ConversationWindowManager.UsageAccumulator;
import com.aiops.agent.ToolExecutionDispatcher.ToolStep;
import com.aiops.agent.tool.AgentTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.AgentToolRegistry;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient.LlmException;
import com.aiops.llm.OpenAiCompatibleClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import static com.aiops.agent.ConversationWindowManager.*;
import static com.aiops.agent.ToolExecutionDispatcher.skipToolCalls;

/** Round lifecycle, model calls, cancellation and final report assembly. */
@Component
public class AgentLoopOrchestrator {
    private static final Logger log = LoggerFactory.getLogger(AgentLoopOrchestrator.class);
    private static final int MAX_AUTO_ANSWERS = 2;
    private final AppProperties.Agent props;
    private final ObjectMapper mapper;
    private final OpenAiCompatibleClient rawClient;
    private final ConversationWindowManager window;
    private final ToolExecutionDispatcher dispatcher;
    @org.springframework.beans.factory.annotation.Autowired
    private KubeMaterialSessions kubeMaterials;

    public AgentLoopOrchestrator(AppProperties.Agent props, ObjectMapper mapper,
            OpenAiCompatibleClient rawClient, ConversationWindowManager window, ToolExecutionDispatcher dispatcher) {
        this.props = props;
        this.mapper = mapper;
        this.rawClient = rawClient;
        this.window = window;
        this.dispatcher = dispatcher;
    }
    /** 巡检（审计源 INSPECT）是无人值守运行：没有人会回答模型的问题。 */
    static boolean isUnattended(ToolContext ctx) {
        return ctx != null
            && com.aiops.audit.CommandAudit.SOURCE_INSPECT.equals(ctx.auditSource());
    }
    public String run(List<Msg> history, ToolContext ctx,
                      Consumer<AgentEvent> emit, ApprovalHandler approver,
                      RoundListener onRoundComplete, BooleanSupplier cancelled,
                      Supplier<String> inboxDrainer, AgentToolRegistry registry) {
        long start = System.currentTimeMillis();
        // 把事件回调与审批回调带进工具上下文：子代理执行变更时要复用同一条审批链，
        // 也要能把「子代理开始了/结束了」推给前端。
        BooleanSupplier inheritedCancellation = ctx::cancelled;
        BooleanSupplier stopRequested = () -> inheritedCancellation.getAsBoolean()
            || (cancelled != null && cancelled.getAsBoolean());
        ctx = ctx.withEmitter(emit).withApprover(approver).withCancellation(stopRequested);
        Map<String, AgentTool> tools = registry.resolve(ctx);
        List<String> duplicateGuard = new ArrayList<>();

        boolean fixExecuted = false;
        int autoAnswered = 0;

        UsageAccumulator usage = new UsageAccumulator();

        int roundStart = 0;

        // 子代理的轮次上限单独收紧（默认 4），不占用主智能体的长任务额度
        int maxRounds = ctx.maxRounds() != null && ctx.maxRounds() > 0
            ? ctx.maxRounds() : props.getMaxRounds();
        boolean unlimitedRounds = maxRounds <= 0;
        // 「渠道不支持流式」一旦确认，后续轮次都走退路，不必每轮再试错一次
        boolean[] noStream = new boolean[1];
        boolean budgetWarned = false;
        for (int round = 1; unlimitedRounds || round <= maxRounds; round++) {
            roundStart = history.size();
            String stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                emit.accept(new AgentEvent.Final(stopped, round, System.currentTimeMillis() - start,
                        window.finalStat(usage, history, tools)));
                return stopped;
            }

            // 不要等额度耗尽再硬砍，先用一条「收尾提醒」让模型自己收敛，
            // 用户才能在超时前拿到阶段性结论。
            if (!budgetWarned && shouldWarnBudget(start, round, maxRounds)) {
                budgetWarned = injectControlNotice(history, BUDGET_WRAPUP_NOTICE);
            }

            // 「渠道不支持流式」一旦确认，本次排查后续轮次都走退路，不再每轮试错一次
            ModelCall modelCall = callModelWithRetry(history, tools, emit,
                () -> stopRequested.getAsBoolean() || com.aiops.common.ExecutionBudget.expired(), noStream, ctx);
            JsonNode response = modelCall.response();

            usage.addRound(response.path("usage"));

            usage.remember(window.computeUsageStat(usage, history, tools));

            emit.accept(new AgentEvent.Usage(usage.last(), round));

            stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                JsonNode interruptedMessage = response.path("choices").path(0).path("message");
                if (interruptedMessage.isObject() && ctx.taskMode() != TaskMode.MATERIAL) {
                    recordAssistant(history, interruptedMessage);
                    skipToolCalls(history, interruptedMessage.path("tool_calls"), 0, stopped, emit);
                }
                notifyRound(onRoundComplete, history, roundStart);
                emit.accept(new AgentEvent.Final(stopped, round, System.currentTimeMillis() - start,
                    window.finalStat(usage, history, tools)));
                return stopped;
            }

            JsonNode choices = response.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                String msg = "模型没有返回有效结果";
                emit.accept(new AgentEvent.Failed(msg));
                return msg;
            }
            JsonNode message = choices.path(0).path("message");
            String finishReason = choices.path(0).path("finish_reason").asText("");

            String text = OpenAiCompatibleClient.stripThink(message.path("content").asText(""));

            // 流式路径下这两样已经逐片推过了，这里再推一遍界面就会显示成两份。
            // 只有走「一次性调用」退路时（两个标记都为 false）才由这里补推。
            String reasoning = message.path("reasoning_content").asText("");
            if (!modelCall.reasoningPushed() && !reasoning.isBlank()) {
                emit.accept(new AgentEvent.Reasoning(reasoning.strip()));
            }

            DiagnosisReport report = ctx.taskMode() == TaskMode.MATERIAL ? null : extractReport(text);
            String cleanText = report == null ? text : stripReportBlock(text);
            if (!modelCall.textPushed() && !cleanText.isBlank()) {
                emit.accept(new AgentEvent.AssistantText(cleanText));
            }

            JsonNode toolCalls = message.path("tool_calls");
            boolean hasToolCalls = toolCalls.isArray() && !toolCalls.isEmpty();
            if (hasToolCalls && ctx.taskMode() == TaskMode.MATERIAL) {
                String reason = "材料解读不会执行工具。请根据已有材料重新作答。";
                emit.accept(new AgentEvent.Failed(reason));
                return reason;
            }

            if (!hasToolCalls) {
                recordAssistant(history, message);
                if (report != null) {
                    emit.accept(reportEvent(report, ctx.defaultHostId(), fixExecuted));
                }

                // 无人值守巡检：模型停下来提问时不能干等（没人会回答），
                // 按推荐项（或第一项）替它回答后继续跑；最多两次，防反复抛问题。
                if (report == null && autoAnswered < MAX_AUTO_ANSWERS && isUnattended(ctx)) {
                    AutoAnswer.Reply reply = AutoAnswer.pick(text, mapper);
                    if (reply != null) {
                        autoAnswered++;
                        history.add(new Msg("user", reply.text()));
                        notifyRound(onRoundComplete, history, roundStart);
                        emit.accept(new AgentEvent.AutoChoice(reply.note()));
                        continue;
                    }
                }
                String finalText = finalText(cleanText, finishReason);

                if (inboxDrainer != null) {
                    // 用户中途插入的话：这一轮回答已经生成完，把它并入上下文再跑一轮。
                    if (drainInbox(history, inboxDrainer)) {
                        // 这一轮以「插入新问题」结束时，也必须把本轮已产生的助手回复
                        // 与插入的消息交给持久化回调，否则跳过 notifyRound 会导致这段内容不落库。
                        notifyRound(onRoundComplete, history, roundStart);
                        continue;
                    }
                }
                emit.accept(new AgentEvent.Final(finalText, round, System.currentTimeMillis() - start,
                    window.finalStat(usage, history, tools)));
                return finalText;
            }

            var arguments = "tool_calls".equals(finishReason) ? dispatcher.parseBatch(toolCalls, tools) : null;
            if (arguments == null || arguments.isEmpty()) {
                String reason = "模型工具请求不完整或参数无效，本批工具均未执行，请重试。";
                emit.accept(new AgentEvent.Failed(reason));
                return reason;
            }
            recordAssistant(history, message);

            ToolStep toolStep = dispatcher.runToolCalls(history, toolCalls, arguments, ctx, emit, approver,
                tools, duplicateGuard, start, fixExecuted);
            fixExecuted = toolStep.fixExecuted();
            if (toolStep.stopReason() != null) {
                notifyRound(onRoundComplete, history, roundStart);
                emit.accept(new AgentEvent.Final(toolStep.stopReason(), round, System.currentTimeMillis() - start,
                    window.finalStat(usage, history, tools)));
                return toolStep.stopReason();
            }

            stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                notifyRound(onRoundComplete, history, roundStart);
                emit.accept(new AgentEvent.Final(stopped, round, System.currentTimeMillis() - start,
                    window.finalStat(usage, history, tools)));
                return stopped;
            }

            // 工具都执行完了，tool 消息也已按顺序写入历史。此时再并入用户中途插入的话：
            // 既不会破坏 assistant(tool_calls) → tool 的相邻关系，又能让下一轮模型立刻看到。
            // 只在「最终回答」时检查是不够的：AI 长时间在工具循环里跑（比如反复等 docker pull），
            // 用户插入的话会一直读不到，看起来就像没生效。
            drainInbox(history, inboxDrainer);

            notifyRound(onRoundComplete, history, roundStart);

            window.trimHistory(history, props.getMaxHistoryMessages());
            roundStart = 0;
        }

        String msg = "这次排查轮次达到上限（" + maxRounds
            + " 轮），我先停下来汇报目前看到的。你可以接着问，我会继续排查。";
        emit.accept(new AgentEvent.Final(msg, maxRounds, System.currentTimeMillis() - start,
            window.finalStat(usage, history, tools)));
        return msg;
    }
    private static AgentEvent.Report reportEvent(DiagnosisReport report, Long hostId,
                                            boolean fixExecuted) {
        AgentEvent.Report event = new AgentEvent.Report(report.getSeverity(), report.getRootCause(),
            report.getEvidence(), report.getFixCommand(), report.getVerify(), fixExecuted,
            report.getOptions(), report.getRecommend());
        event.verifyExpected = report.getVerifyExpected();
        event.setHostId(hostId);
        return event;
    }

    static String stopReason(ToolContext ctx, long startedAt, AppProperties.Agent props) {
        if (ctx.cancelled()) return "已按你的要求停下来。需要的话我可以接着查。";
        if (com.aiops.common.ExecutionBudget.expired()
                || (!props.isDurationUnlimited() && elapsedSeconds(startedAt) > props.getMaxTotalSeconds())) {
            return "本次任务已达到总时长上限，已停止后续操作；已执行的操作请查看记录。";
        }
        return null;
    }

    static class DiagnosisReport {
        private String verifyExpected;
        public String getVerifyExpected() { return verifyExpected; }
        private final String severity;
        private final String rootCause;
        private final String evidence;
        private final String fixCommand;
        private final String verify;
        private final List<String> options;
        private final String recommend;

        DiagnosisReport(String severity, String rootCause, String evidence,
                        String fixCommand, String verify, List<String> options,
                        String recommend) {
            this.severity = severity;
            this.rootCause = rootCause;
            this.evidence = evidence;
            this.fixCommand = fixCommand;
            this.verify = verify;
            this.options = options;
            this.recommend = recommend;
        }

        String getSeverity() {
            return severity;
        }

        String getRootCause() {
            return rootCause;
        }

        String getEvidence() {
            return evidence;
        }

        String getFixCommand() {
            return fixCommand;
        }

        String getVerify() {
            return verify;
        }

        List<String> getOptions() {
            return options;
        }

        String getRecommend() {
            return recommend;
        }
    }

    private static final java.util.regex.Pattern REPORT_BLOCK =
        java.util.regex.Pattern.compile("---REPORT---([\\s\\S]*?)---END---");
    private static final java.util.regex.Pattern REPORT_KV =
        java.util.regex.Pattern.compile("^\\s*([^:：]+)\\s*[:：]\\s*(.*)$");
    static DiagnosisReport extractReport(String text) {
        if (text == null) {
            return null;
        }
        java.util.regex.Matcher m = REPORT_BLOCK.matcher(text);
        if (!m.find()) {
            return null;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        List<String> options = new ArrayList<>();
        String key = null;
        for (String raw : m.group(1).split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }

            if (isBullet(line)) {
                if (key != null && isOptionKey(key)) {
                    options.add(stripBullet(line));
                } else if (key != null) {
                    fields.put(key, fields.get(key) + "\n" + line);
                }
                continue;
            }
            java.util.regex.Matcher kv = REPORT_KV.matcher(line);
            if (kv.matches()) {
                key = kv.group(1).trim();
                fields.put(key, kv.group(2).trim());
            } else if (key != null) {
                fields.put(key, fields.get(key) + "\n" + line);
            }
        }
        DiagnosisReport result = new DiagnosisReport(
            normalizeSeverity(pick(fields, "严重度", "severity")),
            pick(fields, "根因", "root_cause", "rootcause"),
            pick(fields, "证据", "evidence"),
            pick(fields, "修复命令", "修复方案", "fix_command", "fixcommand"),
            pick(fields, "复查命令", "verify_command", "复查", "verify", "verification"),
            options,
            pick(fields, "推荐", "推荐方案", "recommend", "recommendation"));
        result.verifyExpected = pick(fields, "复查标准", "verify_expected");
        return result;
    }

    private static boolean isOptionKey(String key) {
        return "选项".equals(key) || "可选方案".equals(key) || "方案".equals(key)
            || "options".equalsIgnoreCase(key);
    }

    private static boolean isBullet(String line) {
        if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("· ")
            || line.startsWith("• ")) {
            return true;
        }
        return line.matches("^\\d+[.、)]\\s*.*");
    }

    private static String stripBullet(String line) {
        String s = line;
        if (s.matches("^\\d+[.、)]\\s*.*")) {
            s = s.replaceFirst("^\\d+[.、)]\\s*", "");
        } else {
            s = s.replaceFirst("^[-*·•]\\s*", "");
        }
        return s.trim();
    }

    static String stripReportBlock(String text) {
        return REPORT_BLOCK.matcher(text).replaceAll("").trim();
    }

    private static String pick(Map<String, String> fields, String... names) {
        for (String n : names) {
            String v = fields.get(n);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    /** 严重度别名表：「无异常」必须是模型明确写出的，缺失或乱写一律 unknown。 */
    private static final List<String> SEV_NONE = List.of("none", "无", "无异常", "正常");
    private static final List<String> SEV_HIGH = List.of("high", "高", "高危", "严重");
    private static final List<String> SEV_MEDIUM = List.of("medium", "mid", "中", "中危");
    private static final List<String> SEV_LOW = List.of("low", "低", "低危");

    static String normalizeSeverity(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String s = raw.trim().split("\\s+")[0];
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        if (SEV_NONE.contains(lower) || SEV_NONE.contains(s)) {
            return "none";
        }
        if (SEV_HIGH.contains(lower) || SEV_HIGH.contains(s)) {
            return "high";
        }
        if (SEV_MEDIUM.contains(lower) || SEV_MEDIUM.contains(s)) {
            return "medium";
        }
        if (SEV_LOW.contains(lower) || SEV_LOW.contains(s)) {
            return "low";
        }
        return "unknown";
    }

    private static void notifyRound(RoundListener l, List<Msg> history, int from) {
        if (l != null && from < history.size()) {
            try {
                l.roundFinished(history, from);
            } catch (RuntimeException e) {
                log.warn("会话持久化失败，停止后续工具调用 type={}",e.getClass().getSimpleName());
                throw new IllegalStateException("会话记录保存失败，请核对已完成的操作后再继续");
            }
        }
    }
    private record ModelCall(JsonNode response, boolean textPushed, boolean reasoningPushed) {
    }

    private ModelCall callModelWithRetry(List<Msg> history, Map<String, AgentTool> tools,
                                         Consumer<AgentEvent> emit, BooleanSupplier cancelled,
                                         boolean[] noStream, ToolContext ctx) {
        LlmException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return new ModelCall(mapper.createObjectNode(), false, false);
            }
            boolean[] textPushed = {false};
            boolean[] reasoningPushed = {false};
            try {
                if (noStream[0]) {
                    return new ModelCall(callModelOnce(modelHistory(history, ctx), tools), false, false);
                }
                JsonNode response = streamModel(history, tools, emit, cancelled,
                    textPushed, reasoningPushed, noStream, ctx);
                return new ModelCall(response, textPushed[0], reasoningPushed[0]);
            } catch (LlmException e) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return new ModelCall(mapper.createObjectNode(), textPushed[0], reasoningPushed[0]);
                }
                // 已经把半句话推给用户之后再重试，会让同一段内容在界面上说两遍。
                // 此时只能把错误如实抛出去。
                if (textPushed[0] || reasoningPushed[0]) {
                    throw e;
                }
                // 思考模式要求回传 reasoning_content：模型名没识别出来时，
                // 靠这条报错兜底 —— 给历史补齐非空占位符后再试一次。
                if (isReasoningMissing(e) && backfillReasoning(history)) {
                    log.warn("模型要求回传 reasoning_content，已补齐历史占位符后重试");
                    continue;
                }
                if (e.getKind() != LlmException.Kind.TRANSIENT || attempt >= 3) {
                    throw e;
                }
                last = e;
                log.warn("模型调用失败（第 {} 次，瞬时错误），准备重试：{}", attempt, e.getMessage());
                try {
                    Thread.sleep(attempt * 800L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        return new ModelCall(mapper.createObjectNode(), false, false);
                    }
                    throw new LlmException(LlmException.Kind.TRANSIENT, "调用被中断", -1, ie);
                }
            }
        }
        throw last;
    }

    /** Each outbound request gets the currently authorized evidence; queued turns can include newly added items. */
    private List<Msg> modelHistory(List<Msg> history, ToolContext ctx) {
        if (ctx.taskMode() != TaskMode.MATERIAL || ctx.defaultHostId() != null || ctx.sessionId() == null || kubeMaterials == null)
            return history;
        String evidence = kubeMaterials.modelEvidence(ctx.sessionId(), ctx.operator());
        if (evidence == null) return history;
        var withEvidence = new ArrayList<>(history);
        int afterSystem = !history.isEmpty() && "system".equals(history.getFirst().role) ? 1 : 0;
        withEvidence.add(afterSystem, new Msg("user", "本次排查的只读证据：\n" + evidence));
        return withEvidence;
    }

    /** 已确认渠道不认 stream:true 后的退路：老的一次性调用。 */
    private JsonNode callModelOnce(List<Msg> history, Map<String, AgentTool> tools) {
        ObjectNode payload = window.buildModelPayload(history, tools);
        log.debug("Agent 请求模型（一次性）：{} 条消息，{} 个工具", history.size(), tools.size());
        try {
            return rawClient.postJson("/chat/completions", payload.toString());
        } catch (LlmException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new LlmException(LlmException.Kind.TRANSIENT, "调用模型失败：" + e.getMessage());
        }
    }

    /**
     * 走流式：模型边生成边吐分片，到一片推一片，界面上文字才会一点点长出来。
     *
     * <p>推给前端的内容经过 {@link StreamTextFilter}：思考块与 {@code ---REPORT---} 结论块
     * 在到达时就要吞掉，否则内部标记会逐字显示出来。完整响应拼好后与非流式结构一致，
     * 因此外层的工具调用、历史记录、用量统计逻辑无需改动。
     */
    private JsonNode streamModel(List<Msg> history, Map<String, AgentTool> tools,
                                 Consumer<AgentEvent> emit, BooleanSupplier cancelled,
                                 boolean[] textPushed, boolean[] reasoningPushed,
                                 boolean[] noStream, ToolContext ctx) {
        ObjectNode payload = window.buildModelPayload(modelHistory(history, ctx), tools);
        StreamTextFilter filter = new StreamTextFilter();

        ObjectNode response;
        try {
            response = rawClient.postStream("/chat/completions", payload, cancelled, delta -> {
                String thinking = delta.reasoning();
                if (thinking != null && !thinking.isEmpty()) {
                    reasoningPushed[0] = true;
                    emit.accept(new AgentEvent.Reasoning(thinking));
                }
                String raw = delta.content();
                if (raw != null && !raw.isEmpty()) {
                    String visible = filter.accept(raw);
                    if (!visible.isEmpty()) {
                        textPushed[0] = true;
                        emit.accept(new AgentEvent.AssistantText(visible));
                    }
                }
            });
        } catch (LlmException e) {
            // 只有「渠道明确不认 stream」才降级。429/5xx 这类瞬时错误要照常重试，
            // 不然一次网络抖动就永久退化成不流式，白白丢掉观感。
            if (cancelled != null && cancelled.getAsBoolean()) throw e;
            if (!isStreamUnsupported(e)) {
                throw e;
            }
            log.warn("渠道不支持流式（{}），本次排查退回一次性调用", e.getMessage());
            noStream[0] = true;
            textPushed[0] = false;
            reasoningPushed[0] = false;
            return callModelOnce(modelHistory(history, ctx), tools);
        }

        // 过滤器为防误伤而扣住的尾巴（可能是不完整的标记、也可能是真正文）在这里放行
        String tail = filter.flush();
        if (!tail.isEmpty()) {
            textPushed[0] = true;
            emit.accept(new AgentEvent.AssistantText(tail));
        }
        return response;
    }

    /** 思考模式缺 reasoning_content 的 400：厂商原文见 DeepSeek / Kimi / MiMo。 */
    private static boolean isReasoningMissing(LlmException e) {
        if (e.getStatusCode() != 400) {
            return false;
        }
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return msg.contains("reasoning_content");
    }

    /** 「不支持流式」的判据：HTTP 400 且抱怨里提到 stream。 */
    private static boolean isStreamUnsupported(LlmException e) {
        if (e.getStatusCode() != 400) {
            return false;
        }
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        return msg.contains("stream") || msg.contains("流式");
    }
    /** 时间或轮次用了 80% 就该提醒模型收尾。 */
    private boolean shouldWarnBudget(long start, int round, int maxRounds) {
        if (!props.isDurationUnlimited() && props.getMaxTotalSeconds() > 0
            && elapsedSeconds(start) >= props.getMaxTotalSeconds() * 0.8) {
            return true;
        }
        return maxRounds > 0 && round > maxRounds * 0.8;
    }

    /** 空正文时的收尾文案：区分「思考吃满额度」与真正的空回复。 */
    static String finalText(String cleanText, String finishReason) {
        if (cleanText != null && !cleanText.isBlank()) {
            return cleanText;
        }
        if ("length".equals(finishReason)) {
            return "模型把输出额度都用在了思考上，没来得及写正文（max_tokens 上限）。"
                + "可以把问题拆小一点，或在设置里调大输出上限后重试。";
        }
        return "（模型没有给出文字回复，请重试或换一个模型）";
    }

    /** 把用户中途插入的消息全部并入历史；返回是否有新增。 */
    private static boolean drainInbox(List<Msg> history, Supplier<String> inboxDrainer) {
        if (inboxDrainer == null) {
            return false;
        }
        boolean added = false;
        String next;
        while ((next = inboxDrainer.get()) != null) {
            if (next.isBlank()) {
                continue;
            }
            history.add(new Msg("user", next));
            added = true;
        }
        return added;
    }
    private void recordAssistant(List<Msg> history, JsonNode message) {
        // 会话历史保存给用户看的文本，不包含 ---REPORT--- 协议块。
        // 若历史存原文而最终回答返回剥离后的文本，上层的「是否已存过」判断会失败，
        // 导致同一段回答被追加两次。
        String content = message.path("content").isNull()
            ? null : stripReportBlock(message.path("content").asText(""));
        Msg m = new Msg("assistant", content);
        JsonNode tc = message.path("tool_calls");
        if (tc.isArray() && !tc.isEmpty()) {
            m.toolCallsJson = tc.toString();
            m.responseOutput = message.get("_responseOutput");
        }

        String reasoning = message.path("reasoning_content").asText("");
        if (!reasoning.isBlank()) {
            m.reasoningContent = reasoning;
        }
        history.add(m);
    }
    private static long elapsedSeconds(long startMs) {
        return (System.currentTimeMillis() - startMs) / 1000;
    }
}
