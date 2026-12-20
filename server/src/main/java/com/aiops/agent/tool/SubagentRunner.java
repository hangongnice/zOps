package com.aiops.agent.tool;
import com.aiops.agent.AgentEvent;

import com.aiops.agent.AgentLoop;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 执行一个子代理任务，返回它的最终文字结论。
 *
 * <p>抽成接口是为了让 {@link SpawnSubagentsTool} 可测：
 * 单测注入假实现即可验证参数校验、并行与模式区分，不必真的调模型。
 */
public interface SubagentRunner {

    /**
     * @param role     排查方向（日志 / 网络 / 进程 / 磁盘 / 配置……）
     * @param task     具体任务描述
     * @param parent   主智能体的工具上下文（主机范围、任务模式、审批链都从它继承）
     * @param emit     只转发需要让用户看到的事件（审批请求等）
     * @param cancelled 超时/取消判断
     */
    String run(String role, String task, AgentTool.ToolContext parent,
               Consumer<AgentEvent> emit, BooleanSupplier cancelled);
}
