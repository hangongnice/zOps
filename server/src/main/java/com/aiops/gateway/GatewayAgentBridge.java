package com.aiops.gateway;

import com.aiops.agent.AgentEvent;
import com.aiops.agent.AgentRunService;
import com.aiops.agent.TaskMode;
import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 将消息网关入站对话统一桥接到平台 AgentLoop、命令路由、告警追问上下文与远程审批。
 */
@Service
public class GatewayAgentBridge {
    private static final Logger log = LoggerFactory.getLogger(GatewayAgentBridge.class);

    private final GatewayCommandRouter commandRouter;
    private final GatewayThreadService threadService;
    private final AgentRunService agentRun;
    private final GatewayApprovalBridge approvalBridge;
    private final HostService hostService;
    private FeishuGateway feishu;
    private WeixinGateway weixin;
    private QqGateway qq;
    private GatewayService gatewayService;

    public GatewayAgentBridge(GatewayCommandRouter commandRouter, GatewayThreadService threadService,
                              AgentRunService agentRun, GatewayApprovalBridge approvalBridge,
                              HostService hostService) {
        this.commandRouter = commandRouter;
        this.threadService = threadService;
        this.agentRun = agentRun;
        this.approvalBridge = approvalBridge;
        this.hostService = hostService;
    }

    @Autowired(required = false)
    public void setGateways(FeishuGateway feishu, WeixinGateway weixin, QqGateway qq, GatewayService gatewayService) {
        this.feishu = feishu;
        this.weixin = weixin;
        this.qq = qq;
        this.gatewayService = gatewayService;
    }

    public String handle(GatewayAccount account, SysUser owner, GatewayMessage msg,
                         String decryptedText, String decryptedReplyContext, List<String> images) {
        GatewayThread thread = threadService.getOrCreate(account.id(), account.generation(), msg.sender, msg.thread);

        Optional<String> cmdReply = commandRouter.tryHandle(account, owner, thread, decryptedText);
        if (cmdReply.isPresent()) {
            return cmdReply.get();
        }

        // 若近期推送过告警/巡检且当前线程尚未手动绑定主机，自动关联该告警主机与摘要上下文。
        Long targetHostId = thread.hostId;
        var recentPush = threadService.recentPushedContext(thread);
        if (targetHostId == null && recentPush.isPresent() && recentPush.get().hostId() != null) {
            Long candidate = recentPush.get().hostId();
            try {
                hostService.assertCanView(hostService.require(candidate), owner.getUsername());
                targetHostId = candidate;
            } catch (BizException ignored) {
                // 权限已变化时不自动带入
            }
        }

        String hint = buildImSystemHint(account.provider(), targetHostId, recentPush.orElse(null));
        TaskMode mode = TaskMode.fromWire(thread.taskMode);
        String titlePrefix = switch (account.provider()) {
            case "weixin" -> "[微信] ";
            case "feishu" -> "[飞书] ";
            case "qq" -> "[QQ] ";
            default -> "[IM] ";
        };
        String shortTitle = titlePrefix + (decryptedText.length() > 36 ? decryptedText.substring(0, 36) : decryptedText);

        long startedAt = System.currentTimeMillis();
        AtomicBoolean progressSent = new AtomicBoolean(false);
        java.util.function.Consumer<AgentEvent> progressListener = ev -> {
            if (ev instanceof AgentEvent.ToolCall tc
                && System.currentTimeMillis() - startedAt >= 3000
                && progressSent.compareAndSet(false, true)) {
                sendProgressHint(account, msg.inboundId, msg.sender, msg.thread, decryptedReplyContext, tc.getToolName());
            }
        };

        AgentRunService.ApprovalNotifier approvalNotifier = (sessionId, callId, hostId, hostName, command, reason, purpose) ->
            approvalBridge.registerAndNotify(account, msg.inboundId, msg.sender, msg.thread, decryptedReplyContext,
                sessionId, callId, hostId, hostName, command, reason, purpose);

        var result = agentRun.runGatewayTurn(new AgentRunService.GatewayTurnRequest(
            owner.getUsername(),
            thread.agentSessionId,
            targetHostId,
            thread.groupId,
            mode,
            shortTitle,
            decryptedText,
            images,
            hint,
            120,
            progressListener,
            approvalNotifier
        ));

        if (result.sessionId() != null && !result.sessionId().equals(thread.agentSessionId)) {
            threadService.bindSession(account.id(), account.generation(), msg.sender, msg.thread, result.sessionId());
        }
        if (result.cancelled()) {
            return "本次排查已中止。";
        }
        String answer = result.answer() == null || result.answer().isBlank()
            ? "排查已完成，但未生成文本结论，请在 Web 端查看会话 #" + result.sessionId() + "。"
            : result.answer().trim();
        return formatForChannel(account.provider(), answer, result.sessionId(), result.toolsUsed());
    }

