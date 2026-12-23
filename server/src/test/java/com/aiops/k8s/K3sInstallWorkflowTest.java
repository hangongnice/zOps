package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.user.SysUser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.aiops.k8s.K3sInstallation.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class K3sInstallWorkflowTest {
    @Autowired K3sInstallation service;
    @Autowired K3sWorker worker;
    @Autowired K3sNodeRepo nodes;
    @Autowired K3sJobRepo jobs;
    @Autowired UserRepo users;
    @MockitoBean K3sRemote remote;
    @MockitoBean ManagedExecutor managed;
    private SysUser actor;
    private Host control, agent;
    private Plan plan;

    @BeforeEach void prepare() {
        actor = new SysUser();
        actor.setUsername("install-test");
        actor.setNickname("安装测试");
        actor.setPassword("test-only");
        actor = users.saveAndFlush(actor);
        control = host(71);
        agent = host(72);
        plan = new Plan(UUID.randomUUID().toString(), "双节点", 71L, false,
            List.of(new NodeInput(72L,"worker","10.4.1.72"), new NodeInput(71L,"control","10.4.1.71")));
    }

    @Test void publicPlanMustMatchPrecheckAndRevalidateOnCreationAndJoin() {
        var a = new NodeInput(71L,"cp","10.0.0.1","eth0","11.12.13.14",null);
        var b = new NodeInput(72L,"node","10.0.0.2","eth0","11.12.13.15",null);
        var input = new Plan(plan.requestId(),"public",71L,false,List.of(a,b),"PUBLIC_WG",null);
        var check = service.precheck(input,actor);
        assertThat(check.canSubmit()).isTrue();
        assertThat(check.joinEndpoint()).isEqualTo("https://11.12.13.14:6443");
        assertThat(check.tlsSans()).containsExactly("10.0.0.1","11.12.13.14");
        assertThatThrownBy(() -> service.create(input,actor)).hasMessageContaining("重新检查");
        var confirmed = new Plan(input.requestId(),input.name(),71L,false,input.nodes(),"PUBLIC_WG",check.precheckHash());
        doThrow(new BizException(409,"网卡发生变化")).doNothing().when(remote).verifyNetwork(any(),
            argThat(n -> n.hostId.equals(72L)), anyList(), anyString());
        assertThatThrownBy(() -> service.create(confirmed,actor)).hasMessageContaining("网卡发生变化");
        var saved=service.create(confirmed,actor);
        assertThat(saved.networkMode()).isEqualTo("PUBLIC_WG");
        assertThat(service.create(confirmed,actor).id()).isEqualTo(saved.id());
        var master=server(jobs.findById(saved.id()).orElseThrow(),nodes.findByJobIdOrderById(saved.id()));
        mark(master,"READY","已就绪"); nodes.saveAndFlush(master); host(73);
        var extra = new NodeInput(73L,"extra","10.0.0.3","eth0","11.12.13.16",null);
        var hash = service.checkJoin(saved.id(),extra,actor).precheckHash();
        assertThatThrownBy(() -> service.join(saved.id(),extra,actor)).hasMessageContaining("重新预检");
        var exact = new NodeInput(73L,"extra","10.0.0.3","eth0","11.12.13.16",hash);
        assertThat(service.join(saved.id(),exact,actor).nodes()).hasSize(3);
        assertThat(service.join(saved.id(),exact,actor).nodes()).hasSize(3);
        assertThatThrownBy(() -> service.join(saved.id(),new NodeInput(73L,"extra","10.0.0.3","eth1","11.12.13.16",hash),actor))
            .isInstanceOf(BizException.class);
    }

    @Test void networkEvidenceIsSeparateFromNodeReadinessAndDoesNotIssueInstallation() {
        var created = service.create(plan, actor);
        assertThatThrownBy(() -> service.verifyTransport(created.id(),actor)).isInstanceOf(BizException.class);
        var rows = nodes.findByJobIdOrderById(created.id());
        rows.forEach(row -> mark(row,"READY","ok"));
        nodes.saveAllAndFlush(rows);
        when(remote.ready(any(),any(),any(),anyString())).thenReturn(true);
        when(remote.transport(any(),any(),eq(1),anyString())).thenReturn("ROUTES");
        var result = service.verifyTransport(created.id(),actor);
        assertThat(result).hasSize(2).allMatch(e -> e.code().equals("ROUTES"));
        when(remote.ready(any(),any(),any(),anyString())).thenReturn(false);
        assertThat(service.verifyTransport(created.id(),actor)).allMatch(e -> e.state().equals("FAILED"));
        verify(remote,never()).install(any(),any(),any(),anyString());
    }

    private Host host(long id) {
        var h = new Host();
        h.setId(id);
        h.setHostKeyFp("fp-" + id);
        when(remote.authorized(id, "install-test")).thenReturn(h);
        when(managed.require(id, "install-test")).thenReturn(h);
        return h;
    }
    private String state(long host) {
        return service.get(plan.requestId(), actor).nodes().stream().filter(n -> n.hostId() == host).findFirst().orElseThrow().state();
    }

    @Test void missingAuditStaysVisibleAfterSuccessfulVerification() {
        assertThat(service.precheck(plan, actor).ready()).isTrue();
        var job = service.create(plan, actor);
        when(remote.observe(any(), any(), anyString())).thenReturn("UNOWNED", "ACTIVE");
        when(remote.ready(any(), any(), any(), anyString())).thenReturn(true);
        doAnswer(call -> { ManagedExecutor.AUDIT_FAILED.get().set(true); return null; })
            .when(remote).install(any(), any(), any(), anyString());
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("VERIFYING");
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("READY");
        assertThat(service.get(job.id(), actor).nodes().stream().filter(n -> n.hostId()==71).findFirst().orElseThrow()
            .message()).contains("审计未确认");
        verify(remote).install(any(), any(), any(), anyString());
    }

    @Test void oneControlPlaneFirstThenRecoverUncertainWorkerWithoutReinstalling() {
        assertThat(service.precheck(plan, actor).ready()).isTrue();
        var job = service.create(plan, actor);
        assertThat(service.create(plan, actor).id()).isEqualTo(job.id());
        assertThat(nodes.findByJobIdOrderById(job.id())).hasSize(2);
        when(remote.observe(any(), any(), anyString())).thenReturn("UNOWNED","ACTIVE","UNOWNED","ACTIVE");
        when(remote.ready(any(), any(), any(), anyString())).thenReturn(true);
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("VERIFYING");
        assertThat(state(72)).isEqualTo("QUEUED");
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("READY");
        worker.advance(job.id(), null);
        assertThat(state(72)).isEqualTo("VERIFYING");
        worker.advance(job.id(), null);
        assertThat(service.get(job.id(), actor).state()).isEqualTo("READY");
        verify(remote,times(2)).install(any(), any(), any(), anyString());
    }

    @Test void fingerprintChangeNeedsReviewAndCancelReleasesOnlyNeverStartedHosts() {
        var job = service.create(plan, actor);
        control.setHostKeyFp("rotated-key");
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("UNKNOWN");
        verify(remote,never()).install(any(), any(), any(), anyString());
        service.cancel(job.id(), actor);
        var selected = nodes.findByJobIdOrderById(job.id());
        assertThat(server(jobs.findById(job.id()).orElseThrow(),selected).claimedHostId).isEqualTo(71L);
        assertThat(selected.stream().filter(n -> n.hostId.equals(72L)).findFirst().orElseThrow().claimedHostId).isNull();
    }

    @Test void lostReceiptAfterInterruptedDispatchRequiresExplicitRetry() {
        var job = service.create(plan, actor);
        var n = server(jobs.findById(job.id()).orElseThrow(), nodes.findByJobIdOrderById(job.id()));
        n.attempts = 1;
        mark(n, "RUNNING", "上次执行中断");
        nodes.saveAndFlush(n);
        when(remote.observe(any(),any(),anyString())).thenReturn("UNOWNED");
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("UNKNOWN");
        verify(remote,never()).install(any(),any(),any(),anyString());
        worker.advance(job.id(), null);
        assertThat(state(72)).isEqualTo("BLOCKED");
        assertThatThrownBy(() -> service.retry(job.id(),72,actor)).isInstanceOf(BizException.class);
        service.retry(job.id(),71,actor);
        worker.advance(job.id(),null);
        verify(remote).install(any(),any(),any(),anyString());
    }

    @Test void rejectsForeignTeamDuplicateNameAndReservedAddressBeforeRemoteCommands() {
        agent.setTeamId(99L);
        assertThatThrownBy(() -> service.create(plan,actor)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.create(new Plan(plan.requestId(),"测试",71L,true,List.of(
            new NodeInput(71L,"control","127.0.0.1"))),actor)).isInstanceOf(BizException.class);
        agent.setTeamId(null);
        assertThatThrownBy(() -> service.create(new Plan(plan.requestId(),"测试",71L,false,List.of(
            new NodeInput(71L,"control","10.1.2.3"), new NodeInput(72L,"control","10.1.2.4"))),actor)).isInstanceOf(BizException.class);
        verify(remote,never()).check(any(),any(),anyString());
    }

    @Test void blockedUnstartedAgentCanBeReleasedWithoutReleasingTheAttemptedServer() {
        var job = service.create(plan, actor);
        var occupied = service.precheck(plan, actor);
        assertThat(occupied.ready()).isFalse();
        assertThat(occupied.nodes()).allMatch(n -> n.message().contains("占用"));
        when(remote.observe(any(), any(), anyString())).thenReturn("UNOWNED");
        doThrow(new K3sRemote.StepRejected("下载校验失败")).when(remote).install(any(), any(), any(), anyString());
        worker.advance(job.id(), null);
        assertThat(state(71)).isEqualTo("FAILED");
        worker.advance(job.id(), null);
        assertThat(state(72)).isEqualTo("BLOCKED");
        assertThat(service.cancel(job.id(), actor).cancelled()).isTrue();
        assertThat(state(72)).isEqualTo("CANCELLED");
        assertThat(nodes.findByClaimedHostIdIn(List.of(71L,72L))).extracting(n -> n.hostId).containsExactly(71L);
    }

    @Test void retryingAnIdenticalJoinReturnsTheSameNodeWithoutAnotherInstallation() {
        var job = service.create(plan, actor);
        var master = server(jobs.findById(job.id()).orElseThrow(), nodes.findByJobIdOrderById(job.id()));
        mark(master, "READY", "已就绪");
        nodes.saveAndFlush(master);
        host(73);
        var input = new NodeInput(73L,"second-worker","10.4.1.73");
        service.join(job.id(), input, actor);
        assertThat(service.join(job.id(), input, actor).nodes()).hasSize(3);
        verify(remote,times(1)).check(any(), argThat(n -> n.hostId.equals(73L)), anyString());
        assertThatThrownBy(() -> service.join(job.id(), new NodeInput(73L,"changed","10.4.1.73"), actor))
            .isInstanceOf(BizException.class);
    }
}
