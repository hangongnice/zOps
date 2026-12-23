package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.llm.*;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:gateway_tests;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.jpa.hibernate.ddl-auto=create-drop"})
@ActiveProfiles("test")
class GatewayIntegrationTest {
    @Autowired GatewayService service;
    @Autowired GatewayRepos.Channels channels;
    @Autowired GatewayRepos.Messages messages;
    @Autowired UserRepositories.UserRepo users;
    @Autowired IdentityPolicy identity;
    @Autowired SecurityService crypto;
    @Autowired TransactionTemplate tx;
    @MockitoBean GatewayWorker scheduledWorker;
    @MockitoBean WeixinGateway inboundPolling;
    private SysUser account() {
        SysUser u=new SysUser(); u.setUsername("im-"+UUID.randomUUID().toString().substring(0,8));
        u.setPassword("unused"); u.setRole(SysUser.ROLE_USER); u.setStatus(1); return users.save(u);
    }
    private GatewayAccount connect(Long owner,String app) {
        service.save(owner,"qq",new GatewayService.Settings(app,"sample-secret","","","peer-a,peer-b",true));
        return service.account(owner,"qq");
    }
    @Autowired GatewayThreadService threadService;
    @Autowired GatewayAlertPush push;

    @Test void weixinSubscriptionKeepsRunningSessionAndReplyContext() {
        var owner = account();
        var id = owner.getId();
        var initial = service.account(id, "weixin");
        String peer = "fixture-peer";
        String node = "https://ilinkai-qa.weixin.qq.com";
        service.bindWechat(initial, "qa-" + id, "fixture-token", peer, node);
        var channel = service.account(id, "weixin");
        assertEquals(node, channel.verification());
        service.receive(channel, "m1", peer, peer, "hello", "fixture-context");
        var runs = mock(com.aiops.agent.AgentRunService.class);
        var router = new GatewayCommandRouter(null, threadService, runs, null, null, null);
        var bridge = new GatewayAgentBridge(router, threadService, runs, null, null);
        var message = new GatewayMessage();
        message.sender = peer;
        message.thread = peer;
        when(runs.isRunning(88L)).thenReturn(true);
        when(runs.pendingApproval(88L)).thenReturn(null);
        when(runs.runGatewayTurn(any())).thenAnswer(call -> {
            com.aiops.agent.AgentRunService.GatewayTurnRequest req = call.getArgument(0);
            req.onSessionStarted().accept(88L);
            service.save(id, "weixin", new GatewayService.Settings("", "", "", "", "", true, "polling", "inspection"));
            var current = service.account(id, "weixin");
            assertEquals(channel.generation(), current.generation());
            assertEquals("inspection", current.notifyEvents());
            assertEquals("", push.unavailableReason(current, peer));
            assertTrue(bridge.handle(current, owner, message, "/status", "", List.of()).contains("正在执行排查"));
            assertTrue(bridge.handle(current, owner, message, "/cancel", "", List.of()).contains("已发送中止"));
            verify(runs).cancel(88L);
            return new com.aiops.agent.AgentRunService.GatewayTurnResult(88L, "", true, List.of());
        });
        assertTrue(bridge.handle(channel, owner, message, "hello", "fixture-context", List.of()).contains("已中止"));
        service.save(id, "weixin", new GatewayService.Settings("", "", "", "", "", true, "polling", ""));
        assertFalse(service.account(id, "weixin").subscribes("alert"));
        service.save(id, "weixin", new GatewayService.Settings("", "", "", "", "", false, "polling", ""));
        assertFalse(service.mayDeliver(channel, peer));
        assertNotEquals(channel.generation(), service.account(id, "weixin").generation());
    }

