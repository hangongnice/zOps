package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.gateway.GatewayAlertPush;
import com.aiops.gateway.GatewayService;
import jakarta.annotation.PreDestroy;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class AlertPushWorker {
    private final AlertPushRepositories.Deliveries queue;
    private final AlertPushService routes;
    private final GatewayService gateway;
    private final GatewayAlertPush push;
    private final TransactionTemplate tx;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.gateway.GatewayThreadService threadService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.AlertRepositories.OpsAlertRepo alertRepo;
    private final Set<Long> running=ConcurrentHashMap.newKeySet();
    private final AtomicBoolean scanning=new AtomicBoolean();
    private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();

    public AlertPushWorker(AlertPushRepositories.Deliveries queue,AlertPushService routes,GatewayService gateway,
            GatewayAlertPush push,TransactionTemplate tx) {
        this.queue=queue; this.routes=routes; this.gateway=gateway; this.push=push; this.tx=tx;
    }
    @TransactionalEventListener public void afterCommit(AlertPushService.Ready ignored) { wake(); }
    @Scheduled(fixedDelay=2000,initialDelay=4000) public void wake() {
        if (executor.isShutdown() || !scanning.compareAndSet(false,true)) return;
        executor.submit(() -> {
            try {
                int available=4-running.size();
                if(available<=0) return;
                for(Long id:queue.pending(Instant.now(),PageRequest.of(0,available))) {
                    if(running.add(id)) executor.submit(() -> { try { send(id); } finally { running.remove(id); } });
                }
            } finally { scanning.set(false); }
        });
    }
    @PreDestroy public void close() { executor.shutdownNow(); }
    private boolean transition(Long id,String from,String to,String reason) {
        return Boolean.TRUE.equals(tx.execute(s->queue.transition(id,from,to,reason,Instant.now())==1));
    }
    void send(Long id) {
        if(!Boolean.TRUE.equals(tx.execute(s->queue.claim(id,Instant.now())==1))) return;
        var d=queue.findById(id).orElse(null);
        if(d==null) return;
        try {
            if (!Instant.now().isBefore(d.created.plus(Duration.ofMinutes(15)))) {
                transition(id,"SENDING","BLOCKED","告警等待投递已超过 15 分钟，请核对当前状态"); return;
            }
            if(!routes.authorized(d)) { transition(id,"SENDING","BLOCKED","告警已恢复，或接收设置、权限已变化"); return; }
            var a=gateway.byId(d.channelId,d.provider);
            push.send(a,d.recipient,"alert-"+d.alertId+"-"+id,d.content,()->routes.authorized(d));
            transition(id,"SENDING","SENT","平台已接收");
            if (threadService != null) {
                try {
                    Long hostId = alertRepo == null ? null : alertRepo.findById(d.alertId).map(OpsAlert::getHostId).orElse(null);
                    threadService.recordPushedContext(d.channelId, d.generation, d.recipient, d.recipient, d.alertId, hostId, d.content);
                } catch (RuntimeException ignored) {}
            }
        } catch(BizException rejected) {
            int code=rejected.getCode();
            String reason=rejected.getMessage();
            if(code==428 || code==429) {
                Instant now=Instant.now();
                if(now.isBefore(d.created.plus(Duration.ofMinutes(15)))) {
                    String why=code==428 ? "等待微信私聊上下文，稍后重试" : "平台限流，稍后重试";
                    tx.executeWithoutResult(s->queue.defer(id,why,now,now.plusSeconds(code==428 ? 15 : 60)));
                } else transition(id,"SENDING","BLOCKED","等待已到期，请核对接收端");
                return;
            }
            transition(id,"SENDING",code==403 || code==404 || code==409 ? "BLOCKED" : "FAILED",
                reason==null ? "平台未接受该告警" : reason.substring(0,Math.min(reason.length(),150)));
        } catch(Exception uncertain) {
            // 外部平台可能已收件；不以盲目重发换取成功提示。
            transition(id,"SENDING","UNKNOWN","未取得平台回执，请核对收件端");
        }
    }
    @Scheduled(fixedDelay=60_000,initialDelay=30_000) public void maintain() {
        Instant now=Instant.now();
        tx.executeWithoutResult(s->{ queue.expireClaims(now.minus(Duration.ofMinutes(3)),now); queue.purge(now.minus(Duration.ofDays(30))); });
    }
}
