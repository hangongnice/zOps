package com.aiops.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotWebhookControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GatewayService service = mock(GatewayService.class);
    private final BotWebhookController hooks = new BotWebhookController(service,json);
    private final GatewayAccount feishu = new GatewayAccount("one",1L,"feishu","app","demo-secret","demo-token","demo-key","ou_other\nou_user",true,"");
    private final GatewayAccount qq = new GatewayAccount("two",1L,"qq","123","demo-secret","","","other\npeer",true,"");
    private final String now = Long.toString(Instant.now().getEpochSecond());

    private MockHttpServletRequest req(byte[] bytes) {
        var req = new MockHttpServletRequest();
        req.setContent(bytes);
        return req;
    }
    private MockHttpServletRequest feishu(Object event, boolean signed) throws Exception {
        when(service.byId("one","feishu")).thenReturn(feishu);
        byte[] key = MessageDigest.getInstance("SHA-256").digest(feishu.encryptKey().getBytes(StandardCharsets.UTF_8));
        byte[] iv = new byte[16];
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new IvParameterSpec(iv));
        byte[] encrypted = aes.doFinal(json.writeValueAsBytes(event));
        byte[] payload = java.util.Arrays.copyOf(iv,16 + encrypted.length);
        System.arraycopy(encrypted,0,payload,16,encrypted.length);
        byte[] raw = json.writeValueAsBytes(Map.of("encrypt",Base64.getEncoder().encodeToString(payload)));
        var req = req(raw);
        if (signed) {
            req.addHeader("X-Lark-Request-Timestamp",now);
            req.addHeader("X-Lark-Request-Nonce","nonce");
            req.addHeader("X-Lark-Signature",HexFormat.of().formatHex(FeishuGateway.signature(now,"nonce",feishu.encryptKey(),raw)));
        }
        return req;
    }
    private Map<String,Object> event(String token,String app,String chatType,String senderType,String sender) {
        return Map.of("schema","2.0","header",Map.of("event_type","im.message.receive_v1","token",token,"app_id",app),
            "event",Map.of("sender",Map.of("sender_id",Map.of("open_id",sender),"sender_type",senderType),
              "message",Map.of("chat_id","oc_chat","message_id","om_original","message_type","text","chat_type",chatType,"content","{\"text\":\"检查概况\"}")));
    }
    private MockHttpServletRequest qq(Object event, String timestamp, boolean signed) throws Exception {
        when(service.byId("two","qq")).thenReturn(qq);
        byte[] raw = json.writeValueAsBytes(event);
        var req = req(raw);
        req.addHeader("X-Bot-Appid",qq.appId());
        if (signed) {
            req.addHeader("X-Signature-Timestamp",timestamp);
            req.addHeader("X-Signature-Ed25519",HexFormat.of().formatHex(QqGateway.signature(qq.secret(),timestamp,raw)));
        }
        return req;
    }
    @Test void feishuEncryptedChallengeAndOnePrivateText() throws Exception {
        var challenge = hooks.feishu("one",feishu(Map.of("type","url_verification","token","demo-token","challenge","test"),false));
        assertEquals(Map.of("challenge","test"),challenge.getBody());
        assertTrue(hooks.feishu("one",feishu(event("demo-token","app","p2p","user","ou_user"),true)).getStatusCode().is2xxSuccessful());
        for (var other : List.of(event("demo-token","app","group","user","ou_user"),event("demo-token","app","p2p","app","ou_user"),
            event("demo-token","app","p2p","user","ou_another"))) {
            assertTrue(hooks.feishu("one",feishu(other,true)).getStatusCode().is2xxSuccessful());
        }
        verify(service).receive(feishu,"om_original","ou_user","oc_chat","检查概况","");
        verify(service,times(1)).receive(any(),anyString(),anyString(),anyString(),anyString(),anyString());
    }
    @Test void feishuRejectsUnsignedMessagesWrongSecretsWrongAppAndTampering() throws Exception {
        var msg = event("demo-token","app","p2p","user","ou_user");
        var tampered = feishu(msg,true);
        byte[] original = tampered.getContentAsByteArray();
        tampered.setContent(java.util.Arrays.copyOf(original,original.length - 2));
        for (var invalid : List.of(tampered,feishu(msg,false),feishu(event("wrong","app","p2p","user","ou_user"),true),
            feishu(event("demo-token","different","p2p","user","ou_user"),true),
            feishu(Map.of("type","url_verification","challenge","x","token","wrong"),false),req(new byte[65537]))) {
            assertEquals(403,hooks.feishu("one",invalid).getStatusCode().value());
        }
        verify(service,never()).receive(any(),anyString(),anyString(),anyString(),anyString(),anyString());
    }
    @Test void qqMatchesOfficialChallengeVectorAndAcceptsPlatformHandshake() throws Exception {
        // 腾讯 webhook 文档随账号样例给出的互操作向量。
        assertEquals("87befc99c42c651b3aac0278e71ada338433ae26fcb24307bdc5ad38c1adc2d01bcfcadc0842edac85e85205028a1132afe09280305f13aa6909ffc2d652c706",
            HexFormat.of().formatHex(QqGateway.signature("DG5g3B4j9X2KOErG","1725442341","Arq0D5A61EgUu4OxUvOp".getBytes(StandardCharsets.UTF_8))));
        var response = hooks.qq("two",qq(Map.of("op",13,"d",Map.of("plain_token","sample","event_ts",now)),now,false));
        assertTrue(response.getStatusCode().is2xxSuccessful());
        assertEquals("sample",((Map<?,?>)response.getBody()).get("plain_token"));
        var invalid = qq(Map.of("op",13,"d",Map.of("plain_token","{\"op\":0}","event_ts",now)),now,false);
        assertEquals(403,hooks.qq("two",invalid).getStatusCode().value());
    }
    @Test void disabledOrUnknownChannelNeverReceivesAnEvent() throws Exception {
        var request = feishu(event("demo-token","app","p2p","user","ou_user"),true);
        when(service.byId("one","feishu")).thenReturn(new GatewayAccount("one",1L,"feishu","app","demo-secret","demo-token","demo-key","ou_user",false,""));
        assertEquals(403,hooks.feishu("one",request).getStatusCode().value());
        when(service.byId("missing","qq")).thenThrow(new com.aiops.common.BizException(404,"渠道不可用"));
        assertEquals(403,hooks.qq("missing",req(new byte[]{1})).getStatusCode().value());
        verify(service,never()).receive(any(),anyString(),anyString(),anyString(),anyString(),anyString());
    }
    @Test void qqOnlyAllowsSignedFreshPrivateUserText() throws Exception {
        var data = Map.of("id","msg_1","author",Map.of("user_openid","peer"),"content","hello");
        var event = Map.of("op",0,"d",data,"t","C2C_MESSAGE_CREATE");
        assertEquals(Map.of("op",12,"d",0),hooks.qq("two",qq(event,now,true)).getBody());
        assertEquals(Map.of("op",11,"d",2L),hooks.qq("two",qq(Map.of("op",1,"d",2),now,true)).getBody());
        hooks.qq("two",qq(Map.of("op",0,"d",data,"t","GROUP_AT_MESSAGE_CREATE"),now,true));
        hooks.qq("two",qq(Map.of("op",0,"d",Map.of("author",Map.of("user_openid","peer","bot",true)),"t","C2C_MESSAGE_CREATE"),now,true));
        var badApp = qq(event,now,true);
        badApp.removeHeader("X-Bot-Appid"); badApp.addHeader("X-Bot-Appid","wrong");
        var changed = qq(event,now,true);
        changed.setContent(json.writeValueAsBytes(Map.of("op",0)));
        for (var invalid : List.of(changed,badApp,qq(event,now,false),qq(event,"1000000000",true))) {
            assertEquals(403,hooks.qq("two",invalid).getStatusCode().value());
        }
        verify(service).receive(qq,"msg_1","peer","peer","hello","");
        verify(service,times(1)).receive(any(),anyString(),anyString(),anyString(),anyString(),anyString());
    }
    @Test void repliesAreBoundToOriginalMessageAndAccessTokenCachedUntilCredentialChanges() throws Exception {
        List<URI> calls = new ArrayList<>();
        List<Map<String,String>> headers = new ArrayList<>();
        List<JsonNode> bodies = new ArrayList<>();
        BotReplyHttp http = new BotReplyHttp(json) {
            @Override JsonNode post(URI uri, Map<String,String> h, Object fields) {
                calls.add(uri); headers.add(h); bodies.add(json.valueToTree(fields));
                if (uri.toString().contains("/auth/")) return json.valueToTree(Map.of("tenant_access_token","fs","expire",7200,"code",0));
                if (uri.getHost().equals("bots.qq.com")) return json.valueToTree(Map.of("access_token","qq","expires_in","7200"));
                return json.valueToTree(Map.of("code",0,"id","reply"));
            }
        };
        when(service.mayDeliver(any(),anyString())).thenReturn(true);
        var fs = new FeishuGateway(http,json,service); var bot = new QqGateway(http,service);
        fs.send(feishu,"om_1","ou_user","oc_thread","","hi");
        fs.send(feishu,"om_2","ou_user","oc_thread","","again");
        bot.send(qq,"origin","peer","peer","","hello");
        assertEquals(5,calls.size());
        assertEquals("https://open.feishu.cn/open-apis/im/v1/messages/om_1/reply",calls.get(1).toString());
        assertEquals("Bearer fs",headers.get(1).get("Authorization"));
        assertEquals("https://api.sgroup.qq.com/v2/users/peer/messages",calls.get(4).toString());
        assertEquals("QQBot qq",headers.get(4).get("Authorization"));
        assertEquals("origin",bodies.get(4).path("msg_id").asText());
        assertEquals(1,bodies.get(4).path("msg_seq").asInt());
        assertThrows(IllegalArgumentException.class,() -> fs.send(feishu,"om_1","ou_stranger","oc_thread","","hi"));
        assertThrows(IllegalArgumentException.class,() -> bot.send(qq,"origin","peer","somebody-else","","hi"));
        var rotated = new GatewayAccount("two",1L,"qq","123","rotated","","","peer",true,"");
        bot.send(rotated,"next","peer","peer","","hello");
        assertEquals("bots.qq.com",calls.get(5).getHost());
    }
    @Test void disablingChannelWhileAcquiringTokenStopsBothOfficialReplies() throws Exception {
        var http = mock(BotReplyHttp.class);
        when(http.token(any(),any(),any(),anyString(),anyString())).thenAnswer(invocation -> {
            when(service.mayDeliver(any(),anyString())).thenReturn(false);
            return "current-token";
        });
        when(service.mayDeliver(any(),anyString())).thenReturn(true);
        assertThrows(IllegalStateException.class,() -> new FeishuGateway(http,json,service).send(feishu,"om_1","ou_user","oc_thread","","hi"));
        assertThrows(IllegalStateException.class,() -> new QqGateway(http,service).send(qq,"msg","peer","peer","","hi"));
        verify(http,never()).post(any(),any(),any());
    }
}
