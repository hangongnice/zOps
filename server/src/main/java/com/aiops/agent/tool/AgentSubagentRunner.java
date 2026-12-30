package com.aiops.agent.tool;
import com.aiops.agent.AgentEvent;

import com.aiops.agent.AgentLoop;
import com.aiops.agent.TaskMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 用同一个 AgentLoop 跑子代理：历史隔离、轮次收紧、模式继承。
 *
 * <p>之所以能重入同一个 AgentLoop：run() 的状态全是方法内局部变量，
 * 没有跨调用的可变字段。并行调用之间互不影响。
 */
@Component
public class AgentSubagentRunner implements SubagentRunner {

    /** 子代理最多跑几轮：比主智能体短得多，避免跑飞。 */
    static final int SUBAGENT_MAX_ROUNDS = 4;

    private final ObjectProvider<AgentLoop> loopProvider;

    /** 可选注入：子代理的轮次上限可被用户配置覆盖。 */
    private com.aiops.llm.LlmConfigService llmConfig;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLlmConfig(com.aiops.llm.LlmConfigService llmConfig) {
        this.llmConfig = llmConfig;
    }

    public AgentSubagentRunner(ObjectProvider<AgentLoop> loopProvider) {
        this.loopProvider = loopProvider;
    }

    @Override
    public String run(String role, String task, AgentTool.ToolContext parent,
                      Consumer<AgentEvent> emit, BooleanSupplier cancelled) {
        AgentLoop loop = loopProvider.getObject();
        int rounds = llmConfig == null ? SUBAGENT_MAX_ROUNDS : llmConfig.subagentsRounds();
        AgentTool.ToolContext sub = parent.asSubagent(role, rounds);

        AgentLoop.ApprovalHandler approver = parent.approver();
        if (approver != null) {
            AgentLoop.ApprovalHandler delegate = approver;
            approver = new AgentLoop.ApprovalHandler() {
                private boolean timedOut;
                private String rejected;
                public boolean request(String callId, Long hostId, String hostName, String command, String reason, String purpose) {
                    String why = (purpose == null || purpose.isBlank() ? "" : purpose + "，") + "子代理「" + role + "」";
                    // 同一轮的子代理共享父审批器，其他会话不在此锁上等待。
                    synchronized (delegate) {
                        boolean approved = delegate.request(callId, hostId, hostName, command, reason, why);
                        timedOut = delegate.timedOut();
                        rejected = approved ? null : delegate.rejectionReason();
                        return approved;
                    }
                }
                public boolean timedOut() { return timedOut; }
                public String rejectionReason() { return rejected; }
            };
        }

        // AgentLoop 会往 history 里追加消息，必须是可变列表
        List<AgentLoop.Msg> history = new java.util.ArrayList<>(List.of(
            new AgentLoop.Msg("system", systemPrompt(role, sub)),
            new AgentLoop.Msg("user", task)));

        return loop.run(history, sub, emit, approver, null, cancelled, null);
    }

    /** 子代理的系统提示：角色、模式边界、输出格式。 */
    static String systemPrompt(String role, AgentTool.ToolContext parent) {
        boolean deploy = parent.taskMode() == TaskMode.DEPLOY;
        String modeRule = deploy
            ? "当前是部署模式：命令须通过主机授权和安全护栏；危险操作按执行模式自审、请求人工确认或拒绝；"
                + "被拒绝就停止这条思路，把建议留给主智能体，不要反复请求同一条命令。"
            : "当前是排查模式：只能执行只读命令，任何修改操作都会被系统硬性拒绝，不要尝试。";

        StringBuilder sb = new StringBuilder();
        sb.append("你是主智能体派出的调查子代理，负责「").append(role).append("」方向。")
            .append("你看不到主对话内容，只对自己的任务负责。\n")
            .append("规则：\n")
            .append("1. 只做完成这个任务必需的检查，最多 ")
            .append(parent.maxRounds() == null ? SUBAGENT_MAX_ROUNDS : parent.maxRounds())
            .append(" 轮，尽快收敛；没有新信息就停手。\n")
            .append("2. ").append(modeRule).append("\n")
            .append("3. 不要编造命令结果；没查到的写「未获取到」。\n");
        if (parent.defaultHostId() != null) {
            sb.append("4. 默认目标主机 id：").append(parent.defaultHostId())
                .append("（未指定 hostId 时使用它）。\n");
        }
        if (parent.hostScope() != null && !parent.hostScope().isEmpty()) {
            sb.append("5. 本次只允许操作这些主机 id：").append(parent.hostScope())
                .append("；超出范围会被拒绝。\n");
        }
        sb.append("最后严格按以下格式回答，不要输出 JSON：\n")
            .append("结论：一句话说明你发现了什么\n")
            .append("证据：关键命令输出摘要（最多 5 条）\n")
            .append("建议主智能体：下一步该做什么");
        return sb.toString();
    }
}
