package com.aiops.agent.panel;

import java.util.List;

/**
 * 一次会诊的计划：派谁去、为什么派它们。
 *
 * @param roles  参与的智能体（2~4 个）
 * @param reason 点将依据，展示给用户
 */
public record PanelPlan(List<AgentRole> roles, String reason) {

    public PanelPlan {
        roles = List.copyOf(roles);
    }

    public List<String> roleKeys() {
        return roles.stream().map(AgentRole::key).toList();
    }
}
