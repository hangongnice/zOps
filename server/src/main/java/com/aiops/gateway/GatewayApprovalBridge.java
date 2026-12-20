package com.aiops.gateway;

import com.aiops.agent.AgentRunService;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalService;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamMemberRepository;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 远程审批桥接器：将 Web 端挂起的 Agent 命令审批与团队高危操作审批同步到 IM 渠道。
 *
 * <p>支持两种交互方式：
 * <ul>
 *   <li>微信 / QQ / 飞书文本：通过一次性短码回复 {@code /yes A7K2}、{@code /no A7K2} 或 {@code /yes T15}。</li>
 *   <li>飞书交互卡片：点击卡片按钮触发 {@code card.action.trigger} 直接回调处理。</li>
 * </ul>
 */
@Service
public class GatewayApprovalBridge {
    private static final Logger log = LoggerFactory.getLogger(GatewayApprovalBridge.class);
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RNG = new SecureRandom();
    private static final long TICKET_TTL_MS = Duration.ofMinutes(6).toMillis();

    public record Ticket(String code, Long ownerId, String channelId, long generation, String sender, String thread,
                         Long sessionId, String callId, Long hostId, String hostName,
                         String command, String reason, String purpose, long expiresAtMs) {}

    public record Resolution(boolean ok, String message) {}

    @Autowired(required = false)
    private com.aiops.config.SystemConfigService config;

    private boolean personal() { return config != null && config.personalMode(); }

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final AgentRunService agentRun;
    private final TeamApprovalService teamApproval;
    private final TeamMemberRepository teamMembers;
    private final UserRepositories.UserRepo users;
    private FeishuGateway feishu;
    private WeixinGateway weixin;
    private QqGateway qq;
    private GatewayService gatewayService;

    public GatewayApprovalBridge(AgentRunService agentRun, TeamApprovalService teamApproval,
                                 TeamMemberRepository teamMembers, UserRepositories.UserRepo users) {
        this.agentRun = agentRun;
        this.teamApproval = teamApproval;
        this.teamMembers = teamMembers;
        this.users = users;
    }

    @Autowired(required = false)
    public void setGateways(FeishuGateway feishu, WeixinGateway weixin, QqGateway qq, GatewayService gatewayService) {
        this.feishu = feishu;
        this.weixin = weixin;
        this.qq = qq;
        this.gatewayService = gatewayService;
    }

    /** 注册一条挂起的 Agent 审批并推送给触发本次排查的 IM 渠道。 */
    public String registerAndNotify(GatewayAccount account, String inboundId, String sender, String thread,
                                    String replyContext, Long sessionId, String callId,
                                    Long hostId, String hostName, String command, String reason, String purpose) {
        purgeExpired();
        String code;
        Ticket ticket;
        do {
            code = nextCode();
            ticket = new Ticket(code, account.ownerId(), account.id(), account.generation(), sender, thread,
            sessionId, callId, hostId, hostName == null ? ("主机 #" + hostId) : hostName,
            command == null ? "" : command, reason == null ? "" : reason, purpose == null ? "" : purpose,
            System.currentTimeMillis() + TICKET_TTL_MS);
        } while (tickets.putIfAbsent(code, ticket) != null);
        pushAgentApprovalPrompt(account, inboundId, sender, thread, replyContext, ticket);
        return code;
    }

    private void pushAgentApprovalPrompt(GatewayAccount account, String inboundId, String sender,
                                         String thread, String replyContext, Ticket t) {
        String title = "命令执行需要人工确认 #" + t.code();
        String detail = "主机：" + t.hostName() + "\n命令：" + clip(t.command(), 280)
            + (t.purpose().isBlank() ? "" : "\n目的：" + clip(t.purpose(), 120))
            + (t.reason().isBlank() ? "" : "\n风险说明：" + clip(t.reason(), 160));
        try {
            if ("feishu".equals(account.provider()) && feishu != null) {
                feishu.sendApprovalCard(account, sender, "agent-appr-" + t.sessionId() + "-" + t.code(),
                    title, detail, t.code(), () -> gatewayService == null || gatewayService.mayDeliver(account, sender));
            } else if ("weixin".equals(account.provider()) && weixin != null && replyContext != null && !replyContext.isBlank()) {
                String text = "⚠️ " + title + "\n" + detail
                    + "\n\n请在 5 分钟内回复：\n/yes " + t.code() + "（同意执行）\n/no " + t.code() + "（拒绝）";
                weixin.sendAlert(account, sender, "appr-" + t.code(), replyContext, text,
                    () -> gatewayService == null || gatewayService.mayDeliver(account, sender));
            } else if ("qq".equals(account.provider()) && qq != null) {
                String text = "⚠️ " + title + "\n" + detail
                    + "\n\n回复 /yes " + t.code() + " 同意，或 /no " + t.code() + " 拒绝。";
                qq.sendSupplementary(account, inboundId, sender, thread, text, 2);
            }
        } catch (Exception e) {
            log.warn("发送 Agent 审批提示 #{} 到 {} 失败：{}", t.code(), account.provider(), e.getMessage());
        }
    }

