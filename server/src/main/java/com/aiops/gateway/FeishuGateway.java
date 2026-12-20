package com.aiops.gateway;

import com.aiops.common.BizException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

@Component
public class FeishuGateway implements GatewaySender {
    private static final URI TOKEN = URI.create("https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal");
    private final BotReplyHttp http;
    private final ObjectMapper json;
    private final GatewayService service;
    public FeishuGateway(BotReplyHttp http, ObjectMapper json, GatewayService service) { this.http = http; this.json = json; this.service = service; }
    @Override public String provider() { return "feishu"; }

    static byte[] signature(String timestamp, String nonce, String key, byte[] raw) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update((timestamp + nonce + key).getBytes(StandardCharsets.UTF_8));
        return sha.digest(raw);
    }

    static byte[] decrypt(String encrypted, String key) throws Exception {
        byte[] payload = Base64.getDecoder().decode(encrypted);
        if (payload.length < 32 || payload.length % 16 != 0) throw new IllegalArgumentException();
        byte[] secret = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(secret,"AES"),new IvParameterSpec(payload,0,16));
        return aes.doFinal(payload,16,payload.length - 16);
    }

    @Override public void send(GatewayAccount a, String inboundId, String sender, String thread, String replyContext, String text) throws Exception {
        if (!a.enabled() || !provider().equals(a.provider()) || !BotReplyHttp.permits(a,sender)
            || !sender.matches("ou_[A-Za-z0-9_-]{1,180}") || !inboundId.matches("om_[A-Za-z0-9_-]{1,180}")
            || !thread.matches("oc_[A-Za-z0-9_-]{1,180}")) throw new IllegalArgumentException("回复目标不可用");
        String token = http.token(a,TOKEN,Map.of("app_id",a.appId(),"app_secret",a.secret()),"tenant_access_token","expire");
        if (!service.mayDeliver(a,sender)) throw new IllegalStateException("渠道授权已变化");
        String uuid = UUID.nameUUIDFromBytes((a.id() + ":" + inboundId).getBytes(StandardCharsets.UTF_8)).toString();
        JsonNode result = http.post(URI.create("https://open.feishu.cn/open-apis/im/v1/messages/" + inboundId + "/reply"),
            Map.of("Authorization","Bearer " + token),Map.of("msg_type","text","uuid",uuid,
                "content",json.writeValueAsString(Map.of("text",BotReplyHttp.clipped(text,4000)))));
        if (result.path("code").asInt(-1) != 0) throw new IOException("飞书未确认回复成功");
    }

    void sendAlert(GatewayAccount a, String recipient, String delivery, String text, BooleanSupplier permitted) throws Exception {
        String token = pushToken(a);
        if (!permitted.getAsBoolean() || !service.mayDeliver(a,recipient)) throw new BizException(403,"告警提醒授权已变化");
        JsonNode res = http.post(URI.create("https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=open_id"),
            Map.of("Authorization","Bearer " + token), Map.of("receive_id",recipient,"msg_type","text","uuid",delivery,
                "content",json.writeValueAsString(Map.of("text",BotReplyHttp.clipped(text,4000)))));
        requireReceipt(res);
    }

    private String pushToken(GatewayAccount a) {
        try {
            return http.token(a,TOKEN,Map.of("app_id",a.appId(),"app_secret",a.secret()),"tenant_access_token","expire");
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503,"取得飞书凭证时已中止，提醒尚未发送");
        } catch (Exception e) {
            throw new BizException(503,"暂时无法取得飞书应用凭证，提醒尚未发送");
        }
    }

    private static void requireReceipt(JsonNode res) throws IOException {
        if (res == null || !res.path("code").isIntegralNumber()) throw new IOException("飞书回执不完整");
        int code = res.path("code").asInt();
        if (code == 230020 || code == 99991400) throw new BizException(429,"飞书限制消息发送频率，请稍后重试");
        if (code != 0) throw new BizException(502,"飞书拒绝提醒，请检查消息发送权限与用户可见范围");
        if (res.path("data").path("message_id").asText("").isBlank()) throw new IOException("飞书未返回消息编号");
    }

    /** 发送飞书交互式审批卡片（带同意/拒绝回调按钮，同时保留文本斜杠命令兜底）。 */
    void sendApprovalCard(GatewayAccount a, String recipient, String delivery, String title, String detail,
                          String code, BooleanSupplier permitted) throws Exception {
        String token = pushToken(a);
        if (!permitted.getAsBoolean() || !service.mayDeliver(a,recipient)) throw new BizException(403,"审批推送授权已变化");
        String uuid = UUID.nameUUIDFromBytes(("card:" + a.id() + ":" + delivery).getBytes(StandardCharsets.UTF_8)).toString();
        Map<String, Object> card = buildApprovalCard(title, detail, code);
        JsonNode res = http.post(URI.create("https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=open_id"),
            Map.of("Authorization","Bearer " + token),
            Map.of("receive_id",recipient,"msg_type","interactive","uuid",uuid,"content",json.writeValueAsString(card)));
        requireReceipt(res);
    }

    static Map<String, Object> buildApprovalCard(String title, String detail, String code) {
        return Map.of(
            "config", Map.of("wide_screen_mode", true),
            "header", Map.of(
                "template", "orange",
                "title", Map.of("tag", "plain_text", "content", title)
            ),
            "elements", java.util.List.of(
                Map.of("tag", "div", "text", Map.of("tag", "lark_md", "content", detail)),
                Map.of("tag", "action", "actions", java.util.List.of(
                    Map.of("tag", "button", "type", "primary",
                        "text", Map.of("tag", "plain_text", "content", "同意执行"),
                        "value", Map.of("action", "approve", "code", code)),
                    Map.of("tag", "button", "type", "danger",
                        "text", Map.of("tag", "plain_text", "content", "拒绝"),
                        "value", Map.of("action", "reject", "code", code))
                )),
                Map.of("tag", "note", "elements", java.util.List.of(
                    Map.of("tag", "plain_text", "content", "也可直接回复 /yes " + code + " 或 /no " + code)
                ))
            )
        );
    }

    static Map<String, Object> buildResolvedCard(String title, String resultText, boolean approved) {
        return Map.of(
            "config", Map.of("wide_screen_mode", true),
            "header", Map.of(
                "template", approved ? "green" : "grey",
                "title", Map.of("tag", "plain_text", "content", title)
            ),
            "elements", java.util.List.of(
                Map.of("tag", "div", "text", Map.of("tag", "lark_md", "content", resultText))
            )
        );
    }

    String tenantToken(GatewayAccount a) throws Exception {
        return http.token(a,TOKEN,Map.of("app_id",a.appId(),"app_secret",a.secret()),"tenant_access_token","expire");
    }
}
