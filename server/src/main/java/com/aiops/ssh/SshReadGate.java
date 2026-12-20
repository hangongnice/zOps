package com.aiops.ssh;

import com.aiops.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 只读 SSH / 数据库读取的统一准入。
 *
 * <p>三件事：
 * <ol>
 *   <li>全局并发上限：满载时立刻返回 429，而不是把请求堆进线程池；</li>
 *   <li>同主机 single-flight：手动采集与后台采集不会同时对同一台机器开两条 SSH；</li>
 *   <li>显式释放：调用方用 try-with-resources，超时/异常路径也不会漏放。</li>
 * </ol>
 *
 * <p>并发额度按实例计算。后台共用一个较小的额度，留出交互读取空间。
 * 两个后台工作池再按申请比例分配，避免采集长期占满探活所需的容量。
 */
@Component
public class SshReadGate {

    private final Semaphore slots;
    private final Semaphore background;
    private final int metricParallelism;
    private final int probeParallelism;
    /**
     * 主机 -> 当前持有者的唯一 token。
     *
     * <p>不能让多个调用共享一个 boolean 再「置 false + remove」：旧调用释放时
     * 可能把刚拿到锁的新调用从 Map 里移除，第三个调用就会以为没人持有而并发进入。
     * 每个 Permit 持有独立 token，释放时用 {@code remove(hostId, token)} 只移除
     * 自己的所有权；Map 的 putIfAbsent 保证同一主机同时只有一个 token。
     */
    private final ConcurrentHashMap<Long, String> hosts = new ConcurrentHashMap<>();

    /** 手动读取等同一台主机的最长时间：后台 10 秒一轮采集，排队几秒比直接报错友好。 */
    private final long waitMillis;

    /** 单测与内部工具用：不等待，拿不到就立刻失败。 */
    public SshReadGate(int maxConcurrent) {
        this(maxConcurrent, 0);
    }

    public SshReadGate(int maxConcurrent, long waitMillis) {
        this(maxConcurrent, waitMillis, 2, 4, 2);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SshReadGate(@Value("${aiops.ssh.read-max-concurrent:8}") int maxConcurrent,
                       @Value("${aiops.ssh.read-wait-ms:6000}") long waitMillis,
                       @Value("${aiops.ssh.read-interactive-reserve:2}") int interactiveReserve,
                       @Value("${aiops.metric.parallelism:4}") int metrics,
                       @Value("${aiops.probe.parallelism:2}") int probes) {
        int total = Math.max(1, maxConcurrent);
        int capacity = Math.max(1, total - Math.max(1, interactiveReserve));
        this.slots = new Semaphore(total, true);
        this.background = new Semaphore(capacity, true);
        this.waitMillis = Math.max(0, waitMillis);
        metrics = Math.clamp(metrics, 1, 512);
        probes = Math.clamp(probes, 1, 512);
        if (metrics + probes > capacity) {
            // 只有一个后台槽位时两个工作池各保留一个消费者，在同一公平信号量上轮候。
            metrics = Math.clamp(Math.round((double) capacity * metrics / (metrics + probes)),
                1, Math.max(1, capacity - 1));
            probes = Math.max(1, capacity - metrics);
        }
        this.metricParallelism = metrics;
        this.probeParallelism = probes;
    }

    public int metricParallelism() { return metricParallelism; }
    public int probeParallelism() { return probeParallelism; }

    /**
     * 手动入口：拿不到全局槽立刻 429；同主机被占用时最多等 {@code read-wait-ms}。
     *
     * <p>后台采集每 10 秒就要占一次闸门，早先"被占用立即报错"会让用户在页面上
     * 频繁撞到「正在执行另一项读取任务」。串行语义不变，只是排队几秒。
     */
    public Permit acquire(Long hostId) {
        if (!slots.tryAcquire()) {
            throw new BizException(429, "读取任务繁忙，请稍后重试（并发读取已达上限）");
        }
        long deadline = System.nanoTime() + waitMillis * 1_000_000L;
        while (true) {
            String token = UUID.randomUUID().toString();
            if (hosts.putIfAbsent(hostId, token) == null) {
                return new Permit(hostId, token, false);
            }
            if (System.nanoTime() >= deadline) {
                slots.release();
                throw new BizException(429, "这台主机正在执行另一项读取任务，请稍后重试");
            }
            try {
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                slots.release();
                throw new BizException(429, "读取任务被中断，请稍后重试");
            }
        }
    }

    /** 后台入口：拿不到就跳过本轮，不排队、不等待。 */
    public Permit tryAcquire(Long hostId) {
        return backgroundPermit(hostId, 0);
    }

    /** 持续调度在额度用尽时短暂等待，避免扫描整份到期列表再反复重试。 */
    public Permit acquireBackground(Long hostId) {
        return backgroundPermit(hostId, 250);
    }

    private Permit backgroundPermit(Long hostId, long timeoutMs) {
        boolean reserved = false;
        boolean acquired = false;
        boolean granted = false;
        try {
            reserved = background.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS);
            if (!reserved) return null;
            acquired = slots.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS);
            if (!acquired) return null;
            String token = UUID.randomUUID().toString();
            if (hosts.putIfAbsent(hostId, token) != null) return null;
            granted = true;
            return new Permit(hostId, token, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (!granted && acquired) slots.release();
            if (!granted && reserved) background.release();
        }
    }

    public final class Permit implements AutoCloseable {
        private final Long hostId;
        private final String token;
        private final boolean fromBackground;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Permit(Long hostId, String token, boolean fromBackground) {
            this.hostId = hostId;
            this.token = token;
            this.fromBackground = fromBackground;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            // 只释放自己那份所有权；即便重复/乱序释放，也不会误删别人的 token。
            hosts.remove(hostId, token);
            slots.release();
            if (fromBackground) background.release();
        }
    }
}
