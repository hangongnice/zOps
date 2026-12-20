package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.gateway.*;
import com.aiops.host.Host;
import com.aiops.metric.HostMetric;
import com.aiops.repo.*;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:push_scope;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.jpa.hibernate.ddl-auto=create-drop"})
@ActiveProfiles("test")
class AlertPushIntegrationTest {
    @Autowired AlertEngine engine;
    @Autowired UserRepositories.UserRepo users;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired AlertRepositories.AlertRuleRepo rules;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired AlertPushService settings;
    @Autowired AlertPushRepositories.Deliveries queue;
    @Autowired GatewayService gateway;
    @Autowired TransactionTemplate tx;
    @MockitoSpyBean AlertPushWorker scheduledWorker;
    @MockitoBean GatewayAlertPush transport;
    private Long owner;
    private Host host;
    private GatewayAccount channel;
    private AlertPushWorker worker;
    @BeforeEach void initialize() {
        doNothing().when(scheduledWorker).wake();
        SysUser user=user(); owner=user.getId();
        host=new Host(); host.setName("生产数据库"); host.setHost("127.0.0.1"); host.setPort(22); host.setUsername("ops");
        host.setPasswordEnc("fixture"); host.setCreatedBy(user.getUsername()); host=hosts.saveAndFlush(host);
        AlertRule rule=new AlertRule(); rule.setName("负载低于下限"); rule.setMetric("load1"); rule.setComparator("lt");
        rule.setPriority("P0"); rule.setLevel("critical"); rule.setThreshold(1d); rule.setDurationCount(1);
        rule.setScope("hosts"); rule.setTargetIds(host.getId().toString()); rule.setCreatedBy(user.getUsername()); rules.saveAndFlush(rule);
        when(transport.supported("feishu")).thenReturn(true);
        gateway.save(owner,"feishu",new GatewayService.Settings("app"+owner,"secret","verify","encrypt","ou_peer-a,ou_peer-b",true));
        channel=gateway.account(owner,"feishu");
        worker=new AlertPushWorker(queue,settings,gateway,transport,tx);
    }
    @AfterEach void close() { worker.close(); }
    private SysUser user() {
        SysUser u=new SysUser(); u.setUsername("push-"+UUID.randomUUID().toString().substring(0,8)); u.setPassword("unused"); u.setStatus(1);
        u.setRole(SysUser.ROLE_USER); return users.saveAndFlush(u);
    }
    private void subscribe(String priority,String peer) {
        settings.save(owner,new AlertPushService.Form(List.of(new AlertPushService.Route(priority,channel.id(),peer))));
    }
    private void sample(double value) {
        HostMetric m=new HostMetric(); m.setHostId(host.getId()); m.setLoad1(value); engine.evaluate(host,m);
    }
    private List<AlertPushDelivery> receipts() { return queue.findTop30ByOwnerIdOrderByIdDesc(owner); }

    @Test void overviewOrdersVisibleUnresolvedAlertsBeforeLimiting() {
        var time = java.time.Instant.now();
        for (int i = 0; i < 6; i++) {
            var a = new OpsAlert();
            a.setHostId(host.getId()); a.setHostName(host.getName()); a.setRuleId(9000L+i);
            a.setRuleName("summary"); a.setMetric("cpu"); a.setLevel("warning");
            a.setPriority(i == 0 || i == 5 ? "P0" : "P2");
            a.setFirstAt(time); a.setLastAt(time.plusSeconds(i));
            a.setStatus(i == 0 ? "ack" : i == 5 ? "resolved" : "open");
            alerts.saveAndFlush(a);
        }
        var page = PageRequest.of(0, 3);
        var visible = alerts.overviewVisible(List.of(host.getId()), host.getCreatedBy(), owner, false, page);
        assertEquals(List.of(9000L,9004L,9003L), visible.stream().map(OpsAlert::getRuleId).toList());
        assertTrue(alerts.overviewVisible(List.of(host.getId()), "other", -1L, false, page).isEmpty());
        assertEquals("P0", alerts.overviewGlobal(page).getFirst().getPriority());
    }

