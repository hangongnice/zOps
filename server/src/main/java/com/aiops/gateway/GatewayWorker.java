package com.aiops.gateway;

import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmUserContext;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.IdentityPolicy;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;

@Component
public class GatewayWorker {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GatewayOwnership ownership;

    private final GatewayRepos.Channels channels;
    private final GatewayRepos.Messages messages;
    private final GatewayService service;
    private final SecurityService crypto;
    private final UserRepositories.UserRepo users;
    private final IdentityPolicy identity;
    private final LlmClient llm;
    private final TransactionTemplate tx;
    private final ObjectProvider<GatewaySender> senders;
    private final Set<Long> inFlight=ConcurrentHashMap.newKeySet();
    private final ExecutorService pool=Executors.newFixedThreadPool(8,Thread.ofVirtual().name("im-reply-",0).factory());
    private final Set<Long> urgentInFlight = ConcurrentHashMap.newKeySet();
    private final ExecutorService controls = Executors.newFixedThreadPool(2, Thread.ofVirtual().name("im-control-",0).factory());
    private GatewayAgentBridge agentBridge;
    private GatewayMediaService mediaService;

    public GatewayWorker(GatewayRepos.Channels channels,GatewayRepos.Messages messages,GatewayService service,
            SecurityService crypto,UserRepositories.UserRepo users,IdentityPolicy identity,LlmClient llm,
            TransactionTemplate tx,ObjectProvider<GatewaySender> senders) {
        this.channels=channels; this.messages=messages; this.service=service; this.crypto=crypto;
        this.users=users; this.identity=identity; this.llm=llm; this.tx=tx; this.senders=senders;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAgentBridge(GatewayAgentBridge agentBridge) {
        this.agentBridge = agentBridge;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMediaService(GatewayMediaService mediaService) {
        this.mediaService = mediaService;
    }

    @Scheduled(fixedDelay=800,initialDelay=9000)
    public synchronized void poll() {
        if (ownership != null && !ownership.owns()) {
            return;
        }
        if (controls.isShutdown()) return;
        int free = 2 - urgentInFlight.size();
        if (free > 0) dispatch(messages.urgent(PageRequest.of(0, free)), controls, urgentInFlight);
        int slots = 8 - inFlight.size();
        if (slots > 0) dispatch(messages.waiting(PageRequest.of(0, slots)), pool, inFlight);
    }

    private void dispatch(List<Long> ids, ExecutorService executor, Set<Long> running) {
        for (Long id : ids) {
            if (running.add(id)) executor.submit(() -> {
                try { process(id); } finally { running.remove(id); }
            });
        }
    }

    @PreDestroy public synchronized void stop() { controls.shutdownNow(); pool.shutdownNow(); }

    @Scheduled(fixedDelay=600_000,initialDelay=120_000)
    public void clean() {
        long now=System.currentTimeMillis();
        tx.executeWithoutResult(s -> {
            messages.expireLeases(now-15*60_000L);
            messages.prune(now-7*86_400_000L);
        });
    }
    private boolean transition(Long id,String from,String to) {
        return Boolean.TRUE.equals(tx.execute(s -> messages.transition(id,from,to,System.currentTimeMillis())==1));
    }
    private GatewayChannel current(GatewayMessage m) {
        return channels.findById(m.channelId).filter(c -> c.generation==m.generation && GatewayService.allows(c,m.sender)).orElse(null);
    }
    void process(Long id) {
        GatewayMessage m=messages.findById(id).orElse(null);
        if (m==null || !List.of("QUEUED","READY").contains(m.state)) return;
        GatewayChannel c=current(m);
        if (c==null) { transition(id,m.state,"CANCELLED"); return; }
        var owner=users.findById(c.ownerId).orElse(null);
        if (owner==null || !Integer.valueOf(1).equals(owner.getStatus())) { transition(id,m.state,"CANCELLED"); return; }
        if ("QUEUED".equals(m.state)) {
            if (!transition(id,"QUEUED","GENERATING")) return;
            LlmUserContext.Identity previous=LlmUserContext.current();
            try {
                LlmUserContext.set(owner.getId(),identity.isPlatformAdmin(owner));
                String answer = null;
                if (agentBridge != null) {
                    var account = service.byId(c.id, c.provider);
                    String rawText = crypto.decrypt(m.text);
                    String rawReplyCtx = m.replyContext == null ? "" : crypto.decrypt(m.replyContext);
                    List<String> images = List.of();
                    String resolvedText = rawText;
                    if (m.mediaJson != null && !m.mediaJson.isBlank() && mediaService != null) {
                        var prepared = mediaService.prepare(account, owner, m.inboundId, rawText, crypto.decrypt(m.mediaJson));
                        if (prepared.immediateReply() != null) {
                            answer = prepared.immediateReply();
                            resolvedText = null;
                        } else {
                            resolvedText = prepared.text();
                            images = prepared.images();
                        }
                    } else {
                        answer = null;
                    }
                    if (resolvedText != null) {
                        if (current(m)==null || !users.findById(c.ownerId).map(u -> Integer.valueOf(1).equals(u.getStatus())).orElse(false)) {
                            transition(id,"GENERATING","CANCELLED"); return;
                        }
                        answer = agentBridge.handle(account, owner, m, resolvedText, rawReplyCtx, images);
                    }
                } else {
                    List<LlmClient.ChatMessage> prompt=new ArrayList<>();
                    prompt.add(LlmClient.ChatMessage.system("你是文本聊天助手。直接回答用户，不能执行服务器操作或访问用户的主机。"));
                    var history=messages.findTop8ByChannelIdAndGenerationAndSenderAndThreadAndStateOrderByIdDesc(c.id,c.generation,m.sender,m.thread,"DONE");
                    for (var prior:history.reversed()) {
                        // 某些既有数据库使用大小写不敏感的排序规则，按外部身份再次核对。
                        if (!m.sender.equals(prior.sender) || !m.thread.equals(prior.thread)) continue;
                        prompt.add(LlmClient.ChatMessage.user(crypto.decrypt(prior.text)));
                        prompt.add(LlmClient.ChatMessage.assistant(crypto.decrypt(prior.answer)));
                    }
                    prompt.add(LlmClient.ChatMessage.user(crypto.decrypt(m.text)));
                    if (current(m)==null || !users.findById(c.ownerId).map(u -> Integer.valueOf(1).equals(u.getStatus())).orElse(false)) {
                        transition(id,"GENERATING","CANCELLED"); return;
                    }
                    answer=llm.chat(prompt);
                }
                if (answer==null || answer.isBlank()) throw new IllegalStateException("empty reply");
                String bounded=answer.codePointCount(0,answer.length())>1800 ? answer.substring(0,answer.offsetByCodePoints(0,1798))+"…" : answer;
                String sealed=crypto.encrypt(bounded);
                tx.executeWithoutResult(s -> messages.ready(id,sealed,System.currentTimeMillis()));
            } catch(RuntimeException failure) {
                transition(id,"GENERATING","FAILED"); service.status(c.id,"模型回复失败，请检查模型连接或额度"); return;
            } finally { LlmUserContext.restore(previous); }
            m=messages.findById(id).orElse(null);
            if (m==null || !"READY".equals(m.state)) return;
        }
        if (current(m)==null || !users.findById(c.ownerId).map(u -> Integer.valueOf(1).equals(u.getStatus())).orElse(false)) {
            transition(id,"READY","CANCELLED"); return;
        }
        if (!transition(id,"READY","SENDING")) return;
        try {
            var account=service.byId(c.id,c.provider);
            if (current(m)==null) { transition(id,"SENDING","CANCELLED"); return; }
            var sender=senders.stream().filter(it -> it.provider().equals(c.provider)).findFirst().orElseThrow();
            sender.send(account,m.inboundId,m.sender,m.thread,crypto.decrypt(m.replyContext),crypto.decrypt(m.answer));
            transition(id,"SENDING","DONE"); service.status(c.id,"最近一次回复已送达平台");
        } catch(Exception failure) {
            // 平台可能已收到回复，保留不确定状态，避免重发同一条私聊。
            transition(id,"SENDING","UNKNOWN"); service.status(c.id,"回复投递未确认，请检查渠道配置和会话");
        }
    }
}