    @Test void authorizationAndCredentialRotationInvalidateOldIngress() {
        Long a=account().getId(), b=account().getId();
        var cfg=connect(a,"test-"+UUID.randomUUID());
        assertEquals("",service.list(b).stream().filter(s -> s.provider().equals("qq")).findFirst().orElseThrow().id());
        assertNotEquals(cfg.id(),connect(b,cfg.appId()).id());
        assertFalse(service.list(a).toString().contains(cfg.secret()));
        assertNotEquals(cfg.secret(),channels.findById(cfg.id()).orElseThrow().secret);
        service.receive(cfg,"ev","not-allowed","chat","hidden",null);
        assertEquals(0,messages.countByChannelIdAndCreatedGreaterThan(cfg.id(),0));
        service.save(a,"qq",new GatewayService.Settings(cfg.appId(),"new-secret","","","peer-a",true));
        service.receive(cfg,"old","peer-a","chat","stale",null);
        assertEquals(0,messages.countByChannelIdAndCreatedGreaterThan(cfg.id(),0));
        service.remove(a,"qq");
        assertThrows(BizException.class,() -> service.byId(cfg.id(),"qq"));
    }
    @Test @SuppressWarnings("unchecked")
    void duplicateDeliveryUsesOneAccountModelAndSeparatesPrivateHistory() throws Exception {
        var owner=account(); var cfg=connect(owner.getId(),"test-"+UUID.randomUUID());
        var model=mock(LlmClient.class); var sender=mock(GatewaySender.class);
        when(sender.provider()).thenReturn("qq");
        ObjectProvider<GatewaySender> senders=mock(ObjectProvider.class);
        when(senders.stream()).thenAnswer(invocation -> Stream.of(sender));
        List<List<String>> prompts=new ArrayList<>();
        when(model.chat(anyList())).thenAnswer(call -> {
            assertEquals(owner.getId(),LlmUserContext.get());
            List<LlmClient.ChatMessage> prompt=call.getArgument(0);
            prompts.add(prompt.stream().map(LlmClient.ChatMessage::getContent).toList()); return "本地模型回复";
        });
        var worker=new GatewayWorker(channels,messages,service,crypto,users,identity,model,tx,senders);
        try {
            String[] peers={"peer-a","peer-b","peer-a"};
            String[] questions={"甲的独立消息","乙的独立消息","甲的追问"};
            for (int n=0;n<3;n++) {
                String ev="m"+n, peer=peers[n];
                service.receive(cfg,ev,peer,peer,questions[n],"ctx");
                service.receive(cfg,ev,peer,peer,questions[n],"ctx");
                var m=messages.findAll().stream().filter(r -> r.channelId.equals(cfg.id())&&r.inboundId.equals(ev)).findFirst().orElseThrow();
                assertNotEquals(questions[n],m.text); worker.process(m.id); worker.process(m.id);
                assertEquals("DONE",messages.findById(m.id).orElseThrow().state);
                verify(sender).send(any(),eq(ev),eq(peer),eq(peer),eq("ctx"),eq("本地模型回复"));
            }
            assertEquals(3,prompts.size()); assertFalse(prompts.get(1).contains(questions[0]));
            assertTrue(prompts.get(2).contains(questions[0])); assertFalse(prompts.get(2).contains(questions[1]));
            assertNull(LlmUserContext.get());
        } finally { worker.stop(); service.remove(owner.getId(),"qq"); }
    }
    @Test void onlyExactSignedCallbackRoutesSkipWebsiteLogin() {
        String id=UUID.randomUUID().toString();
        assertTrue(GatewayCallbackPath.matches("POST","/api/gateway-events/qq/"+id));
        assertFalse(GatewayCallbackPath.matches("GET","/api/gateway-events/qq/"+id));
        assertFalse(GatewayCallbackPath.matches("POST","/api/message-gateway/qq"));
        assertFalse(GatewayCallbackPath.matches("POST","/api/gateway-events/qq/"+id+"/settings"));
    }
    @Test void websocketModeRelaxesFeishuWebhookSecretsAndUrgentCommandBypassesGeneratingLock() {
        var owner = account();
        String app = "cli_" + UUID.randomUUID().toString().substring(0, 8);
        try {
            // Webhook 模式仍强制校验 Verification Token 与 Encrypt Key
            assertThrows(BizException.class, () -> service.save(owner.getId(), "feishu",
                new GatewayService.Settings(app, "sec", "", "", "ou_alice", true, "webhook", "alert")));
            // WebSocket 长连接模式无需 Webhook 校验令牌与加密密钥，同时持久化通知订阅
            var saved = service.save(owner.getId(), "feishu",
                new GatewayService.Settings(app, "sec", "", "", "ou_alice", true, "websocket", "alert,inspection,approval"));
            assertEquals("websocket", saved.transportMode());
            assertEquals("alert,inspection,approval", saved.notifyEvents());

            var acc = service.account(owner.getId(), "feishu");
            service.receive(acc, "om_1", "ou_alice", "oc_1", "帮我排查主机负载", "");
            var first = messages.findAll().stream().filter(m -> m.channelId.equals(acc.id()) && m.inboundId.equals("om_1")).findFirst().orElseThrow();
            assertFalse(first.urgent);
            tx.executeWithoutResult(s -> messages.transition(first.id, "QUEUED", "GENERATING", System.currentTimeMillis()));

            // 当第一条消息处于 GENERATING（例如挂起等待审批）时，普通消息排队等待，但 /yes 加急命令立即出队，不会死锁
            service.receive(acc, "om_2", "ou_alice", "oc_1", "普通后续消息", "");
            service.receive(acc, "om_3", "ou_alice", "oc_1", "/yes A7K2", "");
            var urgentMsg = messages.findAll().stream().filter(m -> m.channelId.equals(acc.id()) && m.inboundId.equals("om_3")).findFirst().orElseThrow();
            assertTrue(urgentMsg.urgent);

            var readyIds = messages.urgent(org.springframework.data.domain.PageRequest.of(0, 10));
            assertTrue(readyIds.contains(urgentMsg.id));
            var normalMsg = messages.findAll().stream().filter(m -> m.channelId.equals(acc.id()) && m.inboundId.equals("om_2")).findFirst().orElseThrow();
            assertFalse(readyIds.contains(normalMsg.id));
        } finally {
            service.remove(owner.getId(), "feishu");
        }
    }
}
