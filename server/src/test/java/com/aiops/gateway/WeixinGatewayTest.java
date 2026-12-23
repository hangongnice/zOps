package com.aiops.gateway;

import com.aiops.common.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WeixinGatewayTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GatewayService service = mock(GatewayService.class);
    private final List<HttpRequest> requests = new ArrayList<>();
    private final ArrayDeque<JsonNode> results = new ArrayDeque<>();
    private final WeixinGateway gateway = new WeixinGateway(service,json,req -> {
        requests.add(req); return results.removeFirst();
    });
    private final GatewayAccount a = new GatewayAccount("chan",1L,"weixin","botA","test-bot-token",null,null,"wx-user",true,"cursor1");
    @AfterEach void close() { gateway.stop(); }
    private void respond(String raw) { results.add(json.readTree(raw)); }
    private WeixinGateway.Qr begin() {
        when(service.account(1L,"weixin")).thenReturn(a);
        respond("{\"qrcode\":\"private nonce\",\"qrcode_img_content\":\"https://fixture.invalid/qr\"}");
        return gateway.start(1L);
    }
    private JsonNode body(HttpRequest request) {
        var buffer = new ByteArrayOutputStream();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            public void onSubscribe(Flow.Subscription sub) { sub.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer next) { byte[] bytes=new byte[next.remaining()]; next.get(bytes); buffer.writeBytes(bytes); }
            public void onError(Throwable t) { throw new AssertionError(t); }
            public void onComplete() { }
        });
        return json.readTree(buffer.toString(StandardCharsets.UTF_8));
    }
    @Test void selfBindingOwnsItsTicketAndExchangesMobilePinOnlyAfterRequested() {
        var qr=begin();
        assertEquals("wait",qr.status()); assertFalse(qr.ticket().contains("nonce"));
        assertTrue(requests.getFirst().uri().toString().endsWith("/get_bot_qrcode?bot_type=3"));
        assertTrue(requests.getFirst().headers().firstValue("Authorization").isEmpty());
        assertTrue(body(requests.getFirst()).path("local_token_list").isArray());
        assertThrows(BizException.class, () -> gateway.pollBinding(2L,qr.ticket(),null));
        assertThrows(BizException.class, () -> gateway.pollBinding(1L,qr.ticket(),"123"));
        respond("{\"status\":\"confirmed_but_need_verifycode\"}");
        assertEquals("need_pin",gateway.pollBinding(1L,qr.ticket(),null).status());
        assertFalse(requests.getLast().uri().toString().contains("verify_code"));
        respond("{\"status\":\"scaned\"}");
        assertEquals("scanned",gateway.pollBinding(1L,qr.ticket(),"123456").status());
        assertTrue(requests.getLast().uri().toString().endsWith("verify_code=123456"));
        respond("{\"status\":\"confirmed\",\"bot_token\":\"token1\",\"ilink_bot_id\":\"account\",\"ilink_user_id\":\"owner\",\"baseurl\":\"https://ilinkai.weixin.qq.com/\"}");
        var confirmed=gateway.pollBinding(1L,qr.ticket(),null);
        assertEquals("confirmed",confirmed.status());assertFalse(json.writeValueAsString(confirmed).contains("token1"));
        assertFalse(requests.getLast().uri().toString().contains("123456"));
        verify(service).bindWechat(a,"account","token1","owner","https://ilinkai.weixin.qq.com");
        assertEquals("confirmed",gateway.pollBinding(1L,qr.ticket(),null).status());
        verify(service).account(1L,"weixin"); verifyNoMoreInteractions(service);
    }
    @Test void expiredOrReplacedTicketsCannotBindAnAccountAndUntrustedRedirectsAreRejected() {
        var first=begin();var next=begin();
        assertThrows(BizException.class,() -> gateway.pollBinding(1L,first.ticket(),null));
        respond("{\"status\":\"scaned_but_redirect\",\"redirect_host\":\"ilinkai.weixin.qq.com.untrusted.invalid\"}");
        assertThrows(BizException.class,() -> gateway.pollBinding(1L,next.ticket(),null));
        respond("{\"status\":\"expired\"}");
        assertEquals("expired",gateway.pollBinding(1L,next.ticket(),null).status());
        assertEquals("expired",gateway.pollBinding(1L,next.ticket(),null).status());
        for (var url:List.of("https://ilinkai.weixin.qq.com@other.invalid","https://ilinkai.weixin.qq.com:444",
                "http://ilinkai.weixin.qq.com","https://ilinkai.weixin.qq.com/test","https://ilinkai.weixin.qq.com/?x")) assertFalse(WeixinGateway.officialBase(url));
        verify(service,times(2)).account(1L,"weixin"); verifyNoMoreInteractions(service);
    }
    @Test void followsOnlyTrustedQrNodesAndUsesConfirmedEndpointForAllRequests() throws Exception {
        var qr = begin();
        respond(json.writeValueAsString(Map.of("status","scaned_but_redirect","redirect_host","ilinkai-qa.weixin.qq.com")));
        assertEquals("scanned", gateway.pollBinding(1L,qr.ticket(),null).status());
        String api = "https://ilinkai-node.weixin.qq.com";
        respond(json.writeValueAsString(Map.of("status","confirmed","baseurl",api+"/",
            "bot_token","fixture","ilink_bot_id","bot","ilink_user_id","peer")));
        assertEquals("confirmed",gateway.pollBinding(1L,qr.ticket(),null).status());
        assertEquals("ilinkai-qa.weixin.qq.com", requests.getLast().uri().getHost());
        assertTrue(requests.getLast().headers().firstValue("Authorization").isEmpty());
        verify(service).bindWechat(a,"bot","fixture","peer",api);

        var node = new GatewayAccount("ch",1L,"weixin","bot","fixture",api,"","peer",true,"");
        when(service.byId(node.id(),"weixin")).thenReturn(node);
        when(service.mayDeliver(node,"peer")).thenReturn(true);
        requests.clear();
        respond("{}"); gateway.collectOne(node);
        respond("{}"); gateway.send(node,"msg","peer","peer","ctx","text");
        respond("{\"ret\":0}"); gateway.sendAlert(node,"peer","msg2","ctx","text",()->true);
        assertEquals(3, requests.size());
        for (var r : requests) assertEquals("ilinkai-node.weixin.qq.com",r.uri().getHost());
        assertFalse(WeixinGateway.officialBase("https://weixin.qq.com.example.invalid"));
        assertFalse(WeixinGateway.officialBase("https://notweixin.qq.com"));
    }

    @Test void handlesWechatCdnImagesVoiceTranscriptsAndEncryptedSilk() throws Exception {
        when(service.byId(a.id(),"weixin")).thenReturn(a);
        var inbound = json.createObjectNode().put("ret",0).put("get_updates_buf","next");
        var batch = inbound.putArray("msgs");
        var key = new byte[16];
        var hex = java.util.HexFormat.of().formatHex(key);
        String encoded = java.util.Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.US_ASCII));
        var messages = List.of(
            List.of(Map.of("type",1,"text_item",Map.of("text","看看截图")),
                Map.of("type",2,"image_item",Map.of("aeskey",hex,"media",Map.of(
                    "full_url","https://cdn.weixin.qq.com/pic", "aes_key","ignored", "encrypt_query_param","ignored")))),
            List.of(Map.of("type",3,"voice_item",Map.of("text","查看告警"))),
            List.of(Map.of("type",3,"voice_item",Map.of("media",Map.of("encrypt_query_param","a+b/=","aes_key",encoded)))));
        for (int i=0; i<messages.size(); i++)
            batch.addObject().put("from_user_id","wx-user").put("message_id",i+1).put("message_type",1)
                .put("context_token","ctx").set("item_list",json.valueToTree(messages.get(i)));
        results.add(inbound);
        gateway.collectOne(a);
        var data = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(service,times(3)).receive(eq(a),anyString(),eq("wx-user"),eq("wx-user"),anyString(),eq("ctx"),data.capture());
        verify(service).cursor(a,"next");

        var llm = mock(com.aiops.llm.LlmConfigService.class);
        var owner = new com.aiops.user.SysUser(); owner.setId(1L);
        byte[] png = java.util.HexFormat.of().parseHex("89504e470d0a1a0a0000000d");
        // 一帧由 SILK 编码器生成的 16 kHz、20 ms 静音，带微信文件前缀。
        byte[] silk = java.util.HexFormat.of().parseHex("02232153494c4b5f56330b00a72e806e20e520f2e775eb");
        var urls = new ArrayList<String>();
        var media = new GatewayMediaService(llm,json,(uri,headers,limit)->{
            urls.add(uri.toString());
            assertTrue(headers.isEmpty());
            var cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key,"AES"));
            return cipher.doFinal(uri.getPath().equals("/pic") ? png : silk);
        });
        var refs = data.getAllValues();
        var img = media.prepare(a,owner,"1","看看截图",refs.get(0));
        assertEquals("看看截图",img.text());
        assertEquals(List.of("data:image/png;base64,"+java.util.Base64.getEncoder().encodeToString(png)),img.images());
        assertEquals("查看告警",media.prepare(a,owner,"2","",refs.get(1)).text());
        verifyNoInteractions(llm);
        assertNotNull(media.prepare(a,owner,"2","",refs.get(1).replace("查看告警","/yes A123")).immediateReply());
        when(llm.isSpeechEnabled(1L)).thenReturn(true);
        when(llm.transcribeAudioForUser(eq(1L),any(),anyString())).thenReturn("本机负载");
        assertEquals("本机负载",media.prepare(a,owner,"3","",refs.get(2)).text());
        var wave=org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(llm).transcribeAudioForUser(eq(1L),wave.capture(),eq("weixin-voice.wav"));
        assertEquals("RIFF",new String(wave.getValue(),0,4,StandardCharsets.US_ASCII));
        assertEquals(44+320*2,wave.getValue().length);
        assertEquals(List.of("https://cdn.weixin.qq.com/pic",
            "https://novac2c.cdn.weixin.qq.com/c2c/download?encrypted_query_param=a%2Bb%2F%3D"),urls);
        assertNotNull(media.prepare(a,owner,"4","",refs.get(0).replace("cdn.weixin.qq.com","cdn.example.invalid")).immediateReply());
        assertEquals(2,urls.size());
        assertThrows(java.io.IOException.class,()->org.jitsi.impl.neomedia.codec.audio.silk.WeixinSilk.toWave(
            java.util.Arrays.copyOf(silk,silk.length-1)));
    }

    @Test void receivesOnlyFinishedDirectTextFromBoundSenderAndAdvancesAfterReceipt() {
        when(service.byId(a.id(),"weixin")).thenReturn(a);
        var original = Map.of("message_id",81,"message_type",1,"message_state",2,"from_user_id","wx-user","context_token","ctx",
            "item_list",List.of(Map.of("type",1,"text_item",Map.of("text","你好"))));
        var valid = json.valueToTree(original);
        var group = json.createObjectNode(); group.setAll((tools.jackson.databind.node.ObjectNode)valid); group.put("group_id","grp");
        var foreign = group.deepCopy(); foreign.remove("group_id"); foreign.put("from_user_id","foreign");
        var echo = foreign.deepCopy(); echo.put("from_user_id","wx-user"); echo.put("message_type",2);
        var media = echo.deepCopy(); media.put("message_type",1); media.putArray("item_list").addObject().put("type",2);
        results.add(json.valueToTree(Map.of("ret",0,"get_updates_buf","cursor2","msgs",List.of(group,foreign,echo,media,valid))));
        gateway.collectOne(a);
        verify(service,times(1)).receive(a,"81","wx-user","wx-user","你好","ctx");
        verify(service).cursor(a,"cursor2");
        assertEquals("Bearer test-bot-token",requests.getFirst().headers().firstValue("Authorization").orElseThrow());
        assertEquals("cursor1",body(requests.getFirst()).path("get_updates_buf").asText());
    }
    @Test void disabledOrExpiredSessionsDoNotAdvanceOrAcceptMessages() {
        respond("{\"ret\":0,\"get_updates_buf\":\"new\"}");
        when(service.byId(a.id(),"weixin")).thenThrow(new BizException(404,"渠道不可用")).thenReturn(a);
        gateway.collectOne(a);
        verify(service,never()).cursor(any(),anyString());
        when(service.enabled("weixin")).thenReturn(List.of(a));
        respond("{\"ret\":-14}");gateway.collectOne(a);
        verify(service).status("chan","微信登录已过期，请重新绑定");
        gateway.collect();
        assertEquals(2,requests.size());
    }
    @Test void replyRequiresBoundPeerAndContextAndReusesStableClientId() {
        when(service.mayDeliver(a,"wx-user")).thenReturn(true);
        assertThrows(BizException.class,() -> gateway.send(a,"81","stranger","stranger","ctx","hi"));
        assertThrows(BizException.class,() -> gateway.send(a,"81","wx-user","wx-user","","hi"));
        respond("{\"ret\":0}");respond("{\"ret\":0}");
        gateway.send(a,"81","wx-user","wx-user","ctx","回复");gateway.send(a,"81","wx-user","wx-user","ctx","回复");
        var msg=body(requests.getFirst()).path("msg");
        assertEquals("ctx",msg.path("context_token").asText()); assertEquals("wx-user",msg.path("to_user_id").asText());
        assertEquals(msg.path("client_id"),body(requests.getLast()).path("msg").path("client_id"));
        assertEquals("回复",msg.path("item_list").get(0).path("text_item").path("text").asText());
        when(service.mayDeliver(a,"wx-user")).thenReturn(false);
        assertThrows(BizException.class,() -> gateway.send(a,"81","wx-user","wx-user","ctx","hi"));
        assertEquals(2,requests.size());
    }
    @Test void delayedLongPollFromAnEarlierGenerationDoesNotChargeOrAdvance() {
        var newer=new GatewayAccount(a.id(),a.ownerId(),a.provider(),a.appId(),a.secret(),a.verification(),
            a.encryptKey(),a.allowedSender(),true,a.cursor(),a.generation()+1);
        when(service.byId(a.id(),"weixin")).thenReturn(newer);
        respond("{\"ret\":0,\"get_updates_buf\":\"older\",\"msgs\":[{\"from_user_id\":\"wx-user\",\"message_type\":1,\"message_id\":3,\"context_token\":\"ctx\",\"item_list\":[{\"type\":1,\"text_item\":{\"text\":\"hi\"}}]}]}");
        gateway.collectOne(a);
        verify(service,never()).receive(any(),anyString(),anyString(),anyString(),anyString(),anyString());
        verify(service,never()).cursor(any(),anyString());
    }
    @Test void proactiveAlertIncludesOriginalPeerContextAndChecksFinalRouteAuthorization() throws Exception {
        when(service.mayDeliver(a,"wx-user")).thenReturn(true);
        assertThrows(BizException.class,()->gateway.sendAlert(a,"wx-user","stable-event-id","valid-context","告警",()->false));
        assertTrue(requests.isEmpty());
        respond("{\"ret\":0}"); gateway.sendAlert(a,"wx-user","stable-event-id","valid-context","告警",()->true);
        var msg=body(requests.getFirst()).path("msg");
        assertTrue(requests.getFirst().uri().toString().endsWith("/ilink/bot/sendmessage"));
        assertEquals("wx-user",msg.path("to_user_id").asText());
        assertEquals("stable-event-id",msg.path("client_id").asText());
        assertEquals("valid-context",msg.path("context_token").asText());
        assertEquals("告警",msg.path("item_list").get(0).path("text_item").path("text").asText());
        respond("{\"ret\":-2}");
        assertThrows(BizException.class,()->gateway.sendAlert(a,"wx-user","another-event-id","expired","告警",()->true));
        respond("{}");
        assertThrows(java.io.IOException.class,()->gateway.sendAlert(a,"wx-user","unknown-event-id","ctx","告警",()->true));
    }
}
