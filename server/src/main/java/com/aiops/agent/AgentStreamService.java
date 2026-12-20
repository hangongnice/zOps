package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 会话的 SSE 连接、事件编号、断线补发与清理。
 *
 * <p>只负责“把事件送到浏览器”，不决定排查是否开始、审批是否通过；运行状态在
 * {@link AgentRunService}。
 */
@org.springframework.stereotype.Service
public class AgentStreamService {

    /** 单个会话最多同时保留几条 SSE 连接：正常重连不会超过 2 条。 */
    private static final int MAX_STREAMS_PER_SESSION = 4;

    private final AppProperties.Agent props;
    private SessionEventService sessionEvents;
    /** 停机开始后不再接受新连接、不再创建新的事件缓冲区。 */
    private volatile boolean shuttingDown;

    private final Map<Long, Stream> streams = new ConcurrentHashMap<>();

    @org.springframework.context.event.EventListener
    public void onModeChanged(com.aiops.config.PlatformAccountService.ModeChanged event) {
        // 保留编号与补发内容，避免其他标签页重连后事件编号倒退。
        streams.values().forEach(stream -> {
            stream.emitters.forEach(SseEmitter::complete);
            stream.emitters.clear();
        });
    }
    private final ScheduledExecutorService HEARTBEAT =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sse-heartbeat");
            t.setDaemon(true);
            return t;
        });

    public AgentStreamService(AppProperties.Agent props) {
        this.props = props;
    }

    /** 事件的持久化副本；纯单元测试不装配时只推流。 */
    @Autowired(required = false)
    public void setSessionEvents(SessionEventService sessionEvents) {
        this.sessionEvents = sessionEvents;
    }

    @PostConstruct
    void startHeartbeat() {
        HEARTBEAT.scheduleAtFixedRate(() -> {
            streams.forEach((sid, s) -> {
                for (SseEmitter em : s.emitters) {
                    try {
                        em.send(SseEmitter.event().comment("keepalive"));
                    } catch (Exception e) {
                        s.emitters.remove(em);
                    }
                }
            });
            // streams 只增不减 —— 会话删了以后 publish() 的 computeIfAbsent
            // 又会把条目建回来，心跳每 30 秒遍历全表。这里在条目数偏多时清掉
            // 「没有任何订阅者」的空壳；真有客户端连上来会重新创建。
            if (streams.size() > 200) {
                cleanupEmptyStreams();
            }
        }, 30, 30, TimeUnit.SECONDS);
    }

    /**
     * 清掉没有任何订阅者的空壳条目。
     *
     * <p>必须与建流注册互斥：建流要「先补发历史、最后才 add emitter」，这个窗口里
     * emitters 是空的。若此时被清理删出 map，emitter 就挂在孤儿对象上 ——
     * 之后 publish 的 computeIfAbsent 会新建一条 Stream，这个连接永远收不到事件、
     * 收不到 ReplayEnd、收不到收尾信号，界面一直卡在「处理中」直到超时。
     * 所以按条目 tryLock：拿不到锁说明正有人注册，跳过这一轮。
     */
    void cleanupEmptyStreams() {
        for (Map.Entry<Long, Stream> e : streams.entrySet()) {
            Stream s = e.getValue();
            if (!s.emitters.isEmpty()) {
                continue;
            }
            if (!s.replayLock.tryLock()) {
                continue;
            }
            try {
                if (s.emitters.isEmpty() && !s.running && s.log.isEmpty() && System.nanoTime() >= s.retainUntil) {
                    streams.remove(e.getKey(), s);
                }
            } finally {
                s.replayLock.unlock();
            }
        }
    }

    /**
     * 拿到会话的 Stream 并持锁返回（调用方负责 unlock）。
     *
     * <p>心跳清理可能恰好赶在 computeIfAbsent 与注册 emitter 之间把空壳删出 map。
     * 所以拿到锁之后再核对一次「map 里还是不是这个实例」：不是就重取，
     * 避免把 emitter 挂到孤儿对象上。
     */
    private Stream lockedStream(Long id) {
        while (true) {
            Stream s = streams.computeIfAbsent(id, k -> new Stream());
            s.replayLock.lock();
            if (streams.get(id) == s) {
                return s;
            }
            // 这个空壳已被清理删掉（此时它还没有订阅者，重来是安全的）
            s.replayLock.unlock();
        }
    }

    /** 建立一条订阅并补发当前一轮的历史；调用方已完成会话归属校验。 */
    SseEmitter connect(Long id) {
        return connect(id, null);
    }

    SseEmitter connect(Long id, Runnable materialAccess) {
        if (shuttingDown) {
            throw new BizException(503, "服务正在停止，请稍后重试");
        }
        // emitter 超时必须比 Agent 的总时长上限更长。
        //
        // 以前两边都是 1800 秒，但总时长只在每轮开头检查：一轮里可能含
        // 审批等待 300 秒 + 模型 60 秒 + SSH 20 秒×N，运行可达 2100 秒以上。
        // 届时连接先断，Final 事件只留在服务端内存里 —— 前端表现为"AI 说到一半卡住"。
        // 多给 10 分钟余量，保证「服务端跑完 → 事件推出去 → 连接才关」。
        long streamTimeoutMs = (props.getMaxTotalSeconds() > 0
            ? props.getMaxTotalSeconds() * 1000L
            : 30 * 60 * 1000L) + 10 * 60 * 1000L;
        // 入口检查与拿到锁之间可能正好发生停机：锁内必须再核对一次，
        // 否则 closeAll 摘掉旧条目后，lockedStream 会重建一个新的并注册 emitter，
        // 留下停机后仍存在的连接与缓冲区。
        return register(id, streamTimeoutMs, materialAccess);
    }

    SseEmitter register(Long id, long streamTimeoutMs) {
        return register(id, streamTimeoutMs, null);
    }

    private SseEmitter register(Long id, long streamTimeoutMs, Runnable materialAccess) {
        // 心跳清理会把没有订阅者的空壳删出 map：拿到锁之后还要核对
        // 「map 里还是不是这个实例」，否则 emitter 会挂在孤儿对象上收不到任何事件。
        Stream s = lockedStream(id);
        if (shuttingDown) {
            s.replayLock.unlock();
            streams.remove(id, s);
            closeStream(s);
            throw new BizException(503, "服务正在停止，请稍后重试");
        }
        SseEmitter em = new QueuedEmitter(streamTimeoutMs,s);

        em.onCompletion(() -> s.emitters.remove(em));
        em.onTimeout(() -> s.emitters.remove(em));
        em.onError(e -> s.emitters.remove(em));

        try {
            if (materialAccess != null) {
                materialAccess.run();
                s.materialAccess = materialAccess;
            }
            // 单会话连接上限：一个账号反复建流即可耗尽 socket 与内存。
            if (s.emitters.size() >= MAX_STREAMS_PER_SESSION) {
                em.complete();
                throw new BizException(429,
                    "这个会话的实时连接过多，请关闭多余的标签页后重试");
            }
            s.emitters.add(em);
            // 锁内 check 之后、add 之前仍可能开始停机；add 后再核对一次，
            // 避免 emitter 挂在一个已从 map 摘掉的 Stream 上永远收不到 complete。
            if (shuttingDown) {
                s.emitters.remove(em);
                em.complete();
                streams.remove(id, s);
                closeStream(s);
                throw new BizException(503, "服务正在停止，请稍后重试");
            }
            // 删除会话走的是另一条路：close() 先把条目摘出 map，再遍历并清空 emitters。
            // 若我们在它遍历之后才 add，这个 emitter 就挂在一个已不在 map 的 Stream 上，
            // 永远收不到事件也收不到 complete（前端会一直停在「处理中」直到超时）。
            // add 之后核对实例身份，命中则摘除并关闭。
            if (streams.get(id) != s) {
                s.emitters.remove(em);
                em.complete();
                throw new BizException(503, "会话已关闭，请重新打开");
            }

            boolean replayed = true;
            if (s.log.truncated()) {
                try { em.send(SseEmitter.event().name("ReplayGap").data("{}")); }
                catch (IOException | IllegalStateException error) { s.emitters.remove(em); replayed=false; }
            }
            SseEventLog.Entry lastReplayed = null;
            for (SseEventLog.Entry entry : s.log.snapshot()) {
                lastReplayed = entry;
                try {
                    em.send(SseEmitter.event()
                        .id(String.valueOf(entry.id()))
                        .name(entry.event().getClass().getSimpleName())
                        .data(entry.event()));
                } catch (IOException | IllegalStateException io) {
                    s.emitters.remove(em);
                    replayed = false;
                    break;
                }
            }

            // 历史可能已被任务收尾清空（见 releaseHistory）。重连的客户端只能靠 REST
            // 补齐内容，但「这一轮结束了」必须由这里补发，否则界面会一直停留在
            // 「正在思考」（包括排查中断线、断线期间跑完的情况）。
            // 仍在历史里就别补第二次；补发沿用事件原编号，不能重新编号。
            SseEventLog.Entry terminal = s.log.lastTerminal();
            if (replayed && terminal != null && terminal != lastReplayed) {
                try {
                    em.send(SseEmitter.event()
                        .id(String.valueOf(terminal.id()))
                        .name(terminal.event().getClass().getSimpleName())
                        .data(terminal.event()));
                } catch (IOException | IllegalStateException io) {
                    s.emitters.remove(em);
                }
            }

            if (replayed) {
                try {
                    em.send(SseEmitter.event().name("ReplayEnd").data("{}"));
                } catch (IOException | IllegalStateException io) {
                    s.emitters.remove(em);
                }
            }
        } finally {
            s.replayLock.unlock();
        }
        return em;
    }

    /** 追加事件并推给该会话的全部订阅者；编号与补发互斥。 */
    void publish(Long sessionId, AgentEvent e) {
        // 停机后数据库可能已不可用：不再持久化，也不重建已关闭的事件缓冲区。
        if (shuttingDown) {
            return;
        }
        if (sessionEvents != null) sessionEvents.capture(sessionId, e);
        send(sessionId, e);
    }

    /**
     * 停机专用：只做 SSE 推送、不写事件表。
     *
     * <p>锁丢失/停机时数据库可能已不可用，同步写入会卡在连接超时上；这里跳过
     * {@link SessionEventService#capture}，只把本次结束信号发给已连接的客户端。
     * 发送本身仍可能受连接状态影响，所以调用方先置位全部取消标志、再调用这里。
     */
    void publishTransient(Long sessionId, AgentEvent e) {
        send(sessionId, e);
    }

    private void send(Long sessionId, AgentEvent e) {
        if (shuttingDown) {
            return;
        }
        // 必须走 lockedStream：心跳清理可能在 computeIfAbsent 与加锁之间把这个空壳
        // 摘出 map，那样事件会写进一个已经没人持有引用的 Stream —— 之后建流的客户端
        // 拿到的是另一个实例，补发里缺这一段。lockedStream 会在锁内复核实例身份。
        Stream s = lockedStream(sessionId);
        try {
            var seq = s.log.append(e);
            if (!s.emitters.isEmpty() && s.materialAccess != null) {
                try { s.materialAccess.run(); }
                catch (RuntimeException denied) {
                    s.emitters.forEach(SseEmitter::complete);
                    s.emitters.clear();
                    return;
                }
            }
            for (SseEmitter em : s.emitters) {
                try {
                    em.send(SseEmitter.event()
                        .id(String.valueOf(seq))
                        .name(e.getClass().getSimpleName())
                        .data(e));
                } catch (IOException | IllegalStateException ex) {
                    s.emitters.remove(em);
                }
            }
        } finally {
            s.replayLock.unlock();
        }
    }

    /** 删除会话或收尾时断开该会话的全部连接并释放事件内容。 */
    void close(Long sessionId) {
        Stream s = streams.remove(sessionId);
        if (s != null) {
            closeStream(s);
        }
    }

    private void closeStream(Stream s) {
        for (SseEmitter em : s.emitters) {
            try {
                em.complete();
            } catch (Exception ignored) {
            }
        }
        s.emitters.clear();

        // log 是普通 ArrayList，publish() 在 replayLock 内 add；
        // 这里不持锁清空，会和正在补发的线程撞上（丢事件或 IndexOutOfBounds）。
        s.replayLock.lock();
        try {
            s.log.clear();
        } finally {
            s.replayLock.unlock();
        }
    }

    /**
     * 关闭全部 SSE 连接并释放事件内容。
     *
     * <p>停机时由运行服务在 {@code ContextClosedEvent} 阶段先取消运行、再调用这里，
     * 不能等 {@code @PreDestroy}：Tomcat 的优雅等待会先阻塞 45 秒。
     * 重复调用安全（已删掉的会话再 close 是空操作）。
     */
    void closeAll() {
        shuttingDown = true;
        HEARTBEAT.shutdownNow();
        for (Long id : List.copyOf(streams.keySet())) {
            Stream s = streams.remove(id);
            if (s == null) {
                continue;
            }
            // 停机路径刻意不抢 replayLock：此刻可能有线程正在锁内给半开连接写事件，
            // 抢锁会把整个关停拖住。只关闭连接、不清事件缓冲——进程即将退出，内存随之释放。
            for (SseEmitter em : s.emitters) {
                try {
                    em.complete();
                } catch (Exception ignored) {
                }
            }
            s.emitters.clear();
        }
    }

    @org.springframework.context.event.EventListener(
        org.springframework.context.event.ContextClosedEvent.class)
    @org.springframework.core.annotation.Order(
        org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 1)
    void onContextClosed() {
        closeAll();
    }

    @jakarta.annotation.PreDestroy
    void onShutdown() {
        closeAll();
    }

    /** 受理 runLoop 时递增该会话 Stream 的代次；返回本任务的代次号。 */
    long bumpGeneration(Long sessionId) {
        // 停机后不再创建新的缓冲区；-1 不会被 releaseHistory 当成有效代次。
        if (shuttingDown) {
            return -1;
        }
        // 与 publish 同理走 lockedStream：被心跳清掉的空壳上递增代次，
        // 收尾时的 releaseHistory 会因为 map 里已经不是这个实例而永远清不掉。
        Stream s = lockedStream(sessionId);
        try {
            // 新一轮开始：上一轮的结束信号必须清掉，否则这轮刚建流就被告知「已结束」
            s.running = true;
            s.log.clearTerminal();
            return s.generation.incrementAndGet();
        } finally {
            s.replayLock.unlock();
        }
    }

    /**
     * 任务收尾时释放事件历史：
     * Stream.history 持有整个排查过程的事件（含完整 stdout/stderr 预览），
     * 若只在删除会话时清理，长期运行会导致内存持续增长。
     *
     * <p>只清 history、不动 emitters：连接由前端断开 / 心跳失败 / 30 分钟超时自然回收，
     * 此处 complete 会破坏前端「任务结束后保持连接」的行为。
     *
     * <p>清掉 history 会影响断线重连：客户端依靠补发获得结束信号，若 Final 进入 history
     * 后立即被清空，重连时补发到空历史，界面会一直停留在处理中。因此结束信号单独保留
     * 一份 O(1) 的副本：补发完 history 后，若它未被补发过就再补这一条（见 {@link #connect}）。
     *
     * <p>必须核对代次：清理瞬间若新 runLoop 已接棒（generation 已变）则跳过 ——
     * 新任务的事件由它自己收尾时清。锁内二次核对，防 check 与 clear 之间有人接棒。
     */
    void releaseHistory(Long sessionId, long gen) {
        Stream s = streams.get(sessionId);
        if (s == null || s.generation.get() != gen) {
            return;
        }
        s.replayLock.lock();
        try {
            if (s.generation.get() == gen) {
                s.running = false;
                s.retainUntil = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
                s.log.clear();
            }
        } finally {
            s.replayLock.unlock();
        }
    }

    // 在重放锁内仅入队，连接各自有序发送。慢连接单独断开并通过重连补发。
    private static final class QueuedEmitter extends SseEmitter {
        private final Stream stream;
        private final java.util.concurrent.ArrayBlockingQueue<SseEventBuilder> pending =
                new java.util.concurrent.ArrayBlockingQueue<>(SseEventLog.CAPACITY + 64);
        private final java.util.concurrent.atomic.AtomicBoolean draining = new java.util.concurrent.atomic.AtomicBoolean();
        private volatile boolean closed;

        QueuedEmitter(long timeout, Stream stream) {
            super(timeout);
            this.stream = stream;
        }

        @Override public void send(SseEventBuilder event) throws IOException {
            if (closed) throw new IllegalStateException("实时连接已关闭");
            if (!pending.offer(event)) {
                complete();
                throw new IOException("实时连接阻塞，需重新同步");
            }
            dispatch();
        }

        private void dispatch() {
            if (!draining.compareAndSet(false,true)) return;
            Thread.startVirtualThread(() -> {
                try {
                    SseEventBuilder event;
                    while (!closed && (event = pending.poll()) != null) super.send(event);
                } catch (IOException | IllegalStateException failed) {
                    complete();
                } finally {
                    draining.set(false);
                    if (!closed && !pending.isEmpty()) dispatch();
                }
            });
        }

        @Override public void complete() {
            if (closed) return;
            closed = true;
            pending.clear();
            stream.emitters.remove(this);
            Thread.startVirtualThread(super::complete);
        }
    }

    static final class Stream {
        boolean running;
        long retainUntil;
        Runnable materialAccess;
        // 编号与内容分离：收尾清空内容时编号必须继续递增，否则第二轮会被前端去重门整体吞掉。
        final SseEventLog log = new SseEventLog();
        final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

        // replayLock 让「注册 emitter → 补发历史 → 发 ReplayEnd」与 publish() 互斥。
        // 否则补发窗口内到达的新事件会造成序号重复，被前端按 id 去重后永久丢弃；
        // 历史较长时该窗口并不只有毫秒级。
        final java.util.concurrent.locks.ReentrantLock replayLock =
            new java.util.concurrent.locks.ReentrantLock();

        // 每次 runLoop 受理时 +1（见 bumpGeneration）。任务收尾时按代次清理
        // history：若清理瞬间已有新 runLoop 接棒（generation 已变）则跳过，
        // 防止误清新任务刚产生的事件。
        final java.util.concurrent.atomic.AtomicLong generation =
            new java.util.concurrent.atomic.AtomicLong();
    }
}
