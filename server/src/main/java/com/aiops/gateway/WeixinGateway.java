package com.aiops.gateway;

import com.aiops.common.BizException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/** 个人微信 iLink。扫码确认前凭据只在腾讯与服务端之间传递。 */
@Component
public class WeixinGateway implements GatewaySender {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GatewayOwnership ownership;

    private static final String BASE = "https://ilinkai.weixin.qq.com";
    private static final Map<String, String> META = Map.of("channel_version", "3.0.0/OpsMind", "bot_agent", "OpsMind/1");
    private static final long QR_LIFETIME = Duration.ofMinutes(8).toMillis();
    interface Transport { JsonNode call(HttpRequest request) throws IOException, InterruptedException; }
    public record Qr(String ticket, String qrUrl, String status) {}
    private static final class Binding {
        final GatewayAccount expected;
        final String ticket = UUID.randomUUID().toString();
        final long deadline = System.currentTimeMillis() + QR_LIFETIME;
        final AtomicBoolean polling = new AtomicBoolean();
        String remote = "", image = "", status = "wait", pollBase = BASE;
        Binding(GatewayAccount expected) { this.expected = expected; }
        Qr view() { return new Qr(ticket, image, status); }
    }
    private record Pause(long generation, long until) {}
    private final GatewayService service;
    private final ObjectMapper json;
    private final Transport transport;
    private final Map<Long, Binding> bindings = new ConcurrentHashMap<>();
    private final Map<String, Pause> pauses = new ConcurrentHashMap<>();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    @Autowired
    public WeixinGateway(GatewayService service, ObjectMapper json) {
        this(service, json, http(json));
    }
    WeixinGateway(GatewayService service, ObjectMapper json, Transport transport) {
        this.service = service;
        this.json = json;
        this.transport = transport;
    }
    private static Transport http(ObjectMapper json) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();
        return req -> {
            var response = client.send(req, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 2L * 1024 * 1024));
            if (response.statusCode()==429) throw new BizException(429,"微信已限制请求频率，请稍后重试");
            if (response.statusCode()==400 || response.statusCode()==401 || response.statusCode()==403 || response.statusCode()==404)
                throw new BizException(502,"微信平台拒绝请求（HTTP " + response.statusCode() + "）");
            if (response.statusCode() / 100 != 2) throw new IOException("微信接口 HTTP " + response.statusCode());
            return json.readTree(response.body());
        };
    }

    @Override public String provider() { return "weixin"; }

    public Qr start(Long owner) {
        Binding binding = new Binding(service.account(owner,provider()));
        synchronized (bindings) {
            bindings.entrySet().removeIf(e -> e.getValue().deadline <= System.currentTimeMillis());
            bindings.put(owner, binding);
        }
        try {
            var result = request(BASE, "get_bot_qrcode?bot_type=3", "", Map.of("local_token_list", List.of()));
            checkResult(result);
            synchronized (bindings) {
                require(owner, binding.ticket);
                binding.remote = required(result, "qrcode", 4096);
                binding.image = required(result, "qrcode_img_content", 8192);
                return binding.view();
            }
        } catch (RuntimeException e) {
            bindings.remove(owner, binding);
            throw e;
        }
    }

    public Qr pollBinding(Long owner, String ticket, String pin) {
        Binding b;
        synchronized (bindings) {
            b = require(owner, ticket);
            if (Set.of("confirmed","already_bound","expired").contains(b.status)) return b.view();
            if (pin != null && (!"need_pin".equals(b.status) || !pin.matches("[0-9]{1,16}"))) throw new BizException(400, "请输入手机显示的数字验证码");
            if (pin == null && "need_pin".equals(b.status)) return b.view();
            if (!b.polling.compareAndSet(false, true)) throw new BizException(409, "正在读取扫码状态");
        }
        try {
            String query = "get_qrcode_status?qrcode=" + URLEncoder.encode(b.remote, StandardCharsets.UTF_8);
            if (pin != null) query += "&verify_code=" + pin;
            var result = request(b.pollBase, query, "", null);
            checkResult(result);
            String phase = result.path("status").asText("");
            synchronized (bindings) {
                require(owner, ticket);
                if ("confirmed".equals(phase)) {
                    String bot = required(result, "ilink_bot_id", 200);
                    String sender = required(result, "ilink_user_id", 200);
                    String token = required(result, "bot_token", 4096);
                    String base = result.path("baseurl").asText("").strip();
                    service.bindWechat(b.expected, bot, token, sender, apiBase(base.isEmpty() ? b.pollBase : base));
                    b.status = "confirmed";
                } else if (phase.contains("need_verifycode")) b.status = "need_pin";
                else b.status = switch (phase) {
                    case "wait" -> "wait";
                    case "scaned" -> "scanned";
                    case "expired", "verify_code_blocked" -> "expired";
                    case "binded_redirect" -> "already_bound";
                    case "scaned_but_redirect" -> {
                        String host = result.path("redirect_host").asText("").strip();
                        if (!host.isEmpty()) b.pollBase = apiBase("https://" + host);
                        yield "scanned";
                    }
                    default -> throw new BizException(502, "未识别的微信扫码状态");
                };
                return b.view();
            }
        } catch (PollTimeout timeout) {
            synchronized (bindings) { return require(owner, ticket).view(); }
        } finally { b.polling.set(false); }
    }
    private Binding require(Long owner, String ticket) {
        Binding b = bindings.get(owner);
        if (b == null || !b.ticket.equals(ticket)) throw new BizException(404, "未找到当前账号的绑定请求");
        if (b.deadline <= System.currentTimeMillis()) {
            bindings.remove(owner, b);
            throw new BizException(410, "二维码已过期，请重新获取");
        }
        return b;
    }
    static boolean officialBase(String s) {
        try {
            URI u = URI.create(s);
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null
                && u.getHost().toLowerCase(java.util.Locale.ROOT).endsWith(".weixin.qq.com")
                && (u.getPort() == -1 || u.getPort() == 443) && u.getRawUserInfo() == null && u.getRawQuery() == null
                && u.getRawFragment() == null && (u.getRawPath().isEmpty() || "/".equals(u.getRawPath()));
        } catch (IllegalArgumentException e) { return false; }
    }
    private static String apiBase(String value) {
        if (value == null || value.isBlank()) return BASE;
        if (!officialBase(value)) throw new BizException(502, "微信返回了不支持的服务地址");
        return "https://" + URI.create(value).getHost().toLowerCase(java.util.Locale.ROOT);
    }
    private static String required(JsonNode node, String field, int limit) {
        String value = node.path(field).asText("");
        if (value.isBlank() || value.length() > limit || value.chars().anyMatch(Character::isISOControl))
            throw new BizException(502, "微信返回的绑定数据不完整");
        return value;
    }
    private static final class PollTimeout extends BizException {
        PollTimeout() { super(504,"微信读取超时"); }
    }

    private JsonNode exchange(String base, String path, String token, Map<String, ?> body) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(apiBase(base) + "/ilink/bot/" + path))
            .timeout(Duration.ofSeconds(38)).header("iLink-App-Id", "bot").header("iLink-App-ClientVersion", "196608");
        if (body == null) req.GET();
        else {
            String random = Long.toString(Integer.toUnsignedLong(ThreadLocalRandom.current().nextInt()));
            req.header("Content-Type","application/json").header("AuthorizationType","ilink_bot_token")
                .header("X-WECHAT-UIN", Base64.getEncoder().encodeToString(random.getBytes(StandardCharsets.US_ASCII)));
            if (!token.isEmpty()) req.header("Authorization", "Bearer " + token);
            req.POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        }
        return transport.call(req.build());
    }

    private JsonNode request(String base, String path, String token, Map<String, ?> body) {
        try {
            JsonNode result = exchange(base,path,token,body);
            if (result == null || !result.isObject()) throw new BizException(502,"微信响应格式无效");
            return result;
        } catch (HttpTimeoutException e) {
            throw new PollTimeout();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503,"微信请求已中止");
        } catch (IOException | tools.jackson.core.JacksonException e) {
            throw new BizException(502,"无法读取微信接口响应，请稍后重试");
        }
    }
    private static void checkResult(JsonNode result) {
        if (result.path("ret").asInt(0) != 0 || result.path("errcode").asInt(0) != 0)
            throw new BizException(502,"微信接口未接受本次请求");
    }

    @Scheduled(initialDelay=8000,fixedDelay=2000)
    public void collect() {
        if (ownership != null && !ownership.owns()) {
            return;
        }
        var enabled = service.enabled(provider());
        for (var a : enabled) {
            if (a.secret() == null || a.secret().isBlank() || a.allowedSender() == null || a.allowedSender().isBlank()) continue;
            Pause pause = pauses.get(a.id());
            if (pause != null && pause.until() > System.currentTimeMillis() && pause.generation() == a.generation()) continue;
            if (!active.add(a.id())) continue;
            workers.submit(() -> {
                try { collectOne(a); }
                catch (PollTimeout ignored) { /* 空闲长轮询自然结束 */ }
                catch (RuntimeException e) {
                    if (stillBound(a)) {
                        pause(a,15_000);
                        service.status(a.id(),"微信读取失败，稍后重试");
                    }
                } finally { active.remove(a.id()); }
            });
        }
        pauses.entrySet().removeIf(e -> e.getValue().until() <= System.currentTimeMillis()
            || enabled.stream().noneMatch(a -> a.id().equals(e.getKey())));
    }
    private void pause(GatewayAccount a, long ms) {
        pauses.put(a.id(), new Pause(a.generation(), System.currentTimeMillis()+ms));
    }
    private boolean stillBound(GatewayAccount a) {
        try {
            var current = service.byId(a.id(),provider());
            return current.enabled() && current.generation() == a.generation() && Objects.equals(current.ownerId(),a.ownerId())
                && Objects.equals(current.secret(),a.secret()) && Objects.equals(current.allowedSender(),a.allowedSender())
                && Objects.equals(current.appId(),a.appId());
        } catch (BizException e) {
            if (e.getCode() == 404) return false;
            throw e;
        }
    }
    void collectOne(GatewayAccount a) {
        var result = request(a.verification(), "getupdates", a.secret(), Map.of("get_updates_buf", Objects.toString(a.cursor(),""), "base_info",META));
        if (!stillBound(a)) return;
        if (result.path("ret").asInt(0) == -14 || result.path("errcode").asInt(0) == -14) {
            pause(a, Duration.ofHours(1).toMillis());
            service.status(a.id(),"微信登录已过期，请重新绑定");
            return;
        }
        checkResult(result);
        for (var msg : result.path("msgs")) {
            String sender = msg.path("from_user_id").asText("");
            if (msg.path("message_type").asInt() != 1 || msg.path("message_state").asInt(2) == 1 ||
                !msg.path("group_id").asText("").isEmpty() || !sender.equals(a.allowedSender())) continue;
            var items = msg.path("item_list");
            if (!items.isArray() || items.isEmpty()) continue;
            String id = msg.path("message_id").asText("");
            if (id.isBlank() || "0".equals(id)) id = msg.path("client_id").asText("");
            String seq = msg.path("seq").asText("");
            if (id.isBlank() && !seq.isBlank()) id = "seq-" + seq;
            String context = msg.path("context_token").asText("");
            if (id.isBlank() || context.isBlank()) continue;
            var texts = new java.util.ArrayList<String>();
            var attachments = json.createArrayNode();
            for (JsonNode item : items) {
                int type = item.path("type").asInt();
                if (type == 1) {
                    String text = item.path("text_item").path("text").asText("");
                    if (!text.isBlank()) texts.add(text);
                } else if (type == 2 || type == 3) {
                    JsonNode payload = item.path(type == 2 ? "image_item" : "voice_item");
                    if (!payload.isObject()) continue;
                    JsonNode media = payload.path("media");
                    var file = attachments.addObject().put("kind", type == 2 ? "weixin_image" : "weixin_audio");
                    String transcript = type == 3 ? payload.path("text").asText("").strip() : "";
                    if (!transcript.isEmpty()) {
                        file.put("transcript", transcript);
                    } else {
                        String url = media.path("full_url").asText("");
                        String param = media.path("encrypt_query_param").asText("");
                        if (url.isBlank() && !param.isBlank())
                            url = "https://novac2c.cdn.weixin.qq.com/c2c/download?encrypted_query_param="
                                + URLEncoder.encode(param, StandardCharsets.UTF_8);
                        if (url.isBlank()) url = payload.path("url").asText("");
                        if (url.isBlank()) url = media.path("url").asText("");
                        file.put("url", url);
                        file.put("imageKey", type == 2 ? payload.path("aeskey").asText("") : "");
                        file.put("mediaKey", media.path("aes_key").asText(""));
                    }
                }
            }
            String text = String.join("\n", texts);
            if (attachments.isEmpty()) {
                if (!text.isBlank()) service.receive(a,id,sender,sender,text,context);
            } else {
                var data = json.createObjectNode().put("kind", "weixin_media");
                data.set("items", attachments);
                service.receive(a,id,sender,sender,text,context,json.writeValueAsString(data));
            }
        }
        String cursor = result.path("get_updates_buf").asText("");
        if (!cursor.isEmpty() && !cursor.equals(a.cursor())) service.cursor(a,cursor);
    }
    @Override public void send(GatewayAccount a,String inboundId,String sender,String thread,String context,String text) {
        if (!a.enabled() || !provider().equals(a.provider()) || sender == null || !sender.equals(a.allowedSender()) || !sender.equals(thread)
                || context == null || context.isBlank() || !service.mayDeliver(a,sender)) throw new BizException(403,"微信绑定或回复上下文已失效");
        String delivery = UUID.nameUUIDFromBytes((a.id() + "/" + inboundId).getBytes(StandardCharsets.UTF_8)).toString();
        checkResult(request(a.verification(),"sendmessage",a.secret(),textMessage(sender,delivery,context,text)));
    }
    private static Map<String,?> textMessage(String to, String delivery, String context, String text) {
        var msg = Map.of("from_user_id","","to_user_id",to,"client_id",delivery,"message_type",2,"message_state",2,
            "context_token",context,"item_list",List.of(Map.of("type",1,"text_item",Map.of("text",text))));
        return Map.of("msg",msg,"base_info",META);
    }
    void sendAlert(GatewayAccount a,String recipient,String delivery,String context,String text,BooleanSupplier permitted) throws Exception {
        if (!permitted.getAsBoolean() || !service.mayDeliver(a,recipient)) throw new BizException(403,"告警提醒授权已变化");
        JsonNode result = exchange(a.verification(),"sendmessage",a.secret(),textMessage(recipient,delivery,context,BotReplyHttp.clipped(text,1800)));
        if (result == null || !result.isObject()) throw new IOException("微信回执不完整");
        if (result.path("ret").asInt(0)!=0 || result.path("errcode").asInt(0)!=0)
            throw new BizException(502,"微信未接受提醒，请核对绑定并在微信中重新发送一条文字消息");
        if (!result.path("ret").isIntegralNumber() && !result.path("errcode").isIntegralNumber()) throw new IOException("微信未确认提醒已送达");
    }
    @PreDestroy public void stop() { workers.shutdownNow(); bindings.clear(); pauses.clear(); }
}
