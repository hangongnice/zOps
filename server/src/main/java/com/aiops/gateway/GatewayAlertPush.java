package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.security.SecurityService;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** 告警直达指定私聊，与用户发给机器人的对话和模型用量分开。 */
@Service
public class GatewayAlertPush {
    private final FeishuGateway feishu;
    private final WeixinGateway weixin;
    private final GatewayService service;
    private final GatewayRepos.Messages messages;
    private final SecurityService crypto;

    public GatewayAlertPush(FeishuGateway feishu, WeixinGateway weixin, GatewayService service,
                            GatewayRepos.Messages messages, SecurityService crypto) {
        this.feishu = feishu;
        this.weixin = weixin;
        this.service = service;
        this.messages = messages;
        this.crypto = crypto;
    }

    public boolean supported(String provider) {
        return "feishu".equals(provider) || "weixin".equals(provider);
    }
    public static boolean validAddress(String provider,String peer) {
        return peer!=null && !peer.isBlank() && (!"feishu".equals(provider) || peer.matches("ou_[A-Za-z0-9_-]{1,180}"));
    }

    /** 空字符串表示本地发送条件已满足，最终仍以平台回执为准。 */
    public String unavailableReason(GatewayAccount account, String recipient) {
        String reason = bindingReason(account, recipient);
        if (!reason.isEmpty()) return reason;
        if ("weixin".equals(account.provider()) && context(account, recipient).isEmpty()) return "请先向已绑定的微信机器人发送一条文字消息";
        return "";
    }

    public void send(GatewayAccount account, String recipient, String eventKey, String text, BooleanSupplier permitted) throws Exception {
        String reason = bindingReason(account, recipient);
        if (!reason.isEmpty()) throw new BizException(409, reason);
        if (eventKey == null || eventKey.isBlank() || text == null || text.isBlank()) throw new BizException(400, "提醒事件或正文为空");
        if (!permitted.getAsBoolean()) throw new BizException(403, "已取消提醒或主机权限已变化");
        String delivery = UUID.nameUUIDFromBytes(("alert\n" + account.id() + "\n" + account.generation() + "\n" + recipient + "\n" + eventKey)
            .getBytes(StandardCharsets.UTF_8)).toString();
        if ("feishu".equals(account.provider())) {
            feishu.sendAlert(account, recipient, delivery, text, permitted);
        } else {
            String context = context(account, recipient);
            if (context.isEmpty()) throw new BizException(428, "请先向已绑定的微信机器人发送一条文字消息");
            weixin.sendAlert(account, recipient, delivery, context, text, permitted);
        }
    }

    private String bindingReason(GatewayAccount a, String recipient) {
        if (a == null) return "渠道不存在";
        if (!supported(a.provider())) return "qq".equals(a.provider()) ? "QQ 开放平台已停止机器人主动推送" : "该渠道不支持告警提醒";
        if (!a.enabled() || !BotReplyHttp.permits(a, recipient) || !service.mayDeliver(a, recipient)) return "渠道未启用或收件人授权已变化";
        if (!validAddress(a.provider(),recipient)) return "请填写飞书用户 open_id";
        return "";
    }

    public void sendTeamApproval(GatewayAccount account, String peer, String key, long approvalId,
                                 String detail, BooleanSupplier permitted) throws Exception {
        String code = "T" + approvalId;
        String title = "团队高危操作待审批 #" + code;
        if ("feishu".equals(account.provider())) {
            feishu.sendApprovalCard(account, peer, key, title, detail, code, permitted);
        } else {
            send(account, peer, key, "【" + title + "】\n" + BotReplyHttp.clipped(detail, 1600)
                + "\n回复 /yes " + code + " 批准执行，或 /no " + code + " 拒绝。", permitted);
        }
    }

    private String context(GatewayAccount a, String recipient) {
        // 只采用同一账号、同一次绑定、同一私聊收到的上下文。历史记录仅保留七天。
        return messages.findFirstByChannelIdAndGenerationAndSenderAndThreadAndCreatedGreaterThanOrderByIdDesc(
            a.id(), a.generation(), recipient, recipient, System.currentTimeMillis() - Duration.ofDays(7).toMillis())
            .filter(m -> recipient.equals(m.sender) && recipient.equals(m.thread) && m.replyContext != null)
            .map(m -> crypto.decrypt(m.replyContext)).filter(v -> !v.isBlank()).orElse("");
    }
}
