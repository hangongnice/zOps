package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalRepository;
import com.aiops.team.TeamService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class GatewayHomeWorker {
    private static final Logger log = LoggerFactory.getLogger(GatewayHomeWorker.class);
    private final GatewayRepos.HomeDeliveries queue;
    private final GatewayService gateway;
    private final GatewayAlertPush push;
    private final GatewayThreadService threads;
    private final HostService hosts;
    private final UserRepositories.UserRepo users;
    private final TeamService teams;
    private final TeamApprovalRepository approvals;
    private final SystemConfigService config;
    private final SecurityService crypto;
    private final TransactionTemplate tx;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    public GatewayHomeWorker(GatewayRepos.HomeDeliveries queue, GatewayService gateway, GatewayAlertPush push,
                             GatewayThreadService threads, HostService hosts, UserRepositories.UserRepo users,
                             TeamService teams, TeamApprovalRepository approvals, SystemConfigService config,
                             SecurityService crypto, TransactionTemplate tx) {
        this.queue=queue; this.gateway=gateway; this.push=push; this.threads=threads; this.hosts=hosts;
        this.users=users; this.teams=teams; this.approvals=approvals; this.config=config; this.crypto=crypto; this.tx=tx;
    }

    @Scheduled(fixedDelay=2000, initialDelay=4000)
    public void dispatch() {
        int free = 4 - running.size();
        if (pool.isShutdown() || free <= 0) return;
        for (Long id : queue.due(System.currentTimeMillis(), PageRequest.of(0, free))) {
            if (running.add(id)) pool.submit(() -> {
                try { send(id); }
                catch (RuntimeException e) { log.warn("主动通知 {} 未能更新状态", id, e); }
                finally { running.remove(id); }
            });
        }
    }

    void send(long id) {
        if (!Boolean.TRUE.equals(tx.execute(s -> queue.claim(id, System.currentTimeMillis()) == 1))) return;
        GatewayHomeDelivery d = queue.findById(id).orElse(null);
        if (d == null) return;
        boolean transmitting = false;
        String context;
        try {
            if (d.expires <= System.currentTimeMillis()) { finish(id, "EXPIRED", "已过发送期限", 0); return; }
            GatewayAccount a = gateway.byId(d.channelId, d.provider);
            authorize(d, a);
            context = crypto.decrypt(d.content);
            String key = "home-" + id;
            transmitting = true;
            if (d.approvalId == null) {
                push.send(a, d.recipient, key, context, () -> authorize(d, a));
            } else {
                push.sendTeamApproval(a, d.recipient, key, d.approvalId, context, () -> authorize(d, a));
                context = "团队审批 #T" + d.approvalId + "\n" + context;
            }
        } catch (BizException e) {
            if (e.getCode() == 428 || e.getCode() == 429 || e.getCode() == 503) defer(d, e.getMessage());
            else if (e.getCode() == 410) finish(id, "EXPIRED", "已过发送期限", 0);
            else if (e.getCode() == 403 || e.getCode() == 404 || e.getCode() == 409) finish(id, "BLOCKED", e.getMessage(), 0);
            else finish(id, "FAILED", e.getMessage(), 0);
            return;
        } catch (Exception e) {
            if (transmitting) finish(id, "UNKNOWN", "未取得平台回执，请核对收件端", 0);
            else defer(d, "发送前的本地检查失败，稍后重试");
            return;
        }
        if (finish(id, "SENT", "平台已接收", 0)) {
            try { threads.recordPushedContext(d.channelId, d.generation, d.recipient, d.recipient, null, d.hostId, context); }
            catch (RuntimeException e) { log.warn("主动通知 {} 已送达，但记录会话上下文失败", id, e); }
        }
    }

    private boolean authorize(GatewayHomeDelivery d, GatewayAccount original) {
        if (d.expires <= System.currentTimeMillis()) throw new BizException(410, "已过发送期限");
        GatewayAccount current = gateway.byId(d.channelId, d.provider);
        if (!d.ownerId.equals(current.ownerId()) || current.generation() != d.generation
                || original.generation() != d.generation || !current.subscribes(d.category) || !gateway.mayDeliver(current, d.recipient)) {
            throw new BizException(403, "订阅、渠道或接收人授权已变化");
        }
        var user = users.findById(d.ownerId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(403, "所属账号已不可用"));
        var host = hosts.require(d.hostId);
        if ("schedule".equals(d.category)) hosts.assertCanUse(host, user.getUsername());
        else hosts.assertCanView(host, user.getUsername());
        if (d.approvalId != null) {
            var approval = approvals.findById(d.approvalId).orElseThrow(() -> new BizException(404, "审批单已不存在"));
            if (config.personalMode() || !TeamApproval.STATUS_PENDING.equals(approval.getStatus())
                || (approval.getExpiresAt()!=null && !approval.getExpiresAt().isAfter(Instant.now()))
                || !d.hostId.equals(approval.getHostId()) || !approval.getTeamId().equals(host.getTeamId())
                || d.ownerId.equals(approval.getApplicantId()) || !teams.isTeamAdmin(approval.getTeamId(), d.ownerId)) {
                throw new BizException(403, "审批状态或审核权限已变化");
            }
        }
        return true;
    }

    private void defer(GatewayHomeDelivery d, String reason) {
        long now = System.currentTimeMillis();
        long next = Math.min(d.expires, now + 15000L * (1L << Math.min(4, d.attempts - 1)));
        finish(d.id, next <= now ? "EXPIRED" : "WAITING", reason, next);
    }

    private boolean finish(long id, String state, String reason, long next) {
        String summary = reason == null ? "" : reason.substring(0, Math.min(160, reason.length()));
        return Boolean.TRUE.equals(tx.execute(s -> queue.finish(id, state, summary, System.currentTimeMillis(), next) == 1));
    }

    @Scheduled(fixedDelay=60000, initialDelay=30000)
    public void maintain() {
        long now = System.currentTimeMillis();
        tx.executeWithoutResult(s -> {
            queue.expireSending(now - Duration.ofMinutes(5).toMillis(), now);
            queue.expireWaiting(now);
            queue.purge(now - Duration.ofDays(30).toMillis());
        });
    }
    @PreDestroy public void stop() { pool.shutdownNow(); }
}