    /** 统一处理来自文本斜杠命令或飞书卡片按钮的审批决策。 */
    private boolean current(GatewayAccount account, String sender, SysUser owner) {
        return account != null && account.enabled() && owner != null && account.ownerId().equals(owner.getId())
                && BotReplyHttp.permits(account, sender)
                && (gatewayService == null || gatewayService.mayDeliver(account, sender));
    }

    private static boolean belongs(Ticket t, GatewayAccount a, String sender, String thread) {
        return t.ownerId().equals(a.ownerId()) && t.channelId().equals(a.id()) && t.generation() == a.generation()
                && java.util.Objects.equals(sender, t.sender()) && java.util.Objects.equals(thread, t.thread());
    }

    public Resolution resolve(GatewayAccount account, String sender, String thread, SysUser owner,
                              String rawCode, boolean approve, String note) {
        if (!current(account, sender, owner)) return new Resolution(false, "渠道或账号已变化，请重新获取审批");
        purgeExpired();
        if (owner == null || !Integer.valueOf(1).equals(owner.getStatus())) {
            return new Resolution(false, "当前账号不可用，无法执行审批。");
        }
        String code = normalizeCode(rawCode);
        if (code.isEmpty()) {
            return new Resolution(false, "请提供审批编号，例如 /yes A7K2 或 /yes T15。");
        }
        if (code.startsWith("T") && code.length() > 1 && code.substring(1).chars().allMatch(Character::isDigit)) {
            if (personal()) return new Resolution(false, "个人版不支持团队审批");
            long id;
            try { id = Long.parseLong(code.substring(1)); }
            catch (NumberFormatException invalid) { return new Resolution(false, "审批编号无效"); }
            try {
                if (approve) {
                    TeamApproval done = teamApproval.approve(id, note == null || note.isBlank() ? "消息网关审批通过" : note, owner);
                    String statusText = TeamApproval.STATUS_APPROVED.equals(done.getStatus())
                        ? (done.getExecError() == null ? "已批准并执行成功" : "已批准，但执行报错：" + done.getExecError())
                        : "已提交执行，状态：" + done.getStatus();
                    return new Resolution(true, "团队审批 #" + code + " " + statusText);
                } else {
                    teamApproval.reject(id, note == null || note.isBlank() ? "消息网关审批拒绝" : note, owner);
                    return new Resolution(true, "已拒绝团队审批 #" + code + "。");
                }
            } catch (BizException e) {
                return new Resolution(false, "审批 #" + code + " 失败：" + e.getMessage());
            }
        }

        Ticket ticket = tickets.get(code);
        if (ticket == null || ticket.expiresAtMs() <= System.currentTimeMillis()) {
            if (ticket != null) tickets.remove(code, ticket);
            return new Resolution(false, "审批码 #" + code + " 不存在或已过期。");
        }
        if (!belongs(ticket, account, sender, thread)) {
            return new Resolution(false, "审批码 #" + code + " 不属于当前账号。");
        }
        if (!tickets.remove(code, ticket)) {
            return new Resolution(false, "审批码 #" + code + " 已被处理。");
        }
        try {
            agentRun.approve(ticket.sessionId(), ticket.callId(), approve,
                approve ? null : (note == null || note.isBlank() ? "在消息网关中拒绝" : note));
            return new Resolution(true, approve
                ? "已批准 #" + code + "，Agent 正在继续执行：" + clip(ticket.command(), 120)
                : "已拒绝 #" + code + "，不会执行该命令。");
        } catch (BizException e) {
            return new Resolution(false, "审批 #" + code + " 未生效：" + e.getMessage());
        }
    }

