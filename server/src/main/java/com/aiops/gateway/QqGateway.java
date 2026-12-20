package com.aiops.gateway;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.EdECPrivateKeySpec;
import java.security.spec.NamedParameterSpec;
import java.util.Map;

@Component
public class QqGateway implements GatewaySender {
    private static final URI TOKEN = URI.create("https://bots.qq.com/app/getAppAccessToken");
    private final BotReplyHttp http;
    private final GatewayService service;
    public QqGateway(BotReplyHttp http, GatewayService service) { this.http = http; this.service = service; }
    @Override public String provider() { return "qq"; }

    // QQ 使用机器人密钥重复填满 32 字节作为 Ed25519 种子，签名是确定性的。
    static byte[] signature(String secret, String timestamp, byte[] data) throws Exception {
        byte[] source = secret.getBytes(StandardCharsets.UTF_8);
        if (source.length == 0) throw new IllegalArgumentException();
        byte[] seed = new byte[32];
        for (int i = 0; i < seed.length; i++) seed[i] = source[i % source.length];
        var privateKey = KeyFactory.getInstance("Ed25519").generatePrivate(new EdECPrivateKeySpec(NamedParameterSpec.ED25519,seed));
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey);
        signer.update(timestamp.getBytes(StandardCharsets.UTF_8));
        signer.update(data);
        return signer.sign();
    }

    @Override public void send(GatewayAccount a, String inboundId, String sender, String thread, String replyContext, String text) throws Exception {
        if (!a.enabled() || !provider().equals(a.provider()) || !BotReplyHttp.permits(a,sender) || !sender.equals(thread)
            || !sender.matches("[A-Za-z0-9_-]{1,190}") || inboundId == null || inboundId.isBlank() || inboundId.length() > 255)
            throw new IllegalArgumentException("回复目标不可用");
        String token = http.token(a,TOKEN,Map.of("appId",a.appId(),"clientSecret",a.secret()),"access_token","expires_in");
        if (!service.mayDeliver(a,sender)) throw new IllegalStateException("渠道授权已变化");
        JsonNode result = http.post(URI.create("https://api.sgroup.qq.com/v2/users/" + sender + "/messages"),
            Map.of("Authorization","QQBot " + token),Map.of("content",BotReplyHttp.clipped(text,1024),
                "msg_type",0,"msg_id",inboundId,"msg_seq",1));
        if (result.path("code").asInt(0) != 0 || result.path("id").asText("").isBlank())
            throw new IOException("QQ 未确认回复成功");
    }

    /** 利用 QQ 被动回复窗口发送补充进度或审批提示（使用独立 msg_seq 避免与主回复冲突）。 */
    void sendSupplementary(GatewayAccount a, String inboundId, String sender, String thread, String text, int msgSeq) throws Exception {
        if (!a.enabled() || !provider().equals(a.provider()) || !BotReplyHttp.permits(a,sender) || !sender.equals(thread)
            || !sender.matches("[A-Za-z0-9_-]{1,190}") || inboundId == null || inboundId.isBlank() || inboundId.length() > 255)
            return;
        String token = http.token(a,TOKEN,Map.of("appId",a.appId(),"clientSecret",a.secret()),"access_token","expires_in");
        if (!service.mayDeliver(a,sender)) return;
        http.post(URI.create("https://api.sgroup.qq.com/v2/users/" + sender + "/messages"),
            Map.of("Authorization","QQBot " + token),Map.of("content",BotReplyHttp.clipped(text,1024),
                "msg_type",0,"msg_id",inboundId,"msg_seq",Math.max(2,msgSeq)));
    }

    String accessToken(GatewayAccount a) throws Exception {
        return http.token(a,TOKEN,Map.of("appId",a.appId(),"clientSecret",a.secret()),"access_token","expires_in");
    }
}
