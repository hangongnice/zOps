package com.aiops.config;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.sql.DataSource;

/** 有界、无输入正文标签的运行指标；管理员 Cookie/Bearer 鉴权。 */
@RestController
public class ObservabilityController implements Filter {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }

    private static final Set<String> GROUPS = Set.of("auth", "agent", "upload", "attachments", "hosts", "ops");
    private static final long[] BOUNDS_MS = {100, 250, 500, 1000, 2500, 5000, 10000, 60000, Long.MAX_VALUE};
    private final Map<String, Stats> stats = new java.util.concurrent.ConcurrentHashMap<>();
    private final UserRepositories.UserRepo users;
    private final DataSource dataSource;
    private final java.nio.file.Path storage;
    private final AtomicLong lastClientEvent = new AtomicLong();
    @org.springframework.beans.factory.annotation.Autowired
    private List<org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor> executors = List.of();
    @org.springframework.beans.factory.annotation.Value("${aiops.backup-dir:${AIOPS_BACKUP_DIR:}}")
    private String backupDir = "";
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MonitoringAccess monitoringAccess;
    public ObservabilityController(UserRepositories.UserRepo users, DataSource dataSource,
        @org.springframework.beans.factory.annotation.Value("${aiops.storage.upload-dir:uploads}") String storage) {
        this.users = users; this.dataSource = dataSource; this.storage = java.nio.file.Path.of(storage).toAbsolutePath();
    }
    private static class Stats {
        final LongAdder count = new LongAdder(), failures = new LongAdder(), nanos = new LongAdder();
        final LongAdder[] buckets = java.util.stream.IntStream.range(0, BOUNDS_MS.length).mapToObj(i -> new LongAdder()).toArray(LongAdder[]::new);
        Map<String, Object> snapshot() {
            long total = count.sum(), target = (long) Math.ceil(total * .95), seen = 0, p95 = 0;
            for (int i=0; i<BOUNDS_MS.length; i++) { seen += buckets[i].sum(); if (seen >= target) { p95 = BOUNDS_MS[i]; break; } }
            return Map.of("requests", total, "failures", failures.sum(), "durationSeconds", nanos.sum()/1e9,
                "p95UpperBoundMs", p95 == Long.MAX_VALUE ? -1 : p95);
        }
    }
    @Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse res = (HttpServletResponse) response;
        String requestId = UUID.randomUUID().toString();
        res.setHeader("X-Request-Id", requestId); req.setAttribute("aiops.requestId", requestId);
        String[] parts = req.getRequestURI().split("/");
        String group = parts.length > 2 && GROUPS.contains(parts[2]) ? parts[2] : "other";
        Stats metric = stats.computeIfAbsent(group, key -> new Stats());
        long start = System.nanoTime(); boolean failed = false;
        try { chain.doFilter(request, response); }
        catch (IOException | ServletException | RuntimeException e) { failed = true; throw e; }
        finally {
            long elapsed = System.nanoTime()-start;
            metric.count.increment(); metric.nanos.add(elapsed);
            if (failed || res.getStatus() >= 500) metric.failures.increment();
            for (int i=0; i<BOUNDS_MS.length; i++) if (elapsed/1_000_000 <= BOUNDS_MS[i]) { metric.buckets[i].increment(); break; }
        }
    }
    private void admin(HttpServletRequest req) {
        if (monitoringAccess != null && monitoringAccess.authorized(req)) return;
        var user = AuthInterceptor.currentUser(req, users);
        if (!effectiveAdmin(user)) throw new BizException(403, "只有管理员可以查看运行指标");
    }
    @GetMapping("/api/admin/observability")
    public ApiResponse<Map<String, Object>> metrics(HttpServletRequest req) {
        admin(req);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("http", stats.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> e.getValue().snapshot())));
        result.put("heapUsedBytes", Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
        result.put("heapMaxBytes", Runtime.getRuntime().maxMemory());
        result.put("diskFreeBytes", storage.toFile().getUsableSpace());
        result.put("backupAgeSeconds", backupAge());
        result.put("executors", executors.stream().map(executor -> Map.of("name", executor.getThreadNamePrefix(),
            "active", executor.getActiveCount(), "pool", executor.getPoolSize(), "queued", executor.getQueueSize())).toList());
        if (dataSource instanceof com.zaxxer.hikari.HikariDataSource pool && pool.getHikariPoolMXBean() != null) {
            var bean = pool.getHikariPoolMXBean();
            result.put("database", Map.of("active", bean.getActiveConnections(), "waiting", bean.getThreadsAwaitingConnection(), "max", pool.getMaximumPoolSize()));
        }
        return ApiResponse.ok(result);
    }
    private long backupAge() {
        if (backupDir.isBlank()) return -1;
        try { return Math.max(0, java.time.Duration.between(java.nio.file.Files.getLastModifiedTime(java.nio.file.Path.of(backupDir, "SHA256SUMS")).toInstant(), java.time.Instant.now()).toSeconds()); }
        catch (IOException e) { return -1; }
    }
    @GetMapping(value="/api/admin/observability/prometheus", produces="text/plain;version=0.0.4;charset=UTF-8")
    public String prometheus(HttpServletRequest req) {
        admin(req);
        StringBuilder output = new StringBuilder();
        stats.forEach((group, metric) -> {
            output.append("aiops_http_requests_total{group=\"").append(group).append("\"} ").append(metric.count.sum()).append('\n');
            output.append("aiops_http_failures_total{group=\"").append(group).append("\"} ").append(metric.failures.sum()).append('\n');
            long cumulative = 0;
            for (int i=0; i<BOUNDS_MS.length; i++) {
                cumulative += metric.buckets[i].sum();
                output.append("aiops_http_duration_seconds_bucket{group=\"").append(group).append("\",le=\"")
                    .append(BOUNDS_MS[i] == Long.MAX_VALUE ? "+Inf" : Double.toString(BOUNDS_MS[i]/1000.0)).append("\"} ").append(cumulative).append('\n');
            }
            output.append("aiops_http_duration_seconds_count{group=\"").append(group).append("\"} ").append(metric.count.sum()).append('\n');
            output.append("aiops_http_duration_seconds_sum{group=\"").append(group).append("\"} ").append(metric.nanos.sum()/1e9).append('\n');
        });
        output.append("aiops_disk_free_bytes ").append(storage.toFile().getUsableSpace()).append('\n');
        output.append("aiops_heap_used_bytes ").append(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()).append('\n');
        output.append("aiops_backup_age_seconds ").append(backupAge()).append('\n');
        for (var executor : executors) {
            String name = executor.getThreadNamePrefix().replaceAll("[^a-zA-Z0-9_-]", "_");
            output.append("aiops_executor_queued{pool=\"").append(name).append("\"} ").append(executor.getQueueSize()).append('\n');
            output.append("aiops_executor_active{pool=\"").append(name).append("\"} ").append(executor.getActiveCount()).append('\n');
        }
        if (dataSource instanceof com.zaxxer.hikari.HikariDataSource pool && pool.getHikariPoolMXBean() != null) {
            output.append("aiops_database_active_connections ").append(pool.getHikariPoolMXBean().getActiveConnections()).append('\n');
            output.append("aiops_database_waiting_connections ").append(pool.getHikariPoolMXBean().getThreadsAwaitingConnection()).append('\n');
            output.append("aiops_database_max_connections ").append(pool.getMaximumPoolSize()).append('\n');
        }
        return output.toString();
    }
    public record ClientEvent(String kind, String route, String release) { }
    @PostMapping("/api/client-errors")
    public ApiResponse<Void> clientError(@RequestBody ClientEvent event, HttpServletRequest req) {
        if (event.kind() == null || !Set.of("vue", "promise", "resource", "window").contains(event.kind())) throw new BizException(400, "错误事件类型无效");
        String route = event.route() == null ? "unknown" : event.route();
        if (!route.matches("/[a-z-]{0,40}")) route = "unknown";
        String release = event.release() != null && event.release().matches("[a-zA-Z0-9._-]{1,64}") ? event.release() : "unknown";
        long now = System.currentTimeMillis(), previous = lastClientEvent.get();
        if (now-previous > 1000 && lastClientEvent.compareAndSet(previous, now)) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("前端异常 kind={} route={} release={} requestId={}", event.kind(), route, release, req.getAttribute("aiops.requestId"));
        }
        return ApiResponse.ok(null);
    }
}
