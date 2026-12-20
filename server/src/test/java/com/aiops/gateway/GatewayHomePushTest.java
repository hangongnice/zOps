package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalRepository;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
class GatewayHomePushTest {
    @Autowired GatewayHomePush outbox;
    @Autowired GatewayRepos.HomeDeliveries queue;
    @Autowired GatewayRepos.Channels channels;
    @Autowired SecurityService crypto;
    @Autowired TransactionTemplate tx;
    @MockitoBean GatewayHomeWorker scheduledWorker;
    @MockitoBean GatewayAlertPush sender;
    @MockitoBean GatewayService gateway;
    @MockitoBean GatewayThreadService threads;
    @MockitoBean HostService hosts;
    @MockitoBean UserRepositories.UserRepo users;
    @MockitoBean TeamService teams;
    @MockitoBean TeamApprovalRepository approvals;
    @Autowired SystemConfigService config;

    final String peer = "ou_alice", second = "ou_bob";
    GatewayAccount account;
    GatewayHomeWorker worker;

    GatewayHomeWorker worker() {
        return new GatewayHomeWorker(queue, gateway, sender, threads, hosts, users, teams, approvals, config, crypto, tx);
    }
    @BeforeEach void setup() {
        queue.deleteAll(); channels.deleteAll();
        var channel = new GatewayChannel();
        channel.id="outbox-test-channel"; channel.ownerId=41L; channel.provider="feishu"; channel.enabled=true;
        channel.generation=1; channel.allowedSender=peer + "\n" + second; channels.save(channel);
        account = new GatewayAccount(channel.id, 41L, "feishu", "app", "test", "", "", channel.allowedSender,
            true, "", 1, "websocket", "inspection,schedule,approval");
        when(gateway.enabledByOwner(41L)).thenReturn(List.of(account));
        when(gateway.byId(channel.id, "feishu")).thenReturn(account);
        when(gateway.mayDeliver(eq(account), anyString())).thenReturn(true);
        var user = new SysUser(); user.setId(41L); user.setUsername("owner"); user.setStatus(1);
        when(users.findById(41L)).thenReturn(Optional.of(user));
        var host = new Host(); host.setId(5L); host.setTeamId(3L); when(hosts.require(5L)).thenReturn(host);
        worker=worker();
    }
    @AfterEach void stop() { worker.stop(); }
    void publish() { outbox.pushEvent(41L, "inspection", "run-9", 5L, "巡检故障", "需要核对"); }
    GatewayHomeDelivery row(String peer) {
        return queue.findTop30ByOwnerIdOrderByIdDesc(41L).stream().filter(d -> d.recipient.equals(peer)).findFirst().orElseThrow();
    }
    @Test void rollbackConcurrentDuplicatesAndUnsubscribedChannels() throws Exception {
        tx.executeWithoutResult(status -> { publish(); status.setRollbackOnly(); });
        assertEquals(0, queue.count());
        var unrelated = new GatewayAccount("other",41L,"weixin","x","","","",peer,true,"",1,"polling","alert");
        when(gateway.enabledByOwner(41L)).thenReturn(List.of(account, unrelated));
        try (var pool=Executors.newFixedThreadPool(2)) {
            Callable<Void> publishOnce=()->{publish();return null;};
            for (var result:pool.invokeAll(List.of(publishOnce,publishOnce))) result.get();
        }
        assertEquals(2,queue.count());
        assertFalse(row(peer).content.contains("巡检故障"));
        assertTrue(outbox.recent(42L).isEmpty());
        verifyNoInteractions(sender,threads);
    }