    @Test void creationDispatchesOnlyChosenEndpointOnceAndRollbackLeavesNoWork() throws Exception {
        subscribe("P0","ou_peer-b");
        tx.executeWithoutResult(s->{ sample(0.4); s.setRollbackOnly(); });
        assertTrue(receipts().isEmpty());
        sample(0.4); sample(0.3);
        assertEquals(1,receipts().size());
        AlertPushDelivery item=receipts().get(0);
        assertEquals("P0",item.priority); assertEquals("ou_peer-b",item.recipient);
        assertTrue(item.content.contains("0.4")); assertTrue(item.content.contains("低于阈值")); assertTrue(item.content.contains("生产数据库"));
        doAnswer(call -> { assertTrue(call.getArgument(4,BooleanSupplier.class).getAsBoolean()); return null; })
            .when(transport).send(any(),eq("ou_peer-b"),anyString(),anyString(),any());
        worker.send(item.id); worker.send(item.id);
        verify(transport,times(1)).send(any(),eq("ou_peer-b"),anyString(),eq(item.content),any());
        assertEquals("SENT",receipts().get(0).state);
        assertTrue(alerts.findGlobalMatching("open","P0",PageRequest.of(0,30)).stream().anyMatch(a -> a.getHostId().equals(host.getId())));
        assertFalse(alerts.findGlobalMatching("open","P1",PageRequest.of(0,30)).stream().anyMatch(a -> a.getHostId().equals(host.getId())));
    }
    @Test void changingSelectionOrTransferringHostCancelsQueuedDelivery() throws Exception {
        subscribe("P1","ou_peer-a"); sample(0.2);
        assertTrue(receipts().isEmpty());
        sample(2); subscribe("P0","ou_peer-a"); sample(0.2);
        var first=receipts().get(0); subscribe("P0","ou_peer-b"); worker.send(first.id);
        assertEquals("BLOCKED",receipts().get(0).state);
        sample(2); sample(0.6); var second=receipts().get(0);
        host.setCreatedBy(user().getUsername()); hosts.saveAndFlush(host); worker.send(second.id);
        assertEquals("BLOCKED",receipts().get(0).state);
        verify(transport,never()).send(any(),any(),any(),any(),any());
    }
    @Test void undeterminedReceiptIsNeverReportedAsSentOrRetriedBlindly() throws Exception {
        subscribe("P0","ou_peer-a"); sample(0.7);
        var item=receipts().get(0);
        doThrow(new IOException("timeout")).when(transport).send(any(),any(),any(),any(),any());
        worker.send(item.id); worker.send(item.id);
        assertEquals("UNKNOWN",receipts().get(0).state);
        verify(transport,times(1)).send(any(),any(),any(),any(),any());
    }
    @Test void anotherAccountCannotSubscribeToAnExternalRecipientItDoesNotOwn() {
        Long foreign=user().getId();
        assertThrows(BizException.class,()->settings.save(foreign,new AlertPushService.Form(List.of(new AlertPushService.Route("P0",channel.id(),"ou_peer-a")))));
        assertThrows(BizException.class,()->subscribe("P0","other"));
        assertTrue(settings.settings(foreign).routes().isEmpty());
        assertEquals("P1",AlertPriority.of(null,"critical").name()); assertEquals("P2",AlertPriority.of(null,"warning").name());
    }
    @Test void oldQueuedAlertDoesNotReachPlatformAfterLongDowntime() throws Exception {
        subscribe("P0","ou_peer-b"); sample(0.25);
        var item=receipts().get(0);
        tx.executeWithoutResult(s -> queue.findById(item.id).orElseThrow().created=java.time.Instant.now().minusSeconds(901));
        worker.send(item.id);
        assertEquals("BLOCKED",receipts().get(0).state);
        verify(transport,never()).send(any(),any(),any(),any(),any());
    }
    @Test void missingContextWaitsBeforeRetryAndDoesNotClaimDelivery() throws Exception {
        subscribe("P0","ou_peer-a"); sample(0.7);
        var item=receipts().get(0);
        doThrow(new BizException(428,"需要先私聊")).doNothing().when(transport).send(any(),any(),any(),any(),any());
        worker.send(item.id); worker.send(item.id);
        assertEquals("WAITING",receipts().get(0).state);
        verify(transport,times(1)).send(any(),any(),any(),any(),any());
        tx.executeWithoutResult(s -> queue.findById(item.id).orElseThrow().nextAttempt=java.time.Instant.now().minusSeconds(1));
        worker.send(item.id);
        assertEquals("SENT",receipts().get(0).state);
    }
    @Test void committedIncidentWakesActualDispatcherWithoutAnyBrowserPolling() throws Exception {
        subscribe("P0","ou_peer-b");
        doCallRealMethod().when(scheduledWorker).wake();
        tx.executeWithoutResult(s->{
            sample(0.12);
            verify(scheduledWorker,never()).afterCommit(any());
        });
        verify(scheduledWorker).afterCommit(any());
        verify(transport,timeout(5000).times(1)).send(any(),eq("ou_peer-b"),anyString(),contains("【P0 紧急】"),any());
    }
}
