package com.aiops.agent;

import java.util.ArrayList;
import java.util.List;
import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 会话事件日志：给每条事件分配会话内单调递增、永不回退的编号。
 *
 * <p>编号必须独立于 history。任务收尾会清空 history 释放内存（见
 * {@link AgentStreamService#releaseHistory}），若编号取自 history.size()，第二轮
 * 就会从 0 重新开始；而前端去重游标是会话级单调的，第二轮内容会被整体当成重复事件丢掉。
 *
 * <p>线程模型：append / snapshot / clear 都在 replayLock 内调用；lastTerminal
 * 另用原子引用，因为新一轮开始时可能在锁外清除它。
 */
final class SseEventLog {

    record Entry(BigInteger id, AgentEvent event) {}

    // 由 replayLock 串行更新；SSE 协议始终传十进制文本。
    private BigInteger nextId = BigInteger.ZERO;
    static final int CAPACITY = 4096;
    private final java.util.ArrayDeque<Entry> entries = new java.util.ArrayDeque<>();
    private boolean truncated;
    boolean truncated() { return truncated; }
    boolean isEmpty() { return entries.isEmpty(); }
    private final AtomicReference<Entry> lastTerminal = new AtomicReference<>();

    /** 追加一条事件，返回它的全局编号。 */
    BigInteger append(AgentEvent event) {
        BigInteger id = nextId;
        nextId = nextId.add(BigInteger.ONE);
        Entry entry = new Entry(id, event);
        if (entries.size() >= CAPACITY) {
            entries.removeFirst();
            truncated = true;
        }
        entries.addLast(entry);
        if (event instanceof AgentEvent.Final || event instanceof AgentEvent.Failed || event instanceof AgentEvent.Cancelled) {
            lastTerminal.set(entry);
        }
        return id;
    }

    /** 当前一轮的事件快照，供 SSE 断线补发使用。 */
    List<Entry> snapshot() {
        return new ArrayList<>(entries);
    }

    /** 只释放内容，编号继续递增。 */
    void clear() {
        entries.clear();
        truncated = false;
    }

    Entry lastTerminal() {
        return lastTerminal.get();
    }

    /** 新一轮开始时调用：上一轮的结束信号不能误伤这一轮的建流。 */
    void clearTerminal() {
        lastTerminal.set(null);
    }
}
