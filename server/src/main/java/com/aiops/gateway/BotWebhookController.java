package com.aiops.gateway;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

@RestController
@RequestMapping("/api/gateway-events")
public class BotWebhookController {
    private final java.util.concurrent.ConcurrentMap<String,Long> seenCards = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int BODY_LIMIT = 65536;
    private static final Map<String,Object> QQ_OK = Map.of("op",12,"d",0);
    private final GatewayService service;
    private final ObjectMapper mapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GatewayApprovalBridge approvalBridge;

    public BotWebhookController(GatewayService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setApprovalBridge(GatewayApprovalBridge approvalBridge) {
        this.approvalBridge = approvalBridge;
    }

    @PostMapping("/feishu/{channelId}")
    public ResponseEntity<?> feishu(@PathVariable String channelId, HttpServletRequest request) {
        GatewayAccount account;
        String inbound, sender, thread, text;
        try {
            account = service.byId(channelId,"feishu");
            require(account.enabled() && !account.encryptKey().isBlank() && !account.verification().isBlank());
            byte[] raw = read(request);
            String sign = request.getHeader("X-Lark-Signature");
            if (sign != null) {
                String time = fresh(request.getHeader("X-Lark-Request-Timestamp"));
                String nonce = request.getHeader("X-Lark-Request-Nonce");
                require(nonce != null && !nonce.isBlank() && nonce.length() <= 200);
                require(matches(sign,FeishuGateway.signature(time,nonce,account.encryptKey(),raw)));
            }
            String encrypted = mapper.readTree(raw).path("encrypt").asText("");
            JsonNode envelope = mapper.readTree(FeishuGateway.decrypt(encrypted,account.encryptKey()));
            if ("url_verification".equals(envelope.path("type").asText(""))) {
                // 飞书 URL 校验可能没有签名头，仅在加密且 token 一致时回显 challenge。
                require(equal(account.verification(),envelope.path("token").asText("")));
                if (envelope.has("app_id")) require(account.appId().equals(envelope.path("app_id").asText("")));
                String challenge = envelope.path("challenge").asText("");
                require(!challenge.isEmpty() && challenge.length() <= 256);
                return ResponseEntity.ok(Map.of("challenge",challenge));
            }
            JsonNode header = envelope.path("header");
            require(sign != null && "2.0".equals(envelope.path("schema").asText(""))
                && account.appId().equals(header.path("app_id").asText(""))
                && equal(account.verification(),header.path("token").asText("")));
            String eventType = header.path("event_type").asText("");
            if ("card.action.trigger".equals(eventType)) {
                long now = System.currentTimeMillis();
                seenCards.entrySet().removeIf(e -> e.getValue() <= now);
                String requestKey = channelId + ":" + account.generation() + ":" + request.getHeader("X-Lark-Request-Nonce");
                require(seenCards.size() < 4096);
                if (seenCards.putIfAbsent(requestKey, now + 600_000) != null) return ResponseEntity.ok(Map.of());
                return ResponseEntity.ok(handleFeishuCardAction(account, envelope.path("event")));
            }
            if (!"im.message.receive_v1".equals(eventType)) return ResponseEntity.ok(Map.of());
            JsonNode event = envelope.path("event"), author = event.path("sender"), message = event.path("message");
            String msgType = message.path("message_type").asText("");
            if (!"user".equals(author.path("sender_type").asText("")) || !"p2p".equals(message.path("chat_type").asText("")))
                return ResponseEntity.ok(Map.of());
            sender = author.path("sender_id").path("open_id").asText("");
            if (!BotReplyHttp.permits(account,sender)) return ResponseEntity.ok(Map.of());
            thread = message.path("chat_id").asText("");
            inbound = message.path("message_id").asText("");
            require(inbound.matches("om_[A-Za-z0-9_-]{1,180}") && sender.matches("ou_[A-Za-z0-9_-]{1,180}")
                && thread.matches("oc_[A-Za-z0-9_-]{1,180}"));
            JsonNode content = mapper.readTree(message.path("content").asText(""));
            if ("text".equals(msgType)) {
                text = content.path("text").asText("");
            } else if ("image".equals(msgType)) {
                String imageKey = content.path("image_key").asText("");
                if (imageKey.isBlank()) return ResponseEntity.ok(Map.of());
                String mediaJson = mapper.writeValueAsString(Map.of("kind", "feishu_image", "imageKey", imageKey));
                service.receive(account, inbound, sender, thread, "请分析这张截图/图片中的报错或状态信息。", "", mediaJson);
                return ResponseEntity.ok(Map.of());
            } else if ("audio".equals(msgType)) {
                String fileKey = content.path("file_key").asText("");
                if (fileKey.isBlank()) return ResponseEntity.ok(Map.of());
                String mediaJson = mapper.writeValueAsString(Map.of("kind", "feishu_audio", "fileKey", fileKey));
                service.receive(account, inbound, sender, thread, "[语音消息]", "", mediaJson);
                return ResponseEntity.ok(Map.of());
            } else {
                return ResponseEntity.ok(Map.of());
            }
        } catch (Exception invalid) { return rejected(); }
        if (!text.isBlank() && text.length() <= 6000) service.receive(account,inbound,sender,thread,text,"");
        return ResponseEntity.ok(Map.of());
    }

    Map<String, Object> handleFeishuCardAction(GatewayAccount account, JsonNode event) {
        if (approvalBridge == null) {
            return Map.of("toast", Map.of("type", "warning", "content", "审批服务暂不可用"));
        }
        String sender = event.path("operator").path("open_id").asText("");
        JsonNode value = event.path("action").path("value");
        String action = value.path("action").asText("");
        String code = value.path("code").asText("");
        var res = approvalBridge.resolveFromFeishuCard(account, sender, action, code);
        String toastType = res.ok() ? "success" : "error";
        if (!res.ok()) {
            return Map.of("toast", Map.of("type", toastType, "content", res.message()));
        }
        boolean approved = "approve".equalsIgnoreCase(action);
        return Map.of(
            "toast", Map.of("type", "success", "content", res.message()),
            "card", Map.of("type", "raw", "data",
                FeishuGateway.buildResolvedCard("审批已处理 #" + code, res.message(), approved))
        );
    }

    @PostMapping("/qq/{channelId}")
    public ResponseEntity<?> qq(@PathVariable String channelId, HttpServletRequest request) {
        GatewayAccount account;
        String inbound, sender, text;
        try {
            account = service.byId(channelId,"qq");
            require(account.enabled() && !account.secret().isBlank() && account.appId().equals(request.getHeader("X-Bot-Appid")));
            byte[] raw = read(request);
            JsonNode envelope = mapper.readTree(raw);
            int op = envelope.path("op").asInt(-1);
            JsonNode data = envelope.path("d");
            String sign = request.getHeader("X-Signature-Ed25519");
            if (op != 13 || sign != null) {
                String time = fresh(request.getHeader("X-Signature-Timestamp"));
                require(matches(sign,QqGateway.signature(account.secret(),time,raw)));
            }
            if (op == 13) {
                String time = fresh(data.path("event_ts").asText(""));
                String challenge = data.path("plain_token").asText("");
                // 验证串不能是事件 JSON；此入口只为平台的随机短串签名。
                require(challenge.matches("[a-zA-Z0-9_-]{1,128}"));
                String proof = HexFormat.of().formatHex(QqGateway.signature(account.secret(),time,challenge.getBytes(StandardCharsets.UTF_8)));
                return ResponseEntity.ok(Map.of("plain_token",challenge,"signature",proof));
            }
            if (op == 1) {
                long sequence = data.asLong(-1);
                require(sequence >= 0 && sequence <= 0xffffffffL);
                return ResponseEntity.ok(Map.of("op",11,"d",sequence));
            }
            if (op != 0 || !"C2C_MESSAGE_CREATE".equals(envelope.path("t").asText(""))) return ResponseEntity.ok(QQ_OK);
            JsonNode author = data.path("author");
            if (author.path("bot").asBoolean(false)) return ResponseEntity.ok(QQ_OK);
            sender = author.path("user_openid").asText("");
            if (!BotReplyHttp.permits(account,sender)) return ResponseEntity.ok(QQ_OK);
            inbound = data.path("id").asText("");
            require(sender.matches("[A-Za-z0-9_-]{1,190}") && !inbound.isBlank() && inbound.length() <= 250);
            text = data.path("content").asText("");
            JsonNode attachments = data.path("attachments");
            if (attachments != null && attachments.isArray() && !attachments.isEmpty()) {
                var mediaItems = new java.util.ArrayList<Map<String, String>>();
                for (JsonNode att : attachments) {
                    String url = att.path("url").asText("");
                    String ct = att.path("content_type").asText("").toLowerCase(java.util.Locale.ROOT);
                    if (!url.isBlank() && (ct.startsWith("image/") || ct.startsWith("audio/"))) {
                        var item = new java.util.LinkedHashMap<String, String>();
                        item.put("kind", ct.startsWith("image/") ? "qq_image" : "qq_audio");
                        item.put("url", url);
                        item.put("contentType", ct);
                        String fn = att.path("filename").asText("");
                        if (!fn.isBlank()) item.put("filename", fn);
                        mediaItems.add(item);
                        if (mediaItems.size() >= 4) break;
                    }
                }
                if (!mediaItems.isEmpty()) {
                    String mediaJson = mapper.writeValueAsString(Map.of("kind", "qq_attachments", "items", mediaItems));
                    service.receive(account, inbound, sender, sender, text, "", mediaJson);
                }
                return ResponseEntity.ok(QQ_OK);
            }
        } catch (Exception invalid) { return rejected(); }
        if (!text.isBlank() && text.length() <= 6000) service.receive(account,inbound,sender,sender,text,"");
        return ResponseEntity.ok(QQ_OK);
    }

    private static byte[] read(HttpServletRequest request) throws Exception {
        require(request.getContentLengthLong() <= BODY_LIMIT);
        byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        require(bytes.length > 0 && bytes.length <= BODY_LIMIT);
        return bytes;
    }
    private static String fresh(String value) {
        require(value != null && value.matches("[0-9]{10,11}"));
        long now = Instant.now().getEpochSecond(), seconds = Long.parseLong(value);
        require(seconds >= now - 300 && seconds <= now + 300);
        return value;
    }
    private static boolean matches(String hex, byte[] expected) {
        return hex != null && hex.length() == expected.length * 2 && MessageDigest.isEqual(HexFormat.of().parseHex(hex),expected);
    }
    private static boolean equal(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),actual.getBytes(StandardCharsets.UTF_8));
    }
    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }
    private static ResponseEntity<?> rejected() { return ResponseEntity.status(403).body(Map.of("error","callback rejected")); }
}
