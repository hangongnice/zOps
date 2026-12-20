package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.security.SecurityService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GatewayAlertPushTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GatewayService service = mock(GatewayService.class);
    private final GatewayRepos.Messages messages = mock(GatewayRepos.Messages.class);
    private final SecurityService crypto = mock(SecurityService.class);
    private final WeixinGateway wx = mock(WeixinGateway.class);
    private final GatewayAccount fs = account("feishu","ou_a\nou_b"), weixin = account("weixin","wx-user");
    private GatewayAccount account(String provider,String peers) {
        return new GatewayAccount("channel",7L,provider,"app","test-secret","","",peers,true,"",3);
    }
    private GatewayAlertPush dispatcher(BotReplyHttp http) {
        return new GatewayAlertPush(new FeishuGateway(http,json,service),wx,service,messages,crypto);
    }
    @Test void feishuCreatesPrivateMessageWithDistinctStableEventAndPeerIds() throws Exception {
        var http = mock(BotReplyHttp.class);
        var d = dispatcher(http);
        when(service.mayDeliver(eq(fs),anyString())).thenReturn(true);
        when(http.token(eq(fs),any(),any(),anyString(),anyString())).thenReturn("tenant-test");
        when(http.post(any(),any(),any())).thenReturn(json.readTree("{\"code\":0,\"data\":{\"message_id\":\"om_receipt\"}}"));
        for (String recipient:List.of("ou_a","ou_a","ou_b")) d.send(fs,recipient,"test-event","告警正文",() -> true);
        var bodies = ArgumentCaptor.forClass(Object.class);
        verify(http,times(3)).post(eq(URI.create("https://open.feishu.cn/open-apis/im/v1/messages?receive_id_type=open_id")),
            eq(Map.of("Authorization","Bearer tenant-test")),bodies.capture());
        var rows=bodies.getAllValues().stream().<tools.jackson.databind.JsonNode>map(json::valueToTree).toList();
        assertEquals("ou_a",rows.getFirst().path("receive_id").asText());
        assertEquals("告警正文",json.readTree(rows.getFirst().path("content").asText()).path("text").asText());
        assertEquals(rows.getFirst().path("uuid"),rows.get(1).path("uuid"));
        assertNotEquals(rows.getFirst().path("uuid"),rows.getLast().path("uuid"));
        assertFalse(rows.getFirst().has("msg_id"));
        verifyNoInteractions(messages,crypto,wx);
    }
    @Test void revokeDuringFeishuTokenAcquisitionPreventsTheExternalSend() throws Exception {
        var http=mock(BotReplyHttp.class);
        var d=dispatcher(http);
        var allow=new AtomicBoolean(true);
        when(service.mayDeliver(fs,"ou_a")).thenReturn(true);
        when(http.token(any(),any(),any(),anyString(),anyString())).thenAnswer(call -> {allow.set(false); return "token";});
        assertThrows(BizException.class,()->d.send(fs,"ou_a","alert-id","正文",allow::get));
        verify(http,never()).post(any(),any(),any());
        assertThrows(BizException.class,()->d.send(fs,"ou_unknown","alert-id","正文",()->true));
    }
    @Test void onlyUsesIncomingContextFromTheSameWeixinPeerAndBindingGeneration() throws Exception {
        var d=dispatcher(mock(BotReplyHttp.class));
        when(service.mayDeliver(weixin,"wx-user")).thenReturn(true);
        var row=new GatewayMessage();
        row.sender="WX-USER"; row.thread="wx-user"; row.replyContext="sealed";
        when(messages.findFirstByChannelIdAndGenerationAndSenderAndThreadAndCreatedGreaterThanOrderByIdDesc(
            eq("channel"),eq(3L),eq("wx-user"),eq("wx-user"),anyLong())).thenReturn(Optional.empty(), Optional.of(row));
        assertTrue(d.unavailableReason(weixin,"wx-user").contains("发送一条文字消息"));
        assertEquals(428,assertThrows(BizException.class,()->d.send(weixin,"wx-user","ev","告警",()->true)).getCode());
        verifyNoInteractions(wx,crypto);
        row.sender="wx-user";
        when(crypto.decrypt("sealed")).thenReturn("real-inbound-token");
        d.send(weixin,"wx-user","ev","告警",()->true);
        verify(wx).sendAlert(eq(weixin),eq("wx-user"),anyString(),eq("real-inbound-token"),eq("告警"),any());
    }
    @Test void qqDoesNotMasqueradeAnAlertAsReply() {
        var http=mock(BotReplyHttp.class);
        var d=dispatcher(http);
        assertFalse(d.supported("qq"));
        assertTrue(d.unavailableReason(account("qq","peer"),"peer").contains("停止"));
        assertThrows(BizException.class,()->d.send(account("qq","peer"),"peer","ev","告警",()->true));
        verifyNoInteractions(service,wx,http,messages,crypto);
    }
    @Test void distinguishesPlatformRejectionFromAnAmbiguousReceipt() throws Exception {
        var http=mock(BotReplyHttp.class); var d=dispatcher(http);
        when(service.mayDeliver(fs,"ou_a")).thenReturn(true);
        when(http.token(any(),any(),any(),anyString(),anyString())).thenReturn("token");
        when(http.post(any(),any(),any())).thenReturn(json.readTree("{\"code\":230013}"),json.readTree("{\"code\":99991400}"),json.readTree("{\"code\":0}"));
        assertThrows(BizException.class,()->d.send(fs,"ou_a","ev","告警",()->true));
        assertEquals(429,assertThrows(BizException.class,()->d.send(fs,"ou_a","ev","告警",()->true)).getCode());
        assertThrows(IOException.class,()->d.send(fs,"ou_a","ev","告警",()->true));
    }
}
