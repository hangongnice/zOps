package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.group.HostGroup;
import com.aiops.group.HostGroupService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebsiteClusterServiceTest {
    @TempDir Path storage;
    JdbcClient db;
    TransactionTemplate tx;
    ReleaseService releases;
    WebsiteClusterService sites;
    WebsiteClusterWorker worker;
    HostService hosts=mock(HostService.class);
    HostGroupService groups=mock(HostGroupService.class);
    ManagedExecutor managed=mock(ManagedExecutor.class);
    WebsiteClusterRemote remote=mock(WebsiteClusterRemote.class);
    UserRepositories.UserRepo users=mock(UserRepositories.UserRepo.class);
    SysUser alice=user(5,"alice"), bob=user(7,"bob");
    Map<Long,Host> assets=new HashMap<>();
    HostGroup group=new HostGroup();
    String project,a,b,p1,p2;

    static SysUser user(long id,String name) {
        var actor=new SysUser();actor.setId(id);actor.setUsername(name);actor.setStatus(1);return actor;
    }
    @BeforeEach void setUp() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        db=JdbcClient.create(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        for(String script:List.of("106_project_release.sql","107_release_review.sql","108_website_cluster.sql"))
            for(String stmt:Files.readString(Path.of("../sql",script)).split(";"))if(!stmt.isBlank())db.sql(stmt).update();
        for(long id:List.of(1L,2L,3L)){
            var host=new Host();host.setId(id);host.setCreatedBy("alice");host.setName("node-"+id);host.setPort(22);
            host.setHost("192.0.2."+id);host.setUsername("deploy");assets.put(id,host);when(hosts.require(id)).thenReturn(host);
        }
        group.setId(11L);group.setCreatedBy("alice");group.setName("网站服务集群");group.setType("CLUSTER");group.setHostIds(Set.of(1L,2L));
        when(groups.requireOwned(11L,"alice")).thenReturn(group);
        when(users.findById(alice.getId())).thenReturn(Optional.of(alice));when(users.findById(bob.getId())).thenReturn(Optional.of(bob));
        releases=new ReleaseService(db,hosts,managed,mock(SystemConfigService.class),mock(DeployGrantService.class),
            mock(NoticeService.class),mock(TeamService.class),storage.toString(),100000);
        sites=new WebsiteClusterService(db,releases,groups);worker=new WebsiteClusterWorker(db,sites,releases,remote,users,tx,Runnable::run);
        worker.start();project=releases.create(alice,1,"门户网站","ZIP");
        a=releases.addTarget(alice,project,new ReleaseService.TargetForm("节点 A",1,9080,9080,"/"));
        b=releases.addTarget(alice,project,new ReleaseService.TargetForm("节点 B",2,9080,9080,"/health.html"));
        p1=pkg("1.0");p2=pkg("2.0");
    }
    String pkg(String version) {
        String id=ReleaseService.id();db.sql("INSERT INTO release_package(id,project_id,version,filename,digest,size_bytes,uploader,created_ms,available) VALUES(?,?,?,?,?,30,'alice',1,TRUE)")
            .params(id,project,version,"portal.zip","5".repeat(64)).update();return id;
    }
    WebsiteClusterService.Deploy form(String request,String pkg,List<String> targets) {
        return new WebsiteClusterService.Deploy(request,11,3,9088,19089,"portal.example",targets,pkg);
    }
    WebsiteClusterService.Site deploy(WebsiteClusterService.Deploy req) {
        return tx.execute(x->sites.deploy(project,req,alice));
    }
    void advance(String id) { worker.step(new WebsiteClusterWorker.Due(id,sites.view(id).requestId())); }
    void finishChild(String run,String state){
        var r=releases.run(run);
        assertEquals(1,db.sql("UPDATE release_run SET status='RUNNING' WHERE id=? AND status='PENDING'").param(run).update());
        tx.executeWithoutResult(x->releases.finish(r,releases.target(r.targetId()),state,state,"验收结果"));
    }
    void readyForSwitch(String id) {
        advance(id);advance(id);
        finishChild(sites.view(id).nodes().getFirst().runId(),"SUCCESS");
        advance(id);advance(id);
        finishChild(sites.view(id).nodes().getLast().runId(),"SUCCESS");
        advance(id);advance(id);
        assertEquals("ACTIVATING",sites.view(id).status());
    }
    @Test void everyNodeVerifiesBeforeGatewayAndFailedUpdateKeepsPreviousVersion() {
        var req=form(ReleaseService.id(),p1,List.of(a,b));var first=deploy(req);String id=first.id();
        assertEquals(id,deploy(form(req.requestId(),p1,List.of(b,a))).id());
        assertThrows(BizException.class,()->deploy(form(req.requestId(),p2,List.of(a,b))));
        assertThrows(BizException.class,()->tx.executeWithoutResult(x->releases.archive(alice,1,p1)));
        readyForSwitch(id);verify(remote,never()).activate(any(),any(),anyList(),any());
        advance(id);assertEquals(p1,sites.view(id).activePackageId());assertEquals("LIVE",sites.view(id).status());
        verify(remote,times(1)).activate(any(),any(),anyList(),any());verify(remote,times(2)).relay(any(),any(),any(),any());
        var updated=deploy(form(ReleaseService.id(),p2,List.of(a,b)));advance(id);advance(id);
        finishChild(sites.view(id).nodes().getFirst().runId(),"FAILED");advance(id);
        assertEquals("FAILED",sites.view(id).status());assertEquals(p1,sites.view(id).activePackageId());
        assertNotNull(sites.entry(id,false).gatewaySlot());
        verify(remote,times(1)).activate(any(),any(),anyList(),any());
        var off=tx.execute(x->sites.withdraw(id,ReleaseService.id(),updated.requestId(),alice));
        assertEquals("QUEUED",off.status());advance(id);advance(id);
        assertEquals("WITHDRAWN",sites.view(id).status());assertNull(sites.view(id).activePackageId());
        verify(remote).remove(any(),eq("alice"));
        assertTrue(sites.view(id).pendingRelayCleanup()>=2);
        for(int i=0;i<4;i++)worker.tick();
        assertEquals(0,sites.view(id).pendingRelayCleanup());
        verify(remote).retireRelay(id,first.requestId(),1,"alice");
        verify(remote).retireRelay(id,first.requestId(),2,"alice");
    }
    @Test void lostGatewayReceiptCanBeReconciledWithoutRepublishing() {
        var site=deploy(form(ReleaseService.id(),p1,List.of(a,b)));readyForSwitch(site.id());
        doThrow(new BizException(504,"超时")).when(remote).activate(any(),any(),anyList(),any());
        advance(site.id());assertEquals("UNKNOWN",sites.view(site.id()).status());
        assertNotNull(sites.entry(site.id(),false).gatewaySlot());
        assertThrows(BizException.class,()->deploy(form(ReleaseService.id(),p2,List.of(a,b))));
        var json=new ObjectMapper();
        when(remote.probe(any(),eq("alice"))).thenReturn(json.readTree("{\"present\":true,\"healthy\":true,\"requestId\":\""+site.requestId()+"\",\"digest\":\""+"5".repeat(64)+"\"}"));
        assertThrows(BizException.class,()->worker.reconcile(site.id(),ReleaseService.id(),alice));
        assertEquals("LIVE",worker.reconcile(site.id(),site.requestId(),alice).status());verify(remote,times(1)).activate(any(),any(),anyList(),any());
    }
    @Test void teamReviewCoversGatewayAndAllNodesAndIsRecheckedAtExecution(){
        for(var host:assets.values())host.setTeamId(17L);
        db.sql("UPDATE release_project SET scope_key='team:17' WHERE id=?").param(project).update();
        var site=deploy(form(ReleaseService.id(),p1,List.of(a,b)));assertEquals("REVIEW",site.status());
        advance(site.id());verifyNoInteractions(remote);
        assertThrows(BizException.class,()->tx.executeWithoutResult(x->sites.review(site.id(),site.requestId(),alice,true,"")));
        assertThrows(BizException.class,()->tx.executeWithoutResult(x->sites.review(site.id(),ReleaseService.id(),bob,true,"")));
        tx.executeWithoutResult(x->sites.review(site.id(),site.requestId(),bob,true,"同意"));
        doThrow(new BizException(403,"已撤权")).when(managed).assertReleaseWritable(3L,"bob");
        advance(site.id());assertEquals("FAILED",sites.view(site.id()).status());verifyNoInteractions(remote);
        var off=tx.execute(x->sites.withdraw(site.id(),ReleaseService.id(),site.requestId(),alice));assertEquals("REVIEW",off.status());
        advance(site.id());verifyNoInteractions(remote);
    }
    @Test void acceptedTeamReviewIsAppliedToEachExistingReleaseRunAndWithdraw() {
        for(var host:assets.values())host.setTeamId(17L);
        db.sql("UPDATE release_project SET scope_key='team:17' WHERE id=?").param(project).update();
        var s=deploy(form(ReleaseService.id(),p1,List.of(a,b)));String id=s.id();
        tx.executeWithoutResult(x->sites.review(id,s.requestId(),bob,true,"本次集群变更"));
        readyForSwitch(id);advance(id);
        assertEquals(2,db.sql("SELECT COUNT(*) FROM release_review WHERE reviewer_id=7").query(Integer.class).single());
        var off=tx.execute(x->sites.withdraw(id,ReleaseService.id(),s.requestId(),alice));assertEquals("REVIEW",off.status());
        tx.executeWithoutResult(x->sites.review(id,off.requestId(),bob,false,"保留现有入口"));
        assertEquals("REJECTED",sites.view(id).status());assertEquals(p1,sites.view(id).activePackageId());verify(remote,never()).remove(any(),anyString());
        assertNotNull(sites.entry(id,false).gatewaySlot());
    }
    @Test void validatesLogicalMembershipDistinctHostsProjectAndGroupChanges() {
        assertThrows(BizException.class,()->deploy(form(ReleaseService.id(),p1,List.of(a,a))));
        assertThrows(BizException.class,()->deploy(form(ReleaseService.id(),p1,List.of(a))));
        group.setType("GROUP");assertThrows(BizException.class,()->deploy(form(ReleaseService.id(),p1,List.of(a,b))));
        group.setType("CLUSTER");var s=deploy(form(ReleaseService.id(),p1,List.of(a,b)));
        group.setHostIds(Set.of(1L,2L,3L));advance(s.id());assertEquals("FAILED",sites.view(s.id()).status());verifyNoInteractions(remote);
        assertEquals(1,sites.list(project,1,alice).size());
    }
    @Test void cleanupRetainsLastTwoAcceptedRevisionsAndWaitsOnUnknownGateway() {
        var one=deploy(form(ReleaseService.id(),p1,List.of(a,b)));String id=one.id();
        readyForSwitch(id);advance(id);
        var two=deploy(form(ReleaseService.id(),p2,List.of(a,b)));readyForSwitch(id);advance(id);
        assertEquals(0,sites.view(id).pendingRelayCleanup());
        var three=deploy(form(ReleaseService.id(),p2,List.of(a,b)));readyForSwitch(id);advance(id);
        assertEquals(2,sites.view(id).pendingRelayCleanup());
        var pending=new WebsiteClusterWorker.Cleanup(id,one.requestId(),a,three.requestId());
        db.sql("UPDATE release_website_request SET status='UNKNOWN' WHERE id=?").param(three.requestId()).update();
        worker.cleanup(pending);verify(remote,never()).retireRelay(anyString(),anyString(),anyLong(),anyString());
        db.sql("UPDATE release_website_request SET status='LIVE' WHERE id=?").param(three.requestId()).update();
        worker.cleanup(pending);worker.cleanup(pending);
        verify(remote,times(1)).retireRelay(id,one.requestId(),1,"alice");
        verify(remote,never()).retireRelay(eq(id),eq(two.requestId()),anyLong(),anyString());
        verify(remote,never()).retireRelay(eq(id),eq(three.requestId()),anyLong(),anyString());
    }
    @Test void failedPrivateRelayIsAttributedToTheSpecificMember() {
        var site=deploy(form(ReleaseService.id(),p1,List.of(a,b)));advance(site.id());advance(site.id());
        finishChild(sites.view(site.id()).nodes().getFirst().runId(),"SUCCESS");
        assertEquals("RUNNING",sites.view(site.id()).nodes().getFirst().status());
        doThrow(new BizException(409,"回源端口占用")).when(remote).relay(any(),any(),any(),any());
        advance(site.id());var failed=sites.view(site.id());
        assertEquals("FAILED",failed.status());assertEquals("FAILED",failed.nodes().getFirst().status());
        assertTrue(failed.nodes().getFirst().detail().contains("回源端口占用"));
        assertNull(failed.activePackageId());verify(remote,never()).activate(any(),any(),anyList(),any());
        assertNull(sites.entry(site.id(),false).gatewaySlot());
    }
    @Test void rejectedFirstRequestReleasesPortAndCanBeCorrectedWithoutWithdrawal() {
        for(var host:assets.values())host.setTeamId(17L);
        db.sql("UPDATE release_project SET scope_key='team:17' WHERE id=?").param(project).update();
        var first=deploy(form(ReleaseService.id(),p1,List.of(a,b)));
        assertNotNull(sites.entry(first.id(),false).gatewaySlot());
        tx.executeWithoutResult(x->sites.review(first.id(),first.requestId(),bob,false,"请改用新端口"));
        assertNull(sites.entry(first.id(),false).gatewaySlot());
        var second=deploy(new WebsiteClusterService.Deploy(ReleaseService.id(),11,1,8189,19090,"",List.of(a,b),p1));
        assertEquals(first.id(),second.id());assertEquals(1L,second.gatewayHostId());
        assertEquals("REVIEW",second.status());assertEquals("1/8189",sites.entry(second.id(),false).gatewaySlot());
        verifyNoInteractions(remote);
    }
    @Test void unconfirmedFirstGatewayRetainsItsPortUntilProbeShowsItAbsent() {
        var first=deploy(form(ReleaseService.id(),p1,List.of(a,b)));readyForSwitch(first.id());
        doThrow(new BizException(504,"未收到切换回执")).when(remote).activate(any(),any(),anyList(),any());
        advance(first.id());assertNotNull(sites.entry(first.id(),false).gatewaySlot());
        var json=new ObjectMapper();
        when(remote.probe(any(),eq("alice"))).thenReturn(json.readTree("{\"present\":false}"));
        assertEquals("FAILED",worker.reconcile(first.id(),first.requestId(),alice).status());
        assertNull(sites.entry(first.id(),false).gatewaySlot());
    }

    private WebsiteClusterDirectory directory(ReleaseService policy) {
        db.sql("CREATE TABLE host_group (id BIGINT PRIMARY KEY,name VARCHAR(64),type VARCHAR(16),created_by VARCHAR(64))").update();
        db.sql("CREATE TABLE host_group_member (group_id BIGINT,host_id BIGINT)").update();
        return new WebsiteClusterDirectory(db,hosts,mock(SystemConfigService.class),policy);
    }
    @Test void directoryReturnsNothingWithoutVisibleHosts() {
        var result=new WebsiteClusterDirectory(db,hosts,mock(SystemConfigService.class),releases).list(bob);
        assertTrue(result.contexts().isEmpty());assertTrue(result.projects().isEmpty());
        assertTrue(result.groups().isEmpty());assertTrue(result.sites().isEmpty());
    }
    @Test void directoryListsUnpublishedZipAndOnlyOwnedSameScopeGroups() {
        var policy=spy(releases);var directory=directory(policy);
        when(hosts.listVisible("alice")).thenReturn(List.of(assets.get(2L),assets.get(1L)));
        doReturn(true).when(policy).writable(eq(alice),anyLong());
        db.sql("INSERT INTO host_group VALUES(1,'可发布','CLUSTER','alice'),(2,'其他人的分组','CLUSTER','bob'),(3,'含不可见成员','CLUSTER','alice'),(4,'普通业务组','GROUP','alice')").update();
        db.sql("INSERT INTO host_group_member VALUES(1,1),(1,2),(2,1),(2,2),(3,1),(3,9),(4,1)").update();
        db.sql("INSERT INTO release_project VALUES(?,'user:bob','不可见项目','ZIP'),(?,'user:alice','不支持的项目','JAR')")
            .params(ReleaseService.id(),ReleaseService.id()).update();
        var result=directory.list(alice);
        assertEquals(1,result.contexts().size());assertTrue(result.contexts().getFirst().writable());assertEquals(1,result.contexts().getFirst().hostId());
        assertEquals(List.of(project),result.projects().stream().map(WebsiteClusterDirectory.Project::id).toList());
        assertEquals(1,result.groups().size());assertEquals(List.of(1L,2L),result.groups().getFirst().hostIds());assertTrue(result.sites().isEmpty());
        verify(policy,times(1)).writable(eq(alice),anyLong());verify(hosts,times(1)).listVisible("alice");
    }
    @Test void directoryGivesReadOnlyMembersReceiptsAndDropsMovedOrHiddenHosts() {
        var directory=directory(releases);
        for(var h:assets.values())h.setTeamId(17L);
        db.sql("UPDATE release_project SET scope_key='team:17' WHERE id=?").param(project).update();
        var site=deploy(form(ReleaseService.id(),p1,List.of(a,b)));
        tx.executeWithoutResult(x->sites.review(site.id(),site.requestId(),bob,true,""));
        readyForSwitch(site.id());advance(site.id());
        when(hosts.listVisible("bob")).thenReturn(List.copyOf(assets.values()));
        var result=directory.list(bob);assertEquals(1,result.sites().size());
        var found=result.sites().getFirst();assertFalse(found.writable());assertEquals(3L,found.hostId());
        assertEquals("门户网站",found.projectName());assertEquals("team:17",found.scopeKey());
        assertEquals("1.0",found.requestedVersion());assertEquals("1.0",found.activeVersion());
        assertEquals(Map.of(a,"节点 A",b,"节点 B"),found.targetNames());
        assertEquals(sites.view(site.id()),found.site());
        when(hosts.listVisible("bob")).thenReturn(List.of(assets.get(1L),assets.get(3L)));
        assertTrue(directory.list(bob).sites().isEmpty());
        assets.get(2L).setTeamId(18L);
        when(hosts.listVisible("bob")).thenReturn(List.copyOf(assets.values()));
        assertTrue(directory.list(bob).sites().isEmpty());
    }
}
