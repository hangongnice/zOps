package com.aiops.gateway;

import com.aiops.agent.TaskMode;
import com.aiops.security.SecurityService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Optional;

/** 管理 IM 私聊线程与 AgentSession、当前目标主机及最近推送告警上下文的绑定。 */
@Service
public class GatewayThreadService {
    private static final long ALERT_CONTEXT_TTL_MS = Duration.ofMinutes(30).toMillis();

    public record PushedContext(Long alertId, Long hostId, String summary, long pushedAtMs) {}

    private final GatewayRepos.Threads threads;
    private final SecurityService crypto;

    public GatewayThreadService(GatewayRepos.Threads threads, SecurityService crypto) {
        this.threads = threads;
        this.crypto = crypto;
    }

    @Transactional
    public GatewayThread getOrCreate(String channelId, long generation, String sender, String thread) {
        return threads.findByChannelIdAndGenerationAndSenderAndThread(channelId, generation, sender, thread)
            .orElseGet(() -> {
                GatewayThread t = new GatewayThread();
                t.channelId = channelId;
                t.generation = generation;
                t.sender = sender;
                t.thread = thread;
                t.taskMode = TaskMode.DIAGNOSE.wire();
                t.updatedMs = System.currentTimeMillis();
                return threads.saveAndFlush(t);
            });
    }

    @Transactional
    public GatewayThread bindHost(String channelId, long generation, String sender, String thread, Long hostId) {
        GatewayThread t = getOrCreate(channelId, generation, sender, thread);
        t.hostId = hostId;
        t.groupId = null;
        t.updatedMs = System.currentTimeMillis();
        return threads.save(t);
    }

    @Transactional
    public GatewayThread setTaskMode(String channelId, long generation, String sender, String thread, TaskMode mode) {
        GatewayThread t = getOrCreate(channelId, generation, sender, thread);
        t.taskMode = mode == null ? TaskMode.DIAGNOSE.wire() : mode.wire();
        t.updatedMs = System.currentTimeMillis();
        return threads.save(t);
    }

    @Transactional
    public GatewayThread bindSession(String channelId, long generation, String sender, String thread, Long sessionId) {
        GatewayThread t = getOrCreate(channelId, generation, sender, thread);
        t.agentSessionId = sessionId;
        t.updatedMs = System.currentTimeMillis();
        return threads.save(t);
    }

    @Transactional
    public GatewayThread resetSession(String channelId, long generation, String sender, String thread) {
        GatewayThread t = getOrCreate(channelId, generation, sender, thread);
        t.agentSessionId = null;
        t.updatedMs = System.currentTimeMillis();
        return threads.save(t);
    }

    @Transactional
    public void recordPushedContext(String channelId, long generation, String sender, String thread,
                                    Long alertId, Long hostId, String summary) {
        if (channelId == null || sender == null || summary == null || summary.isBlank()) return;
        String targetThread = (thread == null || thread.isBlank()) ? sender : thread;
        GatewayThread t = threads.findByChannelIdAndGenerationAndSenderAndThread(channelId, generation, sender, targetThread)
            .orElseGet(() -> threads.findByChannelIdAndGenerationAndSenderOrderByUpdatedMsDesc(channelId, generation, sender)
                .stream().findFirst().orElseGet(() -> {
                    GatewayThread created = new GatewayThread();
                    created.channelId = channelId;
                    created.generation = generation;
                    created.sender = sender;
                    created.thread = targetThread;
                    created.taskMode = TaskMode.DIAGNOSE.wire();
                    return created;
                }));
        t.lastAlertId = alertId;
        t.lastAlertHostId = hostId;
        String clipped = summary.length() > 800 ? summary.substring(0, 800) : summary;
        t.lastAlertSummary = crypto.encrypt(clipped);
        t.lastAlertMs = System.currentTimeMillis();
        t.updatedMs = t.lastAlertMs;
        threads.save(t);
    }

    public Optional<PushedContext> recentPushedContext(GatewayThread t) {
        if (t == null || t.lastAlertSummary == null || t.lastAlertSummary.isBlank()) return Optional.empty();
        if (System.currentTimeMillis() - t.lastAlertMs > ALERT_CONTEXT_TTL_MS) return Optional.empty();
        String text = crypto.decrypt(t.lastAlertSummary);
        if (text == null || text.isBlank()) return Optional.empty();
        return Optional.of(new PushedContext(t.lastAlertId, t.lastAlertHostId, text, t.lastAlertMs));
    }
}