    @Test void partialFailureRetriesOnlyRejectedPeerAfterRestart() throws Exception {
        publish();
        doAnswer(inv -> {
            assertTrue(inv.<BooleanSupplier>getArgument(4).getAsBoolean());
            if (second.equals(inv.getArgument(1))) throw new BizException(429,"平台限流");
            return null;
        }).when(sender).send(any(),anyString(),anyString(),anyString(),any());
        worker.send(row(peer).id); worker.send(row(second).id);
        assertEquals("SENT",row(peer).state); assertEquals("WAITING",row(second).state);
        assertTrue(row(second).nextAttempt > row(second).updated);
        verify(threads).recordPushedContext(account.id(),1,peer,peer,null,5L,"【巡检故障】\n需要核对");
        verify(threads,never()).recordPushedContext(any(),anyLong(),eq(second),any(),any(),any(),any());
        var later=row(second); later.nextAttempt=0; queue.save(later);
        worker.stop(); worker=worker();
        doNothing().when(sender).send(any(),eq(second),anyString(),anyString(),any());
        worker.send(row(peer).id); worker.send(later.id);
        verify(sender,times(1)).send(any(),eq(peer),anyString(),anyString(),any());
        verify(sender,times(2)).send(any(),eq(second),eq("home-"+later.id),anyString(),any());
        assertEquals("SENT",row(second).state);
        assertEquals(2,row(second).attempts);
    }

    @Test void revokedHostChangedBindingAndUnsubscribedCategoryAreBlocked() throws Exception {
        publish(); doThrow(new BizException(403,"已撤权")).when(hosts).assertCanView(any(),any());
        worker.send(row(peer).id); assertEquals("BLOCKED",row(peer).state);
        reset(hosts);
        var changed = new GatewayAccount(account.id(),41L,"feishu","app","test","","",peer,true,"",2,"websocket","inspection");
        when(gateway.byId(account.id(),"feishu")).thenReturn(changed);
        worker.send(row(second).id); assertEquals("BLOCKED",row(second).state);
        outbox.pushEvent(41L,"schedule","task-4",5L,"任务失败","摘要");
        var unsubscribed = new GatewayAccount(account.id(),41L,"feishu","app","test","","",peer,true,"",1,"websocket","inspection");
        when(gateway.byId(account.id(),"feishu")).thenReturn(unsubscribed);
        worker.send(row(peer).id); assertEquals("BLOCKED",row(peer).state);
        verifyNoInteractions(sender,threads);
    }

    @Test void pendingApprovalRechecksReviewerRoleIncludingImmediatelyBeforeTransport() throws Exception {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"enterprise");
        var approval=new TeamApproval(); approval.setId(75L); approval.setHostId(5L); approval.setTeamId(3L);
        approval.setApplicantId(7L); approval.setStatus(TeamApproval.STATUS_PENDING); approval.setExpiresAt(Instant.now().plusSeconds(120));
        when(approvals.findById(75L)).thenReturn(Optional.of(approval));
        when(teams.isTeamAdmin(3L,41L)).thenReturn(true,false);
        outbox.pushTeamApproval(41L,approval);
        doAnswer(inv->{ inv.<BooleanSupplier>getArgument(5).getAsBoolean(); return null; })
            .when(sender).sendTeamApproval(any(),eq(peer),anyString(),eq(75L),anyString(),any());
        worker.send(row(peer).id);
        assertEquals("BLOCKED",row(peer).state);
        approval.setStatus(TeamApproval.STATUS_REJECTED);
        worker.send(row(second).id);
        verify(sender,never()).sendTeamApproval(any(),eq(second),anyString(),anyLong(),anyString(),any());
        verifyNoInteractions(threads);
    }

    @Test void rejectionMissingReceiptAndExpiredOrInterruptedDeliveriesRemainDistinct() throws Exception {
        publish();
        doThrow(new BizException(502,"平台明确拒绝")).when(sender).send(any(),eq(peer),anyString(),anyString(),any());
        doThrow(new IOException("lost ack")).when(sender).send(any(),eq(second),anyString(),anyString(),any());
        worker.send(row(peer).id); worker.send(row(second).id);
        assertEquals("FAILED",row(peer).state);assertEquals("UNKNOWN",row(second).state);
        outbox.pushEvent(41L,"schedule","task-2",5L,"任务失败","摘要");
        var expired=row(peer); expired.expires=0; queue.save(expired);
        var interrupted=row(second); interrupted.state="SENDING"; interrupted.updated=0; queue.save(interrupted);
        worker.maintain();
        assertEquals("EXPIRED",row(peer).state);assertEquals("UNKNOWN",row(second).state);
        verifyNoInteractions(threads);
    }
}
