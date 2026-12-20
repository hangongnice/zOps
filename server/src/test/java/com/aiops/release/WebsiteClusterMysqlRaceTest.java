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
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Runs only against an explicitly named disposable MySQL data directory under the OS temporary directory. */
@EnabledIfSystemProperty(named="opsmind.website.mysql.port",matches="[0-9]+")
class WebsiteClusterMysqlRaceTest {
    @TempDir Path files;

    @Test void concurrentDeployRequestsSeeTheWinnerAfterTheProjectLock() throws Exception {
        int port=Integer.parseInt(System.getProperty("opsmind.website.mysql.port"));
        assertTrue(port>1024 && port!=3306);
        var ds=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+port+"/cluster_rr?useSSL=false&allowPublicKeyRetrieval=true","root","");
        var db=JdbcClient.create(ds);
        var dir=Path.of(db.sql("SELECT @@datadir").query(String.class).single()).toRealPath();
        var tmp=Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        assertEquals(tmp,dir.getParent().getParent());
        assertTrue(dir.getParent().getFileName().toString().startsWith("opsmind-website-rr-"));
        assertEquals("REPEATABLE-READ",db.sql("SELECT @@session.transaction_isolation").query(String.class).single());
        for(String migration:List.of("106_project_release.sql","107_release_review.sql","108_website_cluster.sql"))
            for(String statement:Files.readString(Path.of("../sql",migration)).split(";"))
                if(!statement.isBlank())db.sql(statement).update();
        var hosts=mock(HostService.class);var groups=mock(HostGroupService.class);
        var user=new SysUser();user.setId(5L);user.setUsername("rr-test");
        for(long id:List.of(1L,2L,3L)) {
            var h=new Host();h.setId(id);h.setName("test-"+id);h.setCreatedBy(user.getUsername());
            h.setHost("192.0.2."+id);h.setPort(22);h.setUsername("test");
            when(hosts.require(id)).thenReturn(h);
        }
        var releases=new ReleaseService(db,hosts,mock(ManagedExecutor.class),mock(SystemConfigService.class),mock(DeployGrantService.class),
            mock(NoticeService.class),mock(TeamService.class),files.toString(),100000);
        var interceptor=new TransactionInterceptor();
        interceptor.setTransactionManager(new DataSourceTransactionManager(ds));
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory=new ProxyFactory(new WebsiteClusterService(db,releases,groups));factory.setProxyTargetClass(true);factory.addAdvice(interceptor);
        var sites=(WebsiteClusterService)factory.getProxy();
        String project=releases.create(user,1,"rr-"+ReleaseService.id(),"ZIP");
        String a=releases.addTarget(user,project,new ReleaseService.TargetForm("A",1,8801,8801,"/"));
        String b=releases.addTarget(user,project,new ReleaseService.TargetForm("B",2,8801,8801,"/"));
        String pkg=ReleaseService.id();
        db.sql("INSERT INTO release_package(id,project_id,version,filename,digest,size_bytes,uploader,created_ms,available) VALUES(?,?,'v1','site.zip',?,2,'rr-test',1,TRUE)")
            .params(pkg,project,"8".repeat(64)).update();
        for(int scenario=0;scenario<2;scenario++) {
            long groupId=41+scenario;int gatewayPort=9001+scenario;
            var group=new HostGroup();group.setId(groupId);group.setName("rr-"+scenario);group.setType("CLUSTER");group.setHostIds(Set.of(1L,2L));
            var meet=new CyclicBarrier(2);
            // Both transactions have read the project before either can acquire the serializing project lock.
            when(groups.requireOwned(groupId,user.getUsername())).thenAnswer(invocation->{meet.await(10,TimeUnit.SECONDS);return group;});
            String first=ReleaseService.id(),second=scenario==0?first:ReleaseService.id();
            var tasks=List.of(first,second).stream().<Callable<String>>map(request->()->{
                var form=new WebsiteClusterService.Deploy(request,groupId,3,gatewayPort,19089,"",List.of(a,b),pkg);
                try{return sites.deploy(project,form,user).id();}
                catch(BizException e){if(e.getCode()==409)return "conflict";throw e;}
            }).toList();
            try(var pool=Executors.newFixedThreadPool(2)) {
                var answers=pool.invokeAll(tasks,20,TimeUnit.SECONDS);
                var values=List.of(answers.get(0).get(),answers.get(1).get());
                if(scenario==0){assertNotEquals("conflict",values.getFirst());assertEquals(values.getFirst(),values.getLast());}
                else assertEquals(1,values.stream().filter("conflict"::equals).count());
            }
            assertEquals(1,db.sql("SELECT COUNT(*) FROM release_website_request r JOIN release_website_cluster c ON c.id=r.cluster_id WHERE c.project_id=? AND c.group_id=?")
                .params(project,groupId).query(Integer.class).single());
        }
    }
}
