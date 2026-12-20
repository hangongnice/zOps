package com.aiops.gateway;

import com.aiops.agent.AgentRunService;
import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.GetHostMetricsTool;
import com.aiops.agent.tool.ListActiveAlertsTool;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalService;
import com.aiops.team.TeamMemberRepository;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GatewayUpgradeTest {
    private final ObjectMapper json = new ObjectMapper();

    private SysUser activeUser(Long id, String name) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setStatus(1);
        u.setRole(SysUser.ROLE_USER);
        return u;
    }

    @Test
    void urgentControlCommandsAreIdentifiedForFastLane() {
        assertTrue(GatewayCommandRouter.isUrgentControl("/yes A7K2"));
        assertTrue(GatewayCommandRouter.isUrgentControl("/approve T15"));
        assertTrue(GatewayCommandRouter.isUrgentControl("/no A7K2 风险太高"));
        assertTrue(GatewayCommandRouter.isUrgentControl("/cancel"));
        assertTrue(GatewayCommandRouter.isUrgentControl("/status"));
        assertTrue(GatewayCommandRouter.isUrgentControl("/approvals"));
        assertFalse(GatewayCommandRouter.isUrgentControl("/hosts"));
        assertFalse(GatewayCommandRouter.isUrgentControl("帮我查一下 nginx 为什么挂了"));
    }

    @Test
    void commandRouterHandlesHostsUseModeResetAndCancel() {
        var hostService = mock(HostService.class);
        var threadService = mock(GatewayThreadService.class);
        var agentRun = mock(AgentRunService.class);
        var approvalBridge = mock(GatewayApprovalBridge.class);
        var alertsTool = mock(ListActiveAlertsTool.class);
        var metricsTool = mock(GetHostMetricsTool.class);

        Host h = new Host();
        h.setId(5L);
        h.setName("prod-api");
        h.setHost("10.1.0.5");
        h.setPort(22);
        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(h).stream()
            .map(row -> new com.aiops.host.HostSummaryRow(row.getId(), row.getName(), row.getHost(), row.getPort(), row.getStatus(), row.getOsDesc(), row.getLastCheckAt())).toList());
        when(hostService.find(5L)).thenReturn(Optional.of(h));

        var router = new GatewayCommandRouter(hostService, threadService, agentRun, approvalBridge, alertsTool, metricsTool);
        var account = new GatewayAccount("ch1", 1L, "weixin", "bot", "sec", "", "", "wx-1", true, "", 1, "polling", "alert");
        var owner = activeUser(1L, "alice");
        var thread = new GatewayThread();
        thread.channelId = "ch1";
        thread.generation = 1;
        thread.sender = "wx-1";
        thread.thread = "wx-1";
        thread.taskMode = "DIAGNOSE";
        thread.agentSessionId = 88L;

        assertTrue(router.tryHandle(account, owner, thread, "正常提问").isEmpty());

        String hostsOut = router.tryHandle(account, owner, thread, "/hosts").orElseThrow();
        assertTrue(hostsOut.contains("#5 prod-api"));

        String useOut = router.tryHandle(account, owner, thread, "/use prod-api").orElseThrow();
        assertTrue(useOut.contains("已绑定默认主机：#5 prod-api"));
        verify(threadService).bindHost("ch1", 1, "wx-1", "wx-1", 5L);

        String modeOut = router.tryHandle(account, owner, thread, "/mode deploy").orElseThrow();
        assertTrue(modeOut.contains("DEPLOY"));
        verify(threadService).setTaskMode("ch1", 1, "wx-1", "wx-1", TaskMode.DEPLOY);

        when(agentRun.isRunning(88L)).thenReturn(true);
        String cancelOut = router.tryHandle(account, owner, thread, "/cancel").orElseThrow();
        assertTrue(cancelOut.contains("已发送中止信号"));
        verify(agentRun).cancel(88L);

        String resetOut = router.tryHandle(account, owner, thread, "/new").orElseThrow();
        assertTrue(resetOut.contains("已重置对话上下文"));
        verify(threadService).resetSession("ch1", 1, "wx-1", "wx-1");
    }

    @Test
    void approvalBridgeEnforcesOwnershipSupportsAgentAndTeamAndFeishuCard() {
        var agentRun = mock(AgentRunService.class);
        var teamApproval = mock(TeamApprovalService.class);
        var teamMembers = mock(TeamMemberRepository.class);
        var users = mock(UserRepositories.UserRepo.class);
        var bridge = new GatewayApprovalBridge(agentRun, teamApproval, teamMembers, users);

        var owner = activeUser(1L, "alice");
        var intruder = activeUser(2L, "mallory");
        when(users.findById(1L)).thenReturn(Optional.of(owner));

        var account = new GatewayAccount("ch-fs", 1L, "feishu", "app", "sec", "", "", "ou_alice", true, "", 1, "websocket", "alert,approval");
        String code = bridge.registerAndNotify(account, "om_1", "ou_alice", "oc_1", "", 42L, "call-9",
            5L, "prod-api", "systemctl restart nginx", "写操作需确认", "重启服务");
        assertTrue(code.startsWith("A"));
        assertFalse(bridge.resolve(account,"ou_alice","another",owner,code,true,"").ok());

        // 其他账号不能越权审批
        var denied = bridge.resolve(account,"ou_alice","oc_1",intruder, code, true, "");
        assertFalse(denied.ok());
        verify(agentRun, never()).approve(anyLong(), anyString(), anyBoolean(), any());

        // 飞书卡片未授权发送人被拒绝
        var cardDenied = bridge.resolveFromFeishuCard(account, "ou_stranger", "approve", code);
        assertFalse(cardDenied.ok());

        // 合法飞书卡片确认唤醒挂起审批
        var cardOk = bridge.resolveFromFeishuCard(account, "ou_alice", "approve", code);
        assertTrue(cardOk.ok());
        verify(agentRun).approve(42L, "call-9", true, null);

        // 重复使用已消费的短码应失败
        assertFalse(bridge.resolve(account,"ou_alice","oc_1",owner, code, true, "").ok());

        // 团队审批单 T12 委托给 TeamApprovalService
        TeamApproval done = new TeamApproval();
        done.setStatus(TeamApproval.STATUS_APPROVED);
        when(teamApproval.approve(eq(12L), anyString(), eq(owner))).thenReturn(done);
        var teamRes = bridge.resolve(account,"ou_alice","oc_1",owner, "T12", true, "确认执行");
        assertTrue(teamRes.ok());
        assertTrue(teamRes.message().contains("T12"));
    }

    @Test
    void feishuPbFrameCodecAndWsGatewayReassembleAndAckEventsAndCards() throws Exception {
        // 1. Ping 帧编解码往返校验
        byte[] pingRaw = FeishuPbFrame.ping(7L, 42).encode();
        FeishuPbFrame decodedPing = FeishuPbFrame.decode(pingRaw);
        assertEquals(7L, decodedPing.seqId);
        assertEquals(42, decodedPing.service);
        assertEquals(FeishuPbFrame.METHOD_CONTROL, decodedPing.method);
        assertEquals("ping", decodedPing.header("type"));

        // 2. 分片 DATA 帧重组 + 私聊事件派发 + ACK
        var service = mock(GatewayService.class);
        var approvalBridge = mock(GatewayApprovalBridge.class);
        var webhook = new BotWebhookController(service, json);
        webhook.setApprovalBridge(approvalBridge);
        var ws = new FeishuWsGateway(service, webhook, json);
        try {
            assertTrue(FeishuWsGateway.isOfficialFeishuWs(URI.create("wss://msg-frontier.feishu.cn/ws/v2?service_id=123")));
            assertFalse(FeishuWsGateway.isOfficialFeishuWs(URI.create("wss://evil.invalid/ws")));
            assertEquals(123, FeishuWsGateway.parseServiceId(URI.create("wss://msg-frontier.feishu.cn/ws/v2?service_id=123")));

            var account = new GatewayAccount("ch-fs", 1L, "feishu", "cli_app", "sec", "", "", "ou_alice", true, "", 2, "websocket", "alert");
            byte[] fullEvent = json.writeValueAsBytes(Map.of(
                "schema", "2.0",
                "header", Map.of("event_type", "im.message.receive_v1", "app_id", "cli_app"),
                "event", Map.of(
                    "sender", Map.of("sender_type", "user", "sender_id", Map.of("open_id", "ou_alice")),
                    "message", Map.of("chat_type", "p2p", "chat_id", "oc_1", "message_id", "om_99",
                        "message_type", "text", "content", "{\"text\":\"/alerts\"}")
                )
            ));
            int mid = fullEvent.length / 2;
            byte[] part0 = java.util.Arrays.copyOfRange(fullEvent, 0, mid);
            byte[] part1 = java.util.Arrays.copyOfRange(fullEvent, mid, fullEvent.length);

            FeishuPbFrame f0 = new FeishuPbFrame(1, 100, 123, FeishuPbFrame.METHOD_DATA,
                List.of(new FeishuPbFrame.Header("type", "event"), new FeishuPbFrame.Header("message_id", "m-split"),
                    new FeishuPbFrame.Header("sum", "2"), new FeishuPbFrame.Header("seq", "0")), part0, "log1");
            FeishuPbFrame f1 = new FeishuPbFrame(2, 100, 123, FeishuPbFrame.METHOD_DATA,
                List.of(new FeishuPbFrame.Header("type", "event"), new FeishuPbFrame.Header("message_id", "m-split"),
                    new FeishuPbFrame.Header("sum", "2"), new FeishuPbFrame.Header("seq", "1")), part1, "log1");

            assertNull(ws.handleFrame(account, f0.encode()));
            byte[] ackRaw = ws.handleFrame(account, f1.encode());
            assertNotNull(ackRaw);
            FeishuPbFrame ack = FeishuPbFrame.decode(ackRaw);
            assertFalse(ack.header("biz_rt").isBlank());
            assertEquals(200, json.readTree(ack.payload).path("code").asInt());
            verify(service).receive(account, "om_99", "ou_alice", "oc_1", "/alerts", "");

            // 3. 卡片点击事件回调
            when(approvalBridge.resolveFromFeishuCard(account, "ou_alice", "approve", "A9B2"))
                .thenReturn(new GatewayApprovalBridge.Resolution(true, "已批准 #A9B2"));
            byte[] cardPayload = json.writeValueAsBytes(Map.of(
                "header", Map.of("event_type", "card.action.trigger"),
                "event", Map.of("operator", Map.of("open_id", "ou_alice"),
                    "action", Map.of("value", Map.of("action", "approve", "code", "A9B2")))
            ));
            FeishuPbFrame cardFrame = new FeishuPbFrame(3, 101, 123, FeishuPbFrame.METHOD_DATA,
                List.of(new FeishuPbFrame.Header("type", "card")), cardPayload, "");
            byte[] cardAckRaw = ws.handleFrame(account, cardFrame.encode());
            FeishuPbFrame cardAck = FeishuPbFrame.decode(cardAckRaw);
            String encodedData = json.readTree(cardAck.payload).path("data").asText();
            String decodedJson = new String(Base64.getDecoder().decode(encodedData), StandardCharsets.UTF_8);
            assertTrue(decodedJson.contains("已批准 #A9B2"));
        } finally {
            ws.stop();
        }
    }

    @Test
    void qqWsGatewayValidatesOriginDeduplicatesAndExtractsAttachments() {
        var service = mock(GatewayService.class);
        var qq = mock(QqGateway.class);
        var ws = new QqWsGateway(service, qq, json);
        try {
            assertTrue(QqWsGateway.isOfficialQqWs(URI.create("wss://api.sgroup.qq.com/websocket")));
            assertFalse(QqWsGateway.isOfficialQqWs(URI.create("http://api.sgroup.qq.com/websocket")));
            assertFalse(QqWsGateway.isOfficialQqWs(URI.create("wss://qq.com.evil.invalid/ws")));

            var account = new GatewayAccount("ch-qq", 1L, "qq", "1001", "sec", "", "", "peer-1", true, "", 1, "websocket", "alert");
            var payload = json.valueToTree(Map.of(
                "id", "msg_ws_1",
                "author", Map.of("user_openid", "peer-1"),
                "content", "看看这张截图",
                "attachments", List.of(Map.of("url", "https://multimedia.nt.qq.com/test.png", "content_type", "image/png", "filename", "err.png"))
            ));
            ws.dispatchC2cEvent(account, payload);
            ws.dispatchC2cEvent(account, payload); // 5 分钟内去重
            verify(service, times(1)).receive(eq(account), eq("msg_ws_1"), eq("peer-1"), eq("peer-1"),
                eq("看看这张截图"), eq(""), argThat(m -> m != null && m.contains("qq_image")));
        } finally {
            ws.stop();
        }
    }

    @Test
    void mediaServiceEnforcesTrustedHostsValidatesImageHeadersAndTranscribesAudio() {
        var llmConfig = mock(LlmConfigService.class);
        byte[] fakePng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
        var media = new GatewayMediaService(llmConfig, json, (uri, headers, max) -> {
            if (uri.toString().endsWith(".png")) return fakePng;
            return "audio-bytes".getBytes(StandardCharsets.UTF_8);
        });
        var owner = activeUser(1L, "alice");
        var qqAccount = new GatewayAccount("ch-qq", 1L, "qq", "1001", "sec", "", "", "peer-1", true, "", 1, "websocket", "alert");

        // SSRF 拦截
        assertNull(GatewayMediaService.parseTrustedMediaUri("qq", "https://evil.invalid/a.png"));
        assertNull(GatewayMediaService.parseTrustedMediaUri("qq", "http://multimedia.nt.qq.com/a.png"));
        assertNotNull(GatewayMediaService.parseTrustedMediaUri("qq", "https://multimedia.nt.qq.com/a.png"));

        // QQ 图片正常转 Data URL
        String imgMedia = json.writeValueAsString(Map.of("kind", "qq_attachments", "items",
            List.of(Map.of("kind", "qq_image", "url", "https://multimedia.nt.qq.com/err.png"))));
        var imgPrepared = media.prepare(qqAccount, owner, "m1", "[多媒体消息]", imgMedia);
        assertNull(imgPrepared.immediateReply());
        assertEquals(1, imgPrepared.images().size());
        assertTrue(imgPrepared.images().get(0).startsWith("data:image/png;base64,"));

        // 未开启语音输入时优雅提示
        when(llmConfig.isSpeechEnabled(1L)).thenReturn(false);
        String audioMedia = json.writeValueAsString(Map.of("kind", "weixin_audio", "url", "https://novac2c.cdn.weixin.qq.com/v1.wav"));
        var speechOff = media.prepare(qqAccount, owner, "m2", "[语音消息]", audioMedia);
        assertNotNull(speechOff.immediateReply());
        assertTrue(speechOff.immediateReply().contains("语音输入"));

        // 开启语音输入后调用 DeepSeek ASR
        when(llmConfig.isSpeechEnabled(1L)).thenReturn(true);
        when(llmConfig.transcribeAudioForUser(eq(1L), any(), anyString())).thenReturn("帮我查一下 prod-api 的负载");
        var speechOn = media.prepare(qqAccount, owner, "m3", "[语音消息]", audioMedia);
        assertNull(speechOn.immediateReply());
        assertEquals("帮我查一下 prod-api 的负载", speechOn.text());
    }


    @Test void urgentIsDispatchedWhileAllEightOrdinaryTasksWait() throws Exception {
        var messages = mock(GatewayRepos.Messages.class);
        var occupied = new java.util.concurrent.CountDownLatch(8);
        var release = new java.util.concurrent.CountDownLatch(1);
        var urgent = new java.util.concurrent.CountDownLatch(1);
        when(messages.waiting(any())).thenReturn(java.util.List.of(1L,2L,3L,4L,5L,6L,7L,8L));
        when(messages.urgent(any())).thenReturn(java.util.List.of(), java.util.List.of(9L));
        var worker = new GatewayWorker(null,messages,null,null,null,null,null,null,null) {
            @Override void process(Long id) {
                if (id == 9L) { urgent.countDown(); return; }
                occupied.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        };
        try {
            worker.poll();
            assertTrue(occupied.await(3, java.util.concurrent.TimeUnit.SECONDS));
            worker.poll();
            assertTrue(urgent.await(3, java.util.concurrent.TimeUnit.SECONDS));
        } finally { release.countDown(); worker.stop(); }
    }

}
