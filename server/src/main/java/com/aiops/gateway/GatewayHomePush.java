package com.aiops.gateway;

import com.aiops.audit.AuditQueryService;
import com.aiops.security.SecurityService;
import com.aiops.team.TeamApproval;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

/** 业务事务中的发件箱。每个渠道和接收人各有一条回执。 */
@Service
public class GatewayHomePush {
    private final GatewayService gateway;
    private final GatewayRepos.Channels channels;
    private final GatewayRepos.HomeDeliveries deliveries;
    private final SecurityService crypto;

    public GatewayHomePush(GatewayService gateway, GatewayRepos.Channels channels,
                           GatewayRepos.HomeDeliveries deliveries, SecurityService crypto) {
        this.gateway = gateway;
        this.channels = channels;
        this.deliveries = deliveries;
        this.crypto = crypto;
    }

    @Transactional
    public void pushEvent(Long ownerId, String category, String eventKey, Long hostId, String title, String body) {
        if (!"inspection".equals(category) && !"schedule".equals(category)) throw new IllegalArgumentException("无效的推送类别");
        enqueue(ownerId, category, eventKey, hostId, null, "【" + title + "】\n" + (body == null ? "" : body),
            System.currentTimeMillis() + Duration.ofMinutes(15).toMillis());
    }

    @Transactional
    public void pushTeamApproval(Long ownerId, TeamApproval approval) {
        String detail = "主机：" + approval.getHostName() + "\n申请人：" + approval.getApplicantName()
            + "\n风险：" + approval.getRisk() + "\n命令：" + excerpt(approval.getCommand(), 260)
            + (approval.getReason() == null ? "" : "\n理由：" + excerpt(approval.getReason(), 180));
        long expires = System.currentTimeMillis() + Duration.ofMinutes(15).toMillis();
        if (approval.getExpiresAt() != null) expires = Math.min(expires, approval.getExpiresAt().toEpochMilli());
        enqueue(ownerId, "approval", "team-" + approval.getId(), approval.getHostId(), approval.getId(), detail, expires);
    }

    private static String excerpt(String text, int limit) {
        return text == null || text.isBlank() ? "" : BotReplyHttp.clipped(AuditQueryService.redactOnly(text), limit);
    }

    private void enqueue(Long owner, String category, String key, Long hostId, Long approvalId, String text, long expires) {
        if (owner == null || hostId == null || key == null || key.isBlank()) throw new IllegalArgumentException("推送事件缺少所属账号、主机或标识");
        for (GatewayAccount account : gateway.enabledByOwner(owner).stream().sorted(Comparator.comparing(GatewayAccount::id)).toList()) {
            if ((!account.provider().equals("feishu") && !account.provider().equals("weixin")) || !account.subscribes(category)) continue;
            // 锁定渠道后采用当前读检查重复项，两个业务事务不能同时为同一收件地址创建任务。
            GatewayChannel current = channels.locked(account.id()).orElse(null);
            if (current == null || !current.enabled || current.generation != account.generation() || !owner.equals(current.ownerId)) continue;
            for (String peer : account.allowedSender().lines().distinct().toList()) {
                if (!GatewayAlertPush.validAddress(account.provider(), peer)
                    || deliveries.findByChannelIdAndCategoryAndEventKeyAndRecipient(account.id(), category, key, peer).isPresent()) continue;
                var d = new GatewayHomeDelivery();
                d.ownerId = owner; d.channelId = account.id(); d.generation = account.generation();
                d.provider = account.provider(); d.recipient = peer; d.category = category; d.eventKey = key;
                d.hostId = hostId; d.approvalId = approvalId;
                d.content = crypto.encrypt(BotReplyHttp.clipped(AuditQueryService.redactOnly(text), 4000));
                d.created = d.updated = d.nextAttempt = System.currentTimeMillis();
                d.expires = expires;
                deliveries.save(d);
            }
        }
    }

    public record Receipt(long id, String provider, String recipient, String category, String eventKey,
                          String state, String reason, int attempts, long updatedAt) {}

    @Transactional(readOnly = true)
    public List<Receipt> recent(Long owner) {
        return deliveries.findTop30ByOwnerIdOrderByIdDesc(owner).stream().map(d -> new Receipt(d.id, d.provider,
            d.recipient, d.category, d.eventKey, d.state, d.reason, d.attempts, d.updated)).toList();
    }
}
