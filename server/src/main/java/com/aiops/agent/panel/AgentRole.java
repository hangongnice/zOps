package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;

import java.util.List;

/**
 * 一张智能体名片：决定它会怎么想、能看什么、什么时候出场。
 *
 * <p>名片从 {@code classpath:agents/*.yaml} 加载，新增智能体只需加文件，不改代码。
 *
 * @param key             唯一标识
 * @param name            显示名
 * @param description     什么时候该叫它（主持人点将依据）
 * @param appliesTo       适用任务：DIAGNOSE / DEPLOY
 * @param model           可选，留空表示继承会话模型；分析类可配更便宜的模型
 * @param maxTurns        最多补查轮次
 * @param tools           允许的工具（本版本只有只读的 check）
 * @param disallowedTools 显式禁止的工具（双重保险）
 * @param color           界面标识色
 * @param prompt          不包含执行授权的专业职责
 * @param autoMatch       专业意图词，先于通用症状匹配
 * @param evidenceTags    可用于这一方向的证据分类
 * @param canLead         名片声明的带队资格，仍受任务模式与平台授权约束
 */
public record AgentRole(
    String key,
    String name,
    String description,
    TaskMode appliesTo,
    String model,
    int maxTurns,
    List<String> tools,
    List<String> disallowedTools,
    String color,
    String prompt,
    List<String> autoMatch,
    List<String> evidenceTags,
    boolean canLead
) {

    /** 只读检查工具名：智能体只能提检查要求，由主持人执行。 */
    public static final String TOOL_CHECK = "check";

    public AgentRole {
        autoMatch = List.copyOf(autoMatch);
        evidenceTags = List.copyOf(evidenceTags);
        canLead = canLead && appliesTo == TaskMode.DEPLOY;
        tools = tools == null ? List.of(TOOL_CHECK) : List.copyOf(tools);
        disallowedTools = disallowedTools == null ? List.of() : List.copyOf(disallowedTools);
        maxTurns = maxTurns <= 0 ? 2 : maxTurns;
        model = model == null ? "" : model;
        color = color == null || color.isBlank() ? "#64748b" : color;
    }

    /** 是否只读：不含任何执行类工具。 */
    public boolean readOnlyOnly() {
        return tools.stream().allMatch(t -> TOOL_CHECK.equals(t));
    }

    /**
     * 能否被点名后亲自执行。
     *
     * <p>只有部署方向的专家是交付角色，可以带着主智能体的工具干活；
     * 排查方向的专家仍然只做会诊，避免在排查场景里误改系统。
     */
    public boolean canExecute() {
        return canLead;
    }
}
