package com.aiops.agent;

import com.aiops.agent.tool.*;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.config.AppProperties;
import com.aiops.host.HostService;
import com.aiops.llm.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.*;

/** Compatible public entry point; collaborators own the runtime behavior. */
@Component
public class AgentLoop {
    static final String REASONING_PLACEHOLDER = ConversationWindowManager.REASONING_PLACEHOLDER;
    static final String BUDGET_WRAPUP_NOTICE = ConversationWindowManager.BUDGET_WRAPUP_NOTICE;
    private final AgentLoopOrchestrator orchestrator;
    private final ConversationWindowManager window;
    private final ToolExecutionDispatcher dispatcher;
    private AgentToolRegistry registry;

    @Autowired
    public AgentLoop(AgentLoopOrchestrator orchestrator, ConversationWindowManager window,
                     ToolExecutionDispatcher dispatcher, AgentToolRegistry registry) {
        this.orchestrator = orchestrator;
        this.window = window;
        this.dispatcher = dispatcher;
        this.registry = registry;
    }

    /** Legacy manual assembly; Spring uses the registry-based constructor above. */
    public AgentLoop(LlmClient llm, AppProperties.Llm llmProps, LlmConfigService llmConfig,
                     ObjectMapper mapper, OpenAiCompatibleClient rawClient,
                     ListHostsTool listHostsTool, ExecCommandTool execTool,
                     ExecOnMultipleHostsTool multiExecTool, WebSearchTool webSearchTool,
                     AppProperties.Agent props, LlmReviewer reviewer) {
        this.window = new ConversationWindowManager(llmProps, llmConfig, mapper);
        this.dispatcher = new ToolExecutionDispatcher(mapper, props, reviewer, null);
        this.orchestrator = new AgentLoopOrchestrator(props, mapper, rawClient, window, dispatcher);
        this.registry = AgentToolRegistry.legacy(llmConfig,
            Arrays.asList(listHostsTool, execTool, multiExecTool, webSearchTool));
    }

    public void setSpawnTool(SpawnSubagentsTool tool) { registry = registry.withTool(SpawnSubagentsTool.class, tool); }
    public void setMemoryTools(SearchMemoryTool search, SaveMemoryTool save) {
        registry = registry.withTool(SearchMemoryTool.class, search).withTool(SaveMemoryTool.class, save);
    }
    public void setAttachmentTools(AttachmentTools tools) { registry = registry.withAttachments(tools); }
    public void setHostService(HostService hosts) { dispatcher.setHostService(hosts); }

    public static class Msg {
        public String role;
        public String content;
        public String toolCallId;
        public String toolCallsJson;
        // 仅本轮工具循环回传加密推理项，不写入会话记录。
        transient tools.jackson.databind.JsonNode responseOutput;
        public String reasoningContent;
        /** 用户消息携带的图片（data URL，如 data:image/png;base64,...）。 */
        public List<String> images;
        /** 用户消息携带的附件引用。内容不在这里，AI 需要时用附件工具读取。 */
        public List<AttachmentRef> attachments;
        public Msg(String role, String content) {
            this.role = role;
            this.content = content;
        }

        static Msg tool(String toolCallId, String content) {
            Msg m = new Msg("tool", content);
            m.toolCallId = toolCallId;
            return m;
        }
    }

    /** 消息里的附件元信息，随 transcript 落库。 */
    public static class AttachmentRef {
        public Long id;
        public String name;
        public String contentType;
        public long size;
        public String parseStatus;
        public int pages;
        public long chars;

        public AttachmentRef() {
        }

        public AttachmentRef(Long id, String name, String contentType, long size,
                             String parseStatus, int pages, long chars) {
            this.id = id;
            this.name = name;
            this.contentType = contentType;
            this.size = size;
            this.parseStatus = parseStatus;
            this.pages = pages;
            this.chars = chars;
        }
    }

    public String run(List<Msg> history, ToolContext ctx,
                      Consumer<AgentEvent> emit, ApprovalHandler approver) {
        return run(history, ctx, emit, approver, null, null, null);
    }

    public String run(List<Msg> history, ToolContext ctx,
                      Consumer<AgentEvent> emit, ApprovalHandler approver,
                      RoundListener onRoundComplete, BooleanSupplier cancelled) {
        return run(history, ctx, emit, approver, onRoundComplete, cancelled, null);
    }

    public String runReadOnly(String command, ToolContext ctx) {
        return runReadOnly(command, null, ctx);
    }
    public String runReadOnly(String command, Long hostId, ToolContext ctx) {
        return runReadOnly(command, hostId, ctx, null);
    }
    public String runReadOnly(String command, Long hostId, ToolContext ctx, Consumer<AgentEvent> emit) {
        return dispatcher.runReadOnly(command, hostId, ctx, emit, registry);
    }
    public String run(List<Msg> history, ToolContext ctx, Consumer<AgentEvent> emit,
                      ApprovalHandler approver, RoundListener listener, BooleanSupplier cancelled,
                      Supplier<String> inboxDrainer) {
        return orchestrator.run(history, ctx, emit, approver, listener, cancelled, inboxDrainer, registry);
    }

    public interface RoundListener {
        void roundFinished(List<Msg> history, int fromIndex);
    }
    public interface ApprovalHandler {
        boolean request(String callId, Long hostId, String hostName,
                        String command, String reason, String purpose);
        default boolean timedOut() { return false; }
        default String rejectionReason() { return null; }
    }


    static boolean isUnattended(ToolContext ctx) { return AgentLoopOrchestrator.isUnattended(ctx); }
    static void trimByTokens(List<Msg> history, int maxTokens) {
        ConversationWindowManager.trimByTokens(history, maxTokens);
    }
    void trimHistory(List<Msg> history, int maxMessages) { window.trimHistory(history, maxMessages); }
    static boolean injectControlNotice(List<Msg> history, String notice) {
        return ConversationWindowManager.injectControlNotice(history, notice);
    }
    static boolean backfillReasoning(List<Msg> history) {
        return ConversationWindowManager.backfillReasoning(history);
    }
    static String finalText(String text, String finishReason) {
        return AgentLoopOrchestrator.finalText(text, finishReason);
    }
    static String normalizeSeverity(String raw) { return AgentLoopOrchestrator.normalizeSeverity(raw); }
    static AgentLoopOrchestrator.DiagnosisReport extractReport(String text) {
        return AgentLoopOrchestrator.extractReport(text);
    }
    static String stopAfterFailedWrite(ExecCommandTool.Result result) {
        return ToolExecutionDispatcher.stopAfterFailedWrite(null, result);
    }
    static String untrusted(String tool, String body) { return ToolExecutionDispatcher.untrusted(tool, body); }
    static String middle(String s, int head, int tail) { return ToolExecutionDispatcher.middle(s, head, tail); }
}
