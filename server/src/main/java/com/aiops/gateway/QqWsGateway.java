package com.aiops.gateway;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * QQ 官方机器人 v2 WebSocket 长连接客户端。
 *
 * <p>采用出站 WSS 长连接 + 应用层心跳 + 指数退避重连 + 5 分钟入站去重，
 * 无需公网域名、HTTPS 证书或开放端口即可接收私聊消息（{@code C2C_MESSAGE_CREATE}）。
 */
@Component
public class QqWsGateway {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GatewayOwnership ownership;

    private static final Logger log = LoggerFactory.getLogger(QqWsGateway.class);
    private static final URI GATEWAY_URI = URI.create("https://api.sgroup.qq.com/gateway");
    /** GROUP_AND_C2C_EVENT (1 << 25)，用于订阅 QQ 单聊与群聊机器人事件。 */
    static final int INTENT_GROUP_AND_C2C = 1 << 25;
    private static final long[] BACKOFF_SECONDS = {2, 5, 10, 30, 60};
    private static final long DEDUP_WINDOW_MS = Duration.ofMinutes(5).toMillis();

    private final GatewayService service;
    private final QqGateway qq;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2,
        Thread.ofVirtual().name("qq-ws-", 0).factory());
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final Map<String, Long> recentIds = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public QqWsGateway(GatewayService service, QqGateway qq, ObjectMapper json) {
        this.service = service;
        this.qq = qq;
        this.json = json;
    }

    @Scheduled(initialDelay = 12_000, fixedDelay = 5_000)
    public void reconcile() {
        if (ownership != null && !ownership.owns()) {
            connections.values().forEach(Connection::close);
            connections.clear();
            return;
        }
        if (stopped.get()) return;
        List<GatewayAccount> desired = service.enabled("qq").stream()
            .filter(GatewayAccount::usesWebsocket)
            .filter(a -> a.secret() != null && !a.secret().isBlank() && a.allowedSender() != null && !a.allowedSender().isBlank())
            .toList();
        Set<String> activeKeys = ConcurrentHashMap.newKeySet();
        for (GatewayAccount a : desired) {
            activeKeys.add(a.id());
            Connection existing = connections.get(a.id());
            if (existing != null && existing.account.generation() == a.generation() && existing.alive.get()) {
                continue;
            }
            if (existing != null) existing.close();
            if (existing != null && existing.nextRetryMs > System.currentTimeMillis()
                && existing.account.generation() == a.generation()) {
                continue;
            }
            int nextAttempt = existing != null && existing.account.generation() == a.generation()
                ? existing.attempt : 0;
            Connection conn = new Connection(a, nextAttempt);
            connections.put(a.id(), conn);
            scheduler.execute(() -> open(conn));
        }
        connections.entrySet().removeIf(e -> {
            if (!activeKeys.contains(e.getKey())) {
                e.getValue().close();
                return true;
            }
            return false;
        });
        long cutoff = System.currentTimeMillis() - DEDUP_WINDOW_MS;
        recentIds.entrySet().removeIf(e -> e.getValue() < cutoff);
    }

    private void open(Connection conn) {
        if (stopped.get() || !conn.alive.get()) return;
        try {
            String token = qq.accessToken(conn.account);
            URI wsUri = fetchGatewayUri(token);
            if (!isOfficialQqWs(wsUri)) throw new IOException("QQ 网关返回了不受信任的地址");
            conn.token = token;
            WebSocket ws = http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .buildAsync(wsUri, new Listener(conn))
                .get(15, TimeUnit.SECONDS);
            conn.socket.set(ws);
            if (!conn.alive.get() || stopped.get() || connections.get(conn.account.id()) != conn) {
                conn.socket.compareAndSet(ws,null);
                ws.abort();
                return;
            }
        } catch (Exception e) {
            log.warn("QQ 长连接建立失败 channel={}：{}", conn.account.id(), e.getMessage());
            scheduleReconnect(conn, "QQ 长连接断开，等待重连");
        }
    }

    private URI fetchGatewayUri(String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(GATEWAY_URI)
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "QQBot " + token)
            .GET().build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 65536));
        if (res.statusCode() / 100 != 2) throw new IOException("获取 QQ 网关失败 HTTP " + res.statusCode());
        String url = json.readTree(res.body()).path("url").asText("");
        if (url.isBlank()) throw new IOException("QQ 网关响应缺少 url");
        return URI.create(url);
    }

    static boolean isOfficialQqWs(URI uri) {
        if (uri == null || !"wss".equalsIgnoreCase(uri.getScheme())) return false;
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        return host.equals("qq.com") || host.endsWith(".qq.com");
    }

    /** 处理一条 QQ WebSocket JSON 载荷（供在线回调与单元测试共用）。 */
    void handlePayload(Connection conn, String payload) {
        try {
            JsonNode root = json.readTree(payload);
            int op = root.path("op").asInt(-1);
            if (root.has("s") && !root.path("s").isNull()) {
                conn.lastSeq.set(root.path("s").asLong());
            }
            switch (op) {
                case 10 -> {
                    long interval = Math.max(10_000L, Math.min(120_000L,
                        root.path("d").path("heartbeat_interval").asLong(45_000L)));
                    startHeartbeat(conn, interval);
                    sendIdentify(conn);
                }
                case 0 -> {
                    String type = root.path("t").asText("");
                    if ("READY".equals(type)) {
                        conn.attempt = 0;
                        service.status(conn.account.id(), "QQ 长连接已就绪");
                    } else if ("C2C_MESSAGE_CREATE".equals(type)) {
                        dispatchC2cEvent(conn.account, root.path("d"));
                    }
                }
                case 7, 9 -> scheduleReconnect(conn, "QQ 网关要求重新连接");
                default -> { /* Op 11 心跳回执等忽略 */ }
            }
        } catch (Exception e) {
            log.debug("解析 QQ WebSocket 报文失败：{}", e.getMessage());
        }
    }

    void dispatchC2cEvent(GatewayAccount account, JsonNode data) {
        if (data == null || data.isMissingNode()) return;
        JsonNode author = data.path("author");
        if (author.path("bot").asBoolean(false)) return;
        String sender = author.path("user_openid").asText("");
        String inbound = data.path("id").asText("");
        if (!BotReplyHttp.permits(account, sender) || !sender.matches("[A-Za-z0-9_-]{1,190}")
            || inbound.isBlank() || inbound.length() > 250) {
            return;
        }
        String dedupKey = account.id() + ":" + inbound;
        long now = System.currentTimeMillis();
        Long prev = recentIds.putIfAbsent(dedupKey, now);
        if (prev != null && now - prev < DEDUP_WINDOW_MS) return;

        String text = data.path("content").asText("").trim();
        String mediaJson = extractAttachmentsJson(data.path("attachments"));
        if (text.isBlank() && mediaJson == null) return;
        if (text.length() > 6000) text = text.substring(0, 6000);
        service.receive(account, inbound, sender, sender, text, "", mediaJson);
    }

    String extractAttachmentsJson(JsonNode attachments) {
        if (attachments == null || !attachments.isArray() || attachments.isEmpty()) return null;
        List<Map<String, String>> items = new ArrayList<>();
        for (JsonNode att : attachments) {
            String url = att.path("url").asText("");
            String contentType = att.path("content_type").asText("").toLowerCase(Locale.ROOT);
            String filename = att.path("filename").asText("");
            if (url.isBlank()) continue;
            if (contentType.startsWith("image/") || contentType.startsWith("audio/")) {
                Map<String, String> item = new LinkedHashMap<>();
                item.put("kind", contentType.startsWith("image/") ? "qq_image" : "qq_audio");
                item.put("url", url);
                item.put("contentType", contentType);
                if (!filename.isBlank()) item.put("filename", filename);
                items.add(item);
                if (items.size() >= 4) break;
            }
        }
        if (items.isEmpty()) return null;
        return json.writeValueAsString(Map.of("kind", "qq_attachments", "items", items));
    }

    private void startHeartbeat(Connection conn, long intervalMs) {
        ScheduledFuture<?> old = conn.heartbeat.getAndSet(null);
        if (old != null) old.cancel(false);
        ScheduledFuture<?> next = scheduler.scheduleAtFixedRate(() -> {
            WebSocket ws = conn.socket.get();
            if (ws == null || !conn.alive.get()) return;
            try {
                Map<String, Object> beat = new LinkedHashMap<>();
                beat.put("op", 1);
                beat.put("d", conn.lastSeq.get());
                synchronized (conn) { ws.sendText(json.writeValueAsString(beat), true).orTimeout(8, TimeUnit.SECONDS).join(); }
            } catch (Exception e) {
                scheduleReconnect(conn, "QQ 心跳发送失败，准备重连");
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        conn.heartbeat.set(next);
        if (!conn.alive.get() && conn.heartbeat.compareAndSet(next, null)) next.cancel(true);
    }

    private void sendIdentify(Connection conn) {
        WebSocket ws = conn.socket.get();
        if (ws == null || !conn.alive.get()) return;
        Map<String, Object> identify = Map.of(
            "op", 2,
            "d", Map.of(
                "token", "QQBot " + conn.token,
                "intents", INTENT_GROUP_AND_C2C,
                "shard", List.of(0, 1)
            )
        );
        synchronized (conn) { ws.sendText(json.writeValueAsString(identify), true).orTimeout(8, TimeUnit.SECONDS).join(); }
    }

    private void scheduleReconnect(Connection conn, String statusText) {
        if (!conn.alive.compareAndSet(true, false)) return;
        conn.closeResources();
        long delaySec = BACKOFF_SECONDS[Math.min(conn.attempt, BACKOFF_SECONDS.length - 1)];
        conn.attempt = Math.min(conn.attempt + 1, BACKOFF_SECONDS.length - 1);
        conn.nextRetryMs = System.currentTimeMillis() + delaySec * 1000L;
        if (!stopped.get()) {
            try { service.status(conn.account.id(), statusText); } catch (RuntimeException ignored) {}
        }
    }

    @PreDestroy
    public void stop() {
        stopped.set(true);
        connections.values().forEach(Connection::close);
        connections.clear();
        scheduler.shutdownNow();
    }

    static final class Connection {
        final GatewayAccount account;
        final AtomicBoolean alive = new AtomicBoolean(true);
        final AtomicReference<WebSocket> socket = new AtomicReference<>();
        final AtomicReference<ScheduledFuture<?>> heartbeat = new AtomicReference<>();
        final AtomicReference<Long> lastSeq = new AtomicReference<>(null);
        volatile String token = "";
        volatile int attempt;
        volatile long nextRetryMs;

        Connection(GatewayAccount account, int attempt) {
            this.account = account;
            this.attempt = attempt;
        }

        void close() {
            alive.set(false);
            closeResources();
        }

        void closeResources() {
            ScheduledFuture<?> hb = heartbeat.getAndSet(null);
            if (hb != null) hb.cancel(true);
            WebSocket ws = socket.getAndSet(null);
            if (ws != null) {
                try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "closing"); } catch (Exception ignored) {}
                ws.abort();
            }
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final Connection conn;
        private final StringBuilder buffer = new StringBuilder();

        Listener(Connection conn) { this.conn = conn; }

        @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (buffer.length() > 512 * 1024) {
                buffer.setLength(0);
                scheduleReconnect(conn, "QQ 报文过大，重置连接");
                return CompletableFuture.completedFuture(null);
            }
            if (last) {
                String msg = buffer.toString();
                buffer.setLength(0);
                scheduler.execute(() -> handlePayload(conn, msg));
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            scheduleReconnect(conn, "QQ 长连接已关闭，准备重连");
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            scheduleReconnect(conn, "QQ 长连接异常，准备重连");
        }
    }
}
