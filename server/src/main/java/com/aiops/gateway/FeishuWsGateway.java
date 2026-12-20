package com.aiops.gateway;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 飞书开放平台 WebSocket 长连接客户端。
 *
 * <p>无需配置公网 Webhook 地址、Encrypt Key 或 Verification Token，服务端主动连接
 * {@code /callback/ws/endpoint} 接收私聊文本、图片、语音事件以及交互卡片点击回调（{@code card.action.trigger}）。
 */
@Component
public class FeishuWsGateway {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GatewayOwnership ownership;

    private static final Logger log = LoggerFactory.getLogger(FeishuWsGateway.class);
    private static final URI ENDPOINT_URI = URI.create("https://open.feishu.cn/callback/ws/endpoint");
    private static final long[] BACKOFF_SECONDS = {2, 5, 10, 30, 60};
    private static final long FRAGMENT_TTL_MS = Duration.ofSeconds(60).toMillis();

    private final GatewayService service;
    private final BotWebhookController webhook;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2,
        Thread.ofVirtual().name("feishu-ws-", 0).factory());
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final Map<String, FragmentBuffer> fragments = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public FeishuWsGateway(GatewayService service, BotWebhookController webhook, ObjectMapper json) {
        this.service = service;
        this.webhook = webhook;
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
        List<GatewayAccount> desired = service.enabled("feishu").stream()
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
            if (existing != null && existing.nextRetryMs > System.currentTimeMillis()
                && existing.account.generation() == a.generation()) {
                continue;
            }
            if (existing != null) existing.close();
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
        long cutoff = System.currentTimeMillis() - FRAGMENT_TTL_MS;
        fragments.entrySet().removeIf(e -> e.getValue().createdMs < cutoff);
    }

    private void open(Connection conn) {
        if (stopped.get() || !conn.alive.get()) return;
        try {
            EndpointConfig cfg = fetchEndpoint(conn.account);
            if (!isOfficialFeishuWs(cfg.uri())) throw new IOException("飞书长连接返回了不受信任的地址");
            conn.serviceId = parseServiceId(cfg.uri());
            WebSocket ws = http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .buildAsync(cfg.uri(), new Listener(conn))
                .get(15, TimeUnit.SECONDS);
            conn.socket.set(ws);
            if (!conn.alive.get() || stopped.get() || connections.get(conn.account.id()) != conn) {
                conn.socket.compareAndSet(ws,null);
                ws.abort();
                return;
            }
            conn.attempt = 0;
            startHeartbeat(conn, cfg.pingIntervalSec());
            service.status(conn.account.id(), "飞书长连接已就绪");
        } catch (Exception e) {
            log.warn("飞书长连接建立失败 channel={}：{}", conn.account.id(), e.getMessage());
            scheduleReconnect(conn, "飞书长连接断开，等待重连");
        }
    }

    record EndpointConfig(URI uri, int pingIntervalSec) {}

    private EndpointConfig fetchEndpoint(GatewayAccount a) throws Exception {
        byte[] body = json.writeValueAsBytes(Map.of("AppID", a.appId(), "AppSecret", a.secret()));
        HttpRequest req = HttpRequest.newBuilder(ENDPOINT_URI)
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .header("locale", "zh")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 65536));
        if (res.statusCode() / 100 != 2) throw new IOException("获取飞书长连接地址失败 HTTP " + res.statusCode());
        JsonNode root = json.readTree(res.body());
        if (root.path("code").asInt(-1) != 0) throw new IOException("飞书长连接接口拒绝（code=" + root.path("code").asInt() + "）");
        JsonNode data = root.path("data");
        String url = data.path("URL").asText("");
        if (url.isBlank()) throw new IOException("飞书长连接响应缺少 URL");
        int ping = Math.max(15, Math.min(300, data.path("ClientConfig").path("PingInterval").asInt(120)));
        return new EndpointConfig(URI.create(url), ping);
    }

    static boolean isOfficialFeishuWs(URI uri) {
        if (uri == null || !"wss".equalsIgnoreCase(uri.getScheme())) return false;
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        return host.endsWith(".feishu.cn") || host.endsWith(".larksuite.com") || host.endsWith(".larkoffice.com");
    }

    static int parseServiceId(URI uri) {
        if (uri == null || uri.getRawQuery() == null) return 0;
        for (String pair : uri.getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && "service_id".equals(kv[0])) {
                try { return Integer.parseInt(kv[1]); } catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    /** 处理一条二进制帧并在需要时返回 ACK 帧字节（供在线回调与单元测试共用）。 */
    byte[] handleFrame(GatewayAccount account, byte[] rawFrame) throws IOException {
        FeishuPbFrame frame = FeishuPbFrame.decode(rawFrame);
        if (frame.method == FeishuPbFrame.METHOD_CONTROL) {
            return null;
        }
        if (frame.method != FeishuPbFrame.METHOD_DATA) return null;

        long started = System.currentTimeMillis();
        byte[] payload = reassemble(account.id(), frame);
        if (payload == null) return null;

        String type = frame.header("type");
        Map<String, Object> responseBody = dispatchEventPayload(account, type, payload);
        byte[] ackPayload;
        if (responseBody == null || responseBody.isEmpty()) {
            ackPayload = "{\"code\":200}".getBytes(StandardCharsets.UTF_8);
        } else {
            String encodedData = Base64.getEncoder().encodeToString(json.writeValueAsBytes(responseBody));
            ackPayload = json.writeValueAsBytes(Map.of("code", 200, "data", encodedData));
        }
        return frame.withAck(ackPayload, System.currentTimeMillis() - started).encode();
    }

    Map<String, Object> dispatchEventPayload(GatewayAccount account, String frameType, byte[] payload) {
        try {
            JsonNode envelope = json.readTree(payload);
            JsonNode header = envelope.path("header");
            String eventType = header.path("event_type").asText("");
            if ("card".equalsIgnoreCase(frameType) || "card.action.trigger".equals(eventType)) {
                return webhook.handleFeishuCardAction(account, envelope.path("event"));
            }
            if (!"im.message.receive_v1".equals(eventType)) return Map.of();
            JsonNode event = envelope.path("event"), author = event.path("sender"), message = event.path("message");
            String msgType = message.path("message_type").asText("");
            if (!"user".equals(author.path("sender_type").asText("")) || !"p2p".equals(message.path("chat_type").asText(""))) {
                return Map.of();
            }
            String sender = author.path("sender_id").path("open_id").asText("");
            String thread = message.path("chat_id").asText("");
            String inbound = message.path("message_id").asText("");
            if (!BotReplyHttp.permits(account, sender)
                || !inbound.matches("om_[A-Za-z0-9_-]{1,180}")
                || !sender.matches("ou_[A-Za-z0-9_-]{1,180}")
                || !thread.matches("oc_[A-Za-z0-9_-]{1,180}")) {
                return Map.of();
            }
            JsonNode content = json.readTree(message.path("content").asText(""));
            if ("text".equals(msgType)) {
                String text = content.path("text").asText("");
                if (!text.isBlank() && text.length() <= 6000) {
                    service.receive(account, inbound, sender, thread, text, "");
                }
            } else if ("image".equals(msgType)) {
                String imageKey = content.path("image_key").asText("");
                if (!imageKey.isBlank()) {
                    String mediaJson = json.writeValueAsString(Map.of("kind", "feishu_image", "imageKey", imageKey));
                    service.receive(account, inbound, sender, thread, "请分析这张截图/图片中的报错或状态信息。", "", mediaJson);
                }
            } else if ("audio".equals(msgType)) {
                String fileKey = content.path("file_key").asText("");
                if (!fileKey.isBlank()) {
                    String mediaJson = json.writeValueAsString(Map.of("kind", "feishu_audio", "fileKey", fileKey));
                    service.receive(account, inbound, sender, thread, "[语音消息]", "", mediaJson);
                }
            }
        } catch (Exception e) {
            log.debug("处理飞书长连接事件失败：{}", e.getMessage());
        }
        return Map.of();
    }

    private byte[] reassemble(String channelId, FeishuPbFrame frame) {
        int sum = parseInt(frame.header("sum"), 1);
        int seq = parseInt(frame.header("seq"), 0);
        if (sum <= 1) return frame.payload;
        if (sum > 32 || seq < 0 || seq >= sum) return null;
        String msgId = frame.header("message_id");
        if (msgId.isBlank()) return frame.payload;
        String key = channelId + ":" + msgId;
        if (fragments.size() >= 128 && !fragments.containsKey(key)) return null;
        FragmentBuffer buf = fragments.computeIfAbsent(key, k -> new FragmentBuffer(sum));
        if (buf.parts.length != sum) { fragments.remove(key,buf); return null; }
        byte[] merged = buf.put(seq, frame.payload);
        if (merged != null) fragments.remove(key);
        return merged;
    }

    private static int parseInt(String s, int fallback) {
        if (s == null || s.isBlank()) return fallback;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private void startHeartbeat(Connection conn, int pingIntervalSec) {
        ScheduledFuture<?> old = conn.heartbeat.getAndSet(null);
        if (old != null) old.cancel(false);
        ScheduledFuture<?> next = scheduler.scheduleAtFixedRate(() -> {
            WebSocket ws = conn.socket.get();
            if (ws == null || !conn.alive.get()) return;
            try {
                byte[] ping = FeishuPbFrame.ping(conn.seq.incrementAndGet(), conn.serviceId).encode();
                synchronized (conn) { ws.sendBinary(ByteBuffer.wrap(ping), true).orTimeout(8, TimeUnit.SECONDS).join(); }
            } catch (Exception e) {
                scheduleReconnect(conn, "飞书长连接心跳失败，准备重连");
            }
        }, pingIntervalSec, pingIntervalSec, TimeUnit.SECONDS);
        conn.heartbeat.set(next);
        if (!conn.alive.get() && conn.heartbeat.compareAndSet(next, null)) next.cancel(true);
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
        fragments.clear();
        scheduler.shutdownNow();
    }

    private static final class FragmentBuffer {
        final long createdMs = System.currentTimeMillis();
        final byte[][] parts;
        int count;

        FragmentBuffer(int sum) { this.parts = new byte[sum][]; }

        synchronized byte[] put(int seq, byte[] data) {
            int bytes = data.length;
            for (int i = 0; i < parts.length; i++) if (i != seq && parts[i] != null) bytes += parts[i].length;
            if (bytes > 2 * 1024 * 1024) return null;
            if (parts[seq] == null) count++;
            parts[seq] = data;
            if (count < parts.length) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] p : parts) out.writeBytes(p);
            return out.toByteArray();
        }
    }

    static final class Connection {
        final GatewayAccount account;
        final AtomicBoolean alive = new AtomicBoolean(true);
        final AtomicReference<WebSocket> socket = new AtomicReference<>();
        final AtomicReference<ScheduledFuture<?>> heartbeat = new AtomicReference<>();
        final AtomicLong seq = new AtomicLong(1);
        volatile int serviceId;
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
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        Listener(Connection conn) { this.conn = conn; }

        @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            if (buffer.size() + chunk.length > 2 * 1024 * 1024) {
                buffer.reset();
                scheduleReconnect(conn, "飞书长连接帧过大，重置连接");
                return CompletableFuture.completedFuture(null);
            }
            buffer.writeBytes(chunk);
            if (last) {
                byte[] frame = buffer.toByteArray();
                buffer.reset();
                scheduler.execute(() -> {
                    try {
                        byte[] ack = handleFrame(conn.account, frame);
                        if (ack != null && conn.alive.get()) {
                            synchronized (conn) { webSocket.sendBinary(ByteBuffer.wrap(ack), true).orTimeout(8, TimeUnit.SECONDS).join(); }
                        }
                    } catch (Exception e) {
                        log.debug("飞书长连接处理帧异常：{}", e.getMessage());
                    }
                });
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            scheduleReconnect(conn, "飞书长连接已关闭，准备重连");
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            scheduleReconnect(conn, "飞书长连接异常，准备重连");
        }
    }
}