    /** 飞书卡片交互回调入口（card.action.trigger）。 */
    public Resolution resolveFromFeishuCard(GatewayAccount account, String senderOpenId, String action, String code) {
        if (account == null || !account.enabled() || !BotReplyHttp.permits(account, senderOpenId)) {
            return new Resolution(false, "无权操作此审批卡片");
        }
        SysUser owner = users.findById(account.ownerId()).orElse(null);
        if (owner == null || !Integer.valueOf(1).equals(owner.getStatus())) {
            return new Resolution(false, "绑定账号不可用");
        }
        boolean approve = "approve".equalsIgnoreCase(action);
        if (!approve && !"reject".equalsIgnoreCase(action)) {
            return new Resolution(false, "不支持的卡片操作");
        }
        Ticket ticket = tickets.get(normalizeCode(code));
        if (ticket == null || !"feishu".equals(account.provider())) return new Resolution(false, "审批卡片不可用");
        return resolve(account, senderOpenId, ticket.thread(), owner, code, approve, approve ? "飞书卡片确认通过" : "飞书卡片点击拒绝");
    }

    /** 列出当前账号所有待处理的 Agent 审批短码和团队审批单。 */
    public String listPendingSummary(GatewayAccount account, GatewayThread thread, SysUser owner) {
        if (!current(account, thread.sender, owner)) return "当前渠道不可用";
        purgeExpired();
        List<Ticket> mine = tickets.values().stream()
            .filter(t -> belongs(t, account, thread.sender, thread.thread) && agentRun.pendingApproval(t.sessionId()) != null)
            .toList();
        List<TeamApproval> teamPending = new ArrayList<>();
        if (!personal() && teamMembers != null && teamApproval != null) {
            for (TeamMember m : teamMembers.findByUserId(owner.getId())) {
                try {
                    teamApproval.list(m.getTeamId(), owner).stream()
                        .filter(a -> TeamApproval.STATUS_PENDING.equals(a.getStatus()))
                        .forEach(teamPending::add);
                } catch (BizException ignored) {}
            }
        }
        if (mine.isEmpty() && teamPending.isEmpty()) {
            return "当前没有待处理的审批单。";
        }
        StringBuilder sb = new StringBuilder();
        if (!mine.isEmpty()) {
            sb.append("【Agent 待确认命令】\n");
            for (Ticket t : mine) {
                sb.append("- #").append(t.code()).append(" | ").append(t.hostName())
                  .append("\n  命令：").append(clip(t.command(), 160))
                  .append("\n  操作：/yes ").append(t.code()).append(" 或 /no ").append(t.code()).append('\n');
            }
        }
        if (!teamPending.isEmpty()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("【团队待审批申请】\n");
            for (TeamApproval a : teamPending.stream().limit(10).toList()) {
                sb.append("- #T").append(a.getId()).append(" [").append(a.getRisk()).append("] ")
                  .append(a.getHostName()).append("（申请人 ").append(a.getApplicantName()).append("）\n")
                  .append("  命令：").append(clip(a.getCommand(), 160))
                  .append("\n  操作：/yes T").append(a.getId()).append(" 或 /no T").append(a.getId()).append('\n');
            }
        }
        return sb.toString().trim();
    }

    public List<Ticket> activeTicketsForSession(Long sessionId) {
        purgeExpired();
        return tickets.values().stream().filter(t -> t.sessionId().equals(sessionId)).toList();
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        tickets.entrySet().removeIf(e -> e.getValue().expiresAtMs() <= now);
    }

    private String nextCode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder(4);
            sb.append('A');
            for (int i = 0; i < 7; i++) {
                sb.append(CODE_CHARS.charAt(RNG.nextInt(CODE_CHARS.length())));
            }
            String candidate = sb.toString();
            if (!tickets.containsKey(candidate)) return candidate;
        }
        return "A" + Long.toString(System.nanoTime() & 0xFFFF, 36).toUpperCase(Locale.ROOT);
    }

    private static String normalizeCode(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("#")) s = s.substring(1).trim();
        return s.toUpperCase(Locale.ROOT);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