    private void sendProgressHint(GatewayAccount account, String inboundId, String sender,
                                  String thread, String replyContext, String toolName) {
        String note = "正在排查中（已调用 " + toolName + "），完成后立刻回复您；发送 /cancel 可中止。";
        try {
            if ("feishu".equals(account.provider()) && feishu != null) {
                feishu.sendAlert(account, sender, "prog-" + inboundId, note,
                    () -> gatewayService == null || gatewayService.mayDeliver(account, sender));
            } else if ("weixin".equals(account.provider()) && weixin != null && replyContext != null && !replyContext.isBlank()) {
                weixin.sendAlert(account, sender, "prog-" + inboundId, replyContext, note,
                    () -> gatewayService == null || gatewayService.mayDeliver(account, sender));
            } else if ("qq".equals(account.provider()) && qq != null) {
                qq.sendSupplementary(account, inboundId, sender, thread, note, 3);
            }
        } catch (Exception e) {
            log.debug("发送进度提示失败（可忽略）：{}", e.getMessage());
        }
    }

    private static String buildImSystemHint(String provider, Long hostId, GatewayThreadService.PushedContext recentPush) {
        int targetLimit = "qq".equals(provider) ? 700 : 1200;
        StringBuilder sb = new StringBuilder();
        sb.append("## 消息网关回复约束\n")
          .append("当前用户正在通过移动聊天端（").append(provider).append("）与你对话。\n")
          .append("1. 可以调用平台只读业务工具（list_hosts、list_active_alerts、get_host_metrics、list_releases、get_website_cluster_status、list_pending_approvals）与只读主机排查命令回答问题。\n")
          .append("2. 请把最终回复控制在 ").append(targetLimit).append(" 字以内，优先给出明确结论、关键指标/证据与下一步建议，不要大段粘贴原始日志。\n")
          .append("3. 若需要修改系统，遵守平台护栏与审批策略；如用户还没指定目标机器，可提示其使用 /hosts 与 /use <ID> 绑定主机。\n");
        if (hostId != null) {
            sb.append("4. 当前会话默认目标主机 ID 为 ").append(hostId).append("。\n");
        }
        if (recentPush != null) {
            sb.append("\n## 最近推送给用户的告警/巡检上下文（供追问关联）\n")
              .append(recentPush.summary());
            if (recentPush.hostId() != null) {
                sb.append("\n关联主机 ID：").append(recentPush.hostId());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String formatForChannel(String provider, String answer, Long sessionId, List<String> toolsUsed) {
        int limit = "qq".equals(provider) ? 980 : 1750;
        String footer = sessionId == null ? "" : "\n\n— 会话 #" + sessionId
            + (toolsUsed != null && !toolsUsed.isEmpty() ? " · 已调工具: " + String.join(", ", toolsUsed) : "");
        int bodyLimit = Math.max(200, limit - footer.codePointCount(0, footer.length()));
        String body = answer.codePointCount(0, answer.length()) > bodyLimit
            ? answer.substring(0, answer.offsetByCodePoints(0, bodyLimit - 1)) + "…"
            : answer;
        return body + footer;
    }
}
