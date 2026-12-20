package com.aiops.agent.tool;

import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.CommandAudit;
import com.aiops.llm.LlmConfigService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/** Discovers tool plugins and resolves their capabilities for each run. */
@Component
public class AgentToolRegistry {
    // Existing request order is part of the prompt/cache contract.
    private static final List<String> HISTORICAL_ORDER = List.of(
        ListHostsTool.NAME, ListActiveAlertsTool.NAME, GetHostMetricsTool.NAME,
        ListReleasesTool.NAME, GetWebsiteClusterStatusTool.NAME, ListPendingApprovalsTool.NAME,
        ExecCommandTool.NAME, ExecOnMultipleHostsTool.NAME, "library_script", "web_search",
        SpawnSubagentsTool.NAME, SearchMemoryTool.NAME, SaveMemoryTool.NAME,
        AttachmentTools.LIST, AttachmentTools.READ, AttachmentTools.SEARCH);
    private final LlmConfigService llmConfig;
    private final List<AgentTool> tools;
    private final AttachmentTools attachments;
    private final boolean legacy;

    @Autowired
    public AgentToolRegistry(List<AgentTool> tools, ObjectProvider<AttachmentTools> attachments,
                             LlmConfigService llmConfig) {
        this(llmConfig, tools, attachments.getIfAvailable(), false);
    }

    private AgentToolRegistry(LlmConfigService llmConfig, List<AgentTool> tools,
                              AttachmentTools attachments, boolean legacy) {
        this.llmConfig = llmConfig;
        this.tools = tools.stream().filter(Objects::nonNull).toList();
        this.attachments = attachments;
        this.legacy = legacy;
    }

    public static AgentToolRegistry of(LlmConfigService config, List<AgentTool> tools) {
        return new AgentToolRegistry(config, tools, null, false);
    }

    /** Old manual tools predate supports/order (including unstubbed test doubles). */
    public static AgentToolRegistry legacy(LlmConfigService config, List<AgentTool> tools) {
        return new AgentToolRegistry(config, tools, null, true);
    }

    /** Returns a replacement snapshot for the facade's legacy setters. */
    public AgentToolRegistry withTool(Class<? extends AgentTool> type, AgentTool replacement) {
        List<AgentTool> updated = new ArrayList<>(tools);
        updated.removeIf(type::isInstance);
        if (replacement != null) updated.add(replacement);
        return new AgentToolRegistry(llmConfig, updated, attachments, legacy);
    }

    public AgentToolRegistry withAttachments(AttachmentTools attachments) {
        return new AgentToolRegistry(llmConfig, tools, attachments, legacy);
    }

    public Map<String, AgentTool> resolve(ToolContext ctx) {
        TaskMode mode = ctx == null ? TaskMode.DIAGNOSE : ctx.taskMode();
        if (mode == TaskMode.MATERIAL) return Collections.emptyMap();
        List<AgentTool> candidates = new ArrayList<>(tools);
        if (attachments != null) {
            candidates.add(attachments.list());
            candidates.add(attachments.read());
            candidates.add(attachments.search());
        }
        candidates.sort(Comparator.comparingInt(this::order)
            .thenComparing(AgentTool::name, Comparator.nullsLast(Comparator.naturalOrder())));
        Map<String, AgentTool> resolved = new LinkedHashMap<>();
        for (AgentTool tool : candidates) {
            if ((!legacy && !tool.supports(mode, ctx)) || !enabled(tool, ctx)) continue;
            if (legacy) {
                resolved.put(tool.name(), tool);
            } else if (resolved.putIfAbsent(tool.name(), tool) != null) {
                throw new IllegalStateException("Duplicate agent tool: " + tool.name());
            }
        }
        return Collections.unmodifiableMap(resolved);
    }

    private int order(AgentTool tool) {
        if (!legacy && tool.order() != 100) return tool.order();
        int index = tool.name() == null ? -1 : HISTORICAL_ORDER.indexOf(tool.name());
        return index < 0 ? 1000 : (index + 1) * 10;
    }

    private boolean enabled(AgentTool tool, ToolContext ctx) {
        String name = tool instanceof WebSearchTool ? "web_search" : tool.name();
        if (name == null && legacy) return true;
        return switch (name) {
            case "web_search" -> llmConfig.webSearchEnabledForTargets(ctx == null ? null : ctx.defaultHostId(), ctx == null ? null : ctx.hostScope());
            case SpawnSubagentsTool.NAME -> ctx != null && ctx.expertSession()
                && llmConfig.subagentsEnabled() && ctx.subagentDepth() <= llmConfig.subagentsDepth();
            case SaveMemoryTool.NAME -> ctx != null && !ctx.consultationOnly() && !ctx.subagent()
                && !CommandAudit.SOURCE_INSPECT.equals(ctx.auditSource());
            default -> true;
        };
    }

    public ExecCommandTool execCommandTool() {
        return tools.stream().filter(ExecCommandTool.class::isInstance)
            .map(ExecCommandTool.class::cast).findFirst()
            .orElseThrow(() -> new IllegalStateException("exec_command is not registered"));
    }
}
