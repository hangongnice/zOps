package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.upload.UploadSession;
import com.aiops.user.SysUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseServiceTest {
    @TempDir Path root;
    JdbcClient db;
    ReleaseService releases;
    ReleaseWorker worker;
    ManagedExecutor managed=mock(ManagedExecutor.class);
    HostService hosts=mock(HostService.class);
    NoticeService notices=mock(NoticeService.class);
    DeployGrantService grants=mock(DeployGrantService.class);
    SysUser alice=new SysUser();
    Host host=new Host();
    String project,target,pkg;

    @BeforeEach void setup() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        db=JdbcClient.create(ds);
        String migration=Files.readString(Path.of("../sql/106_project_release.sql"))+"\n"+Files.readString(Path.of("../sql/107_release_review.sql"))
            +"\n"+Files.readString(Path.of("../sql/108_website_cluster.sql"));
        for (String stmt:migration.split(";")) {
            if (!stmt.isBlank()) db.sql(stmt).update();
        }
        alice.setId(7L); alice.setUsername("alice"); alice.setStatus(1);
        host.setId(9L); host.setCreatedBy("alice"); host.setHost("test.invalid"); host.setPort(22); host.setUsername("deploy");
        when(hosts.require(9L)).thenReturn(host);
        var config=mock(SystemConfigService.class);
        when(grants.canMakeChanges(alice,9L)).thenReturn(true);
        when(managed.isReleaseEnabled()).thenReturn(true);
        releases=new ReleaseService(db,hosts,managed,config,grants,notices,mock(com.aiops.team.TeamService.class),root.toString(),1_000_000);
        var users=mock(UserRepositories.UserRepo.class);
        when(users.findById(7L)).thenReturn(java.util.Optional.of(alice));
        worker=new ReleaseWorker(releases,managed,hosts,mock(SshExecutor.class),users,db,new ObjectMapper(),Runnable::run);
        worker.start();
        project=releases.create(alice,9,"示例","ZIP");
        target=releases.addTarget(alice,project,new ReleaseService.TargetForm("测试",9,8081,8081,"/"));
        pkg=upload("v1");
    }

    String upload(String version) throws Exception {
        return upload(version,"OK");
    }

    String upload(String version,String contents) throws Exception {
        Path file=Files.createTempFile(root,"site",".zip");
        try (var zip=new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("index.html")); zip.write(contents.getBytes()); zip.closeEntry();
        }
        UploadSession session=new UploadSession();
        session.setId(ReleaseService.id()); session.setTargetHostId(9L); session.setRemotePath(project+"/"+version);
        session.setFileName("site.zip"); session.setFileSize(Files.size(file));
        return (String) releases.completeUpload(alice,session,file).get("packageId");
    }

    @Test void overviewDistinguishesPlatformSwitchAndPerHostMembership() {
        host.setTeamId(5L);
        when(managed.isReleaseEnabled()).thenReturn(false);
        var off = releases.overview(9L, alice);
        assertFalse(off.releaseEnabled());
        assertFalse(off.writable());
        when(managed.isReleaseEnabled()).thenReturn(true);
        when(grants.canMakeChanges(alice, 9L)).thenReturn(false);
        var denied = releases.overview(9L, alice);
        assertTrue(denied.releaseEnabled());
        assertFalse(denied.writable());
        when(grants.canMakeChanges(alice, 9L)).thenReturn(true);
        assertTrue(releases.overview(9L, alice).writable());
    }

    @Test void timedPlanIsDurableCancellableAndBindsAnImmutablePackage() throws Exception {
        assertThrows(BizException.class,()->upload("v1"));
        String id=ReleaseService.id();
        long tomorrow=ReleaseService.now()+86_400_000;
        assertEquals(id,releases.schedule(alice,target,pkg,tomorrow,false,id));
        assertEquals(id,releases.schedule(alice,target,pkg,tomorrow,false,id));
        assertThrows(BizException.class,()->releases.schedule(alice,target,pkg,null,false,ReleaseService.id()));
        worker.tick();
        assertEquals("PENDING",releases.run(id).status());
        releases.cancel(alice,id);
        assertEquals("CANCELLED",releases.run(id).status());
        assertEquals(1,releases.overview(9,alice).packages().size());
        assertEquals(64,releases.artifact(pkg).digest().length());
    }

    @Test void httpReceiptRequiredForSuccessAndRecovery() throws Exception {
        String one=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        when(managed.writeRelease(eq(9L),eq("alice"),startsWith("发布 "),anyString(),anyInt()))
            .thenReturn("{\"status\":\"SUCCESS\",\"stage\":\"验收通过\",\"detail\":\"HTTP 200\"}");
        worker.tick();
        assertEquals("SUCCESS",releases.run(one).status());
        assertEquals(pkg,releases.target(target).lastGood());
        String bad=upload("v2");
        String two=releases.schedule(alice,target,bad,null,false,ReleaseService.id());
        when(managed.writeRelease(eq(9L),eq("alice"),startsWith("发布 "),anyString(),anyInt()))
            .thenReturn("{\"status\":\"ROLLED_BACK\",\"stage\":\"已回退并验收\",\"detail\":\"HTTP 503，旧版本已恢复\"}");
        worker.tick();
        assertEquals("ROLLED_BACK",releases.run(two).status());
        assertEquals(pkg,releases.target(target).lastGood());
        assertThrows(BizException.class,()->releases.schedule(alice,target,bad,null,true,ReleaseService.id()));
        assertTrue(releases.run(releases.schedule(alice,target,pkg,null,true,ReleaseService.id())).recovery());
        verify(notices,times(2)).pushText(eq(7L),anyString(),anyString(),eq("RELEASE"));
    }

    @Test void lateOrRevokedPlansCannotWrite() {
        String first=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        db.sql("UPDATE release_run SET scheduled_ms=0 WHERE id=?").param(first).update();
        worker.tick();
        assertEquals("MISSED",releases.run(first).status());
        String second=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        doThrow(new BizException(403,"已撤权")).when(managed).assertReleaseWritable(9L,"alice");
        worker.tick();
        assertEquals("FAILED",releases.run(second).status());
        verify(managed,never()).writeRelease(anyLong(),anyString(),anyString(),anyString(),anyInt());
    }

    @Test void restartDuringSwitchKeepsEnvironmentLockedUntilReadback() {
        String id=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        db.sql("UPDATE release_run SET status='RUNNING',stage='切换与验收' WHERE id=?").param(id).update();
        worker.start();
        assertEquals("UNKNOWN",releases.run(id).status());
        assertThrows(BizException.class,()->releases.schedule(alice,target,pkg,null,false,ReleaseService.id()));
        when(managed.writeRelease(eq(9L),eq("alice"),eq("核实项目发布回执"),anyString(),anyInt()))
            .thenReturn("{\"status\":\"SUCCESS\",\"stage\":\"验收通过\",\"detail\":\"已核实\"}");
        worker.reconcile(alice,id);
        assertEquals(pkg,releases.target(target).lastGood());
    }

    @Test void interruptedSwitchUsesAQueriedJournalBeforeRollingBack() {
        String id=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        db.sql("UPDATE release_run SET status='RUNNING',stage='切换与验收' WHERE id=?").param(id).update();
        worker.start();
        when(managed.writeRelease(eq(9L),eq("alice"),eq("核实项目发布回执"),anyString(),anyInt()))
            .thenReturn("{\"status\":\"NEEDS_ROLLBACK\"}");
        when(managed.writeRelease(eq(9L),eq("alice"),eq("恢复中断的发布切换"),anyString(),anyInt()))
            .thenReturn("{\"status\":\"ROLLBACK_ERR\",\"stage\":\"回退未确认\",\"detail\":\"旧版本不可用\"}");
        worker.reconcile(alice,id);
        assertEquals("ROLLBACK_ERR",releases.run(id).status());
        assertNull(releases.target(target).lastGood());
    }

    @Test void reassignedHostCannotConsumeFormerProjectsPackage() {
        host.setTeamId(123L);
        assertTrue(releases.overview(9,alice).projects().isEmpty());
        assertThrows(BizException.class,()->releases.schedule(alice,target,pkg,null,false,ReleaseService.id()));
    }

    @Test void sharedHostWaitsForAnotherReviewerAndRechecksTheirAccess() throws Exception {
        host.setTeamId(12L);
        project=releases.create(alice,9,"团队订单","ZIP");
        target=releases.addTarget(alice,project,new ReleaseService.TargetForm("生产",9,8092,8092,"/"));
        pkg=upload("v1");
        String id=releases.schedule(alice,target,pkg,null,false,ReleaseService.id());
        worker.tick();
        assertEquals("REVIEW",releases.run(id).status());
        assertThrows(BizException.class,()->releases.review(alice,id,true,""));
        var bob=new SysUser(); bob.setId(8L); bob.setUsername("bob");
        releases.review(bob,id,true,"已完成评审");
        assertEquals("PENDING",releases.run(id).status());
        assertEquals("bob",releases.overview(9,alice).reviews().getFirst().reviewer());
        when(grants.canMakeChanges(8L,9L)).thenReturn(false);
        worker.tick();
        assertEquals("FAILED",releases.run(id).status());
        verify(managed,never()).writeRelease(anyLong(),anyString(),anyString(),anyString(),anyInt());
    }

    @Test void modelDraftValidatesObjectsAndNeverQueuesWork() {
        var llm=mock(com.aiops.llm.LlmClient.class);
        var ai=new ReleaseAiService(releases,llm,new ObjectMapper(),mock(SystemConfigService.class));
        when(llm.chat(anyList())).thenReturn("{\"question\":\"哪个环境？\"}",
            "{\"targetId\":\"foreign\",\"packageId\":\""+pkg+"\",\"timing\":\"NOW\"}",
            "{\"targetId\":\""+target+"\",\"packageId\":\""+pkg+"\",\"timing\":\"TIMER\",\"date\":\"2099-01-01T22:00\",\"reason\":\"匹配测试环境\"}");
        assertNotNull(ai.draft(alice,9,project,"发布").question());
        assertThrows(BizException.class,()->ai.draft(alice,9,project,"发布到其他环境"));
        assertEquals("2099-01-01T22:00",ai.draft(alice,9,project,"2099 元旦晚上十点发布 v1 到测试").date());
        assertTrue(releases.overview(9,alice).runs().isEmpty());
        assertNull(com.aiops.llm.LlmUserContext.current());
        assertTrue(ai.difference(alice,target,pkg).contains("首次发布"));
    }

    @Test void zipDifferenceUsesLastAcceptedArtifactAndRealMemberMetadata() throws Exception {
        db.sql("UPDATE release_target SET last_good=? WHERE id=?").params(pkg,target).update();
        String next=upload("v2","different homepage");
        var ai=new ReleaseAiService(releases,mock(com.aiops.llm.LlmClient.class),new ObjectMapper(),mock(SystemConfigService.class));
        assertTrue(ai.difference(alice,target,next).contains("变化1项（index.html）"));
        assertTrue(ai.difference(alice,target,pkg).contains("SHA-256 相同"));
    }
}
