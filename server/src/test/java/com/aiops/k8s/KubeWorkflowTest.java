package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.team.Team;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={
    "spring.datasource.url=jdbc:h2:mem:kube_workflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "aiops.managed.enabled=true","aiops.k8s.allowed-api-hosts=cluster.test","aiops.k8s.workload-images=registry.test/reports:1.4"
})
@ActiveProfiles("test")
class KubeWorkflowTest {
    @Autowired KubeScales changes;
    @Autowired KubeWorkloads workloads;
    @Autowired KubeStore.Scales scaleRows;
    @Autowired KubeClusters clusters;
    @Autowired KubeResources resources;
    @Autowired KubeEvidenceService cases;
    @Autowired TeamService teams;
    @Autowired TeamMemberRepository members;
    @Autowired UserRepo users;
    @Autowired ObjectMapper json;
    @MockitoBean KubeApi api;
    private SysUser admin, requester, outsider;
    private Team team;
    private long cluster;
    private final AtomicReference<JsonNode> live=new AtomicReference<>();
    private static final String DEPLOYMENT="/apis/apps/v1/namespaces/ops/deployments/web";
    private static final String POD="/api/v1/namespaces/ops/pods/backend";

    private SysUser user(String prefix) {
        var user=new SysUser();
        user.setUsername(prefix+UUID.randomUUID().toString().substring(0,8));
        user.setPassword("unused"); user.setStatus(1); user.setRole(SysUser.ROLE_USER);
        return users.save(user);
    }

    @BeforeEach void setup() {
        admin=user("adm"); requester=user("req"); outsider=user("ext");
        team=teams.createTeam("kube-"+UUID.randomUUID(),"",admin);
        var invitation=teams.inviteMember(team.getId(),requester.getId(),TeamRole.OPERATOR,admin.getId());
        teams.acceptInvitation(invitation.getId(),requester.getId());
        when(api.post(any(),anyString(),any())).thenReturn(json.readTree("{\"status\":{\"userInfo\":{\"username\":\"service\"}}}"));
        when(api.get(any(),contains("?limit="))).thenReturn(json.readTree("{\"items\":[]}"));
        cluster=clusters.save(null,new KubeClusters.Connection("kube","https://cluster.test",team.getId(),List.of("ops"),
            "synthetic-token",null,false,true,true),admin).id();
        live.set(deployment("v1",3,2,false));
        when(api.get(any(),eq(DEPLOYMENT))).thenAnswer(call->live.get());
        when(api.get(any(),eq(DEPLOYMENT+"/scale"))).thenAnswer(call->live.get());
    }

    private JsonNode deployment(String version,int replicas,long generation,boolean ready) {
        int actual=ready?replicas:0;
        return json.valueToTree(Map.of("metadata",Map.of("uid","app","resourceVersion",version,"generation",generation),
            "spec",Map.of("replicas",replicas),"status",Map.of("observedGeneration",generation,
            "replicas",actual,"updatedReplicas",actual,"availableReplicas",actual,"readyReplicas",actual)));
    }

    @Test void jobRequiresNewPermissionAndDistinctReviewerAndVerifiesTheScheduledPod() {
        String image = "registry.test/reports:1.4";
        String jobPath = "/apis/batch/v1/namespaces/ops/jobs";
        var input = new KubeWorkloads.Request("ops","report","Job",image,1,1000,1024,"worker-a","node-1",
                "kubernetes.io/hostname","wk","运行报表","j1");
        clusters.save(cluster,new KubeClusters.Connection("kube","https://cluster.test",team.getId(),List.of("ops"),
                null,null,true,true,true),admin);
        assertEquals(403,assertThrows(BizException.class,()->workloads.submit(cluster,input,requester)).getCode());
        clusters.setPermissions(cluster,List.of(new KubeClusters.Permission("ops",true,true,true,List.of(image))),admin);
        // Older clients omit the image field; connection edits must keep the catalog as well.
        clusters.setPermissions(cluster,List.of(new KubeClusters.Permission("ops",true,true,true)),admin);
        assertEquals(List.of(image),clusters.permissions(cluster,admin).getFirst().allowedImages());
        clusters.save(cluster,new KubeClusters.Connection("kube","https://cluster.test",team.getId(),List.of("ops"),null,null,true,true,true),admin);
        assertEquals(List.of(image),clusters.permissions(cluster,admin).getFirst().allowedImages());
        var node = Map.of("metadata",Map.of("name","worker-a","uid","node-1","labels",Map.of("kubernetes.io/hostname","wk")),
                "status",Map.of("conditions",List.of(Map.of("type","Ready","status","True"))));
        doReturn(json.valueToTree(Map.of("items",List.of(node)))).when(api).get(any(),startsWith("/api/v1/nodes?"));
        var created = new AtomicReference<JsonNode>();
        doAnswer(call -> {
            if(created.get()==null)throw new BizException(404,"尚未创建");
            return created.get();
        }).when(api).get(any(),eq(jobPath+"/report"));
        doAnswer(call -> {
            var resource=(tools.jackson.databind.node.ObjectNode)json.valueToTree(call.getArgument(2,Object.class));
            ((tools.jackson.databind.node.ObjectNode)resource.path("metadata")).put("generation",1).put("uid","job-uid");
            resource.set("status",json.valueToTree(Map.of("succeeded",1)));
            created.set(resource); return resource;
        }).when(api).post(any(),eq(jobPath),any());
        var record = workloads.submit(cluster,input,requester);
        assertEquals("PENDING",record.status());
        assertEquals(record.id(), workloads.submit(cluster,input,requester).id());
        assertEquals(403,assertThrows(BizException.class,()->workloads.approve(cluster,record.id(),requester)).getCode());
        assertEquals("VERIFYING",workloads.approve(cluster,record.id(),admin).status());
        workloads.approve(cluster,record.id(),admin);
        verify(api,times(1)).post(any(),eq(jobPath),any());
        var podSpec=(tools.jackson.databind.node.ObjectNode)created.get().path("spec").path("template").path("spec").deepCopy();
        podSpec.remove(List.of("hostNetwork","hostPID","hostIPC"));
        podSpec.put("nodeName","worker-a");
        var pod=Map.of("metadata",Map.of("name","report-9","uid","pod-uid","namespace","ops","ownerReferences",
                List.of(Map.of("kind","Job","uid","job-uid","controller",true))),"spec",podSpec,"status",Map.of("phase","Succeeded"));
        doReturn(json.valueToTree(Map.of("items",List.of(pod)))).when(api).get(any(),startsWith("/api/v1/namespaces/ops/pods?"));
        var result=workloads.verify(cluster,record.id(),requester);
        assertEquals("SUCCEEDED",result.status());
        assertEquals(1,result.pods().size());
        assertEquals("job-uid",result.resourceUid());
        assertEquals(404,assertThrows(BizException.class,()->workloads.verify(cluster,record.id(),outsider)).getCode());
    }

    private KubeScales.Request request(String key,String version,int base,Long previous) {
        return new KubeScales.Request("ops","web","app",version,base,6,"增加服务容量",key,previous);
    }

    @Test void changedReplicasRequireNewOwnerConfirmationAndVersionCheckedWrite() throws Exception {
        var original=changes.submit(cluster,request("first","v1",3,null),requester);
        assertEquals("PENDING",original.status());
        assertEquals(403,assertThrows(BizException.class,()->changes.approve(cluster,original.id(),requester)).getCode());
        live.set(deployment("v2",4,3,false));
        var conflict=changes.approve(cluster,original.id(),admin);
        assertEquals("CONFLICT",conflict.status()); assertEquals(4,conflict.current());
        assertFalse(conflict.canReapply());
        assertTrue(changes.list(cluster,"ops",requester).getFirst().canReapply());
        assertEquals("CONFLICT",changes.approve(cluster,original.id(),admin).status());
        verify(api,never()).put(any(),anyString(),any());
        var nextRequest=request("second","v2",4,original.id());
        assertEquals(409,assertThrows(BizException.class,()->changes.submit(cluster,nextRequest,admin)).getCode());
        var next=changes.submit(cluster,nextRequest,requester);
        assertEquals(original.id(),next.previousId());
        assertEquals(next.id(),changes.submit(cluster,nextRequest,requester).id());
        var started=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var one=executor.submit(()->{started.await(); return changes.approve(cluster,next.id(),admin);});
            var two=executor.submit(()->{started.await(); return changes.approve(cluster,next.id(),admin);});
            started.countDown();
            for(var f:List.of(one,two)) assertTrue(List.of("EXECUTING","VERIFYING").contains(f.get(15, TimeUnit.SECONDS).status()));
        }
        verify(api,times(1)).put(any(),eq(DEPLOYMENT+"/scale"),eq(Map.of("apiVersion","autoscaling/v1","kind","Scale",
            "metadata",Map.of("name","web","namespace","ops","uid","app","resourceVersion","v2"),"spec",Map.of("replicas",6))));
        live.set(deployment("v3",6,4,false));
        assertEquals("VERIFYING",changes.verify(cluster,next.id(),requester).status());
        live.set(deployment("v4",6,4,true));
        assertEquals("SUCCEEDED",changes.verify(cluster,next.id(),requester).status());
    }

    @Test void revokedRequesterOrMissingWorkloadIsNeverExecuted() {
        var stale=changes.submit(cluster,request("missing","v1",3,null),requester);
        when(api.get(any(),eq(DEPLOYMENT))).thenThrow(new BizException(404,"资源已移除"));
        assertEquals("CONFLICT",changes.approve(cluster,stale.id(),admin).status());
        doAnswer(call->live.get()).when(api).get(any(),eq(DEPLOYMENT));
        var revoked=changes.submit(cluster,request("revoked","v1",3,stale.id()),requester);
        var member=members.findByTeamIdAndUserId(team.getId(),requester.getId()).orElseThrow();
        member.setRole(TeamRole.READONLY); members.save(member);
        assertEquals("FAILED",changes.approve(cluster,revoked.id(),admin).status());
        verify(api,never()).put(any(),anyString(),any());
    }

    @Test void acceptedWriteWithLostResponseIsReconciledWithoutReplay() {
        var original=changes.submit(cluster,request("uncertain","v1",3,null),requester);
        when(api.put(any(),eq(DEPLOYMENT+"/scale"),any())).thenThrow(new BizException(502,"未收到集群应答"));
        assertEquals("UNKNOWN",changes.approve(cluster,original.id(),admin).status());
        assertEquals("UNKNOWN",changes.approve(cluster,original.id(),admin).status());
        assertEquals(409,assertThrows(BizException.class,()->changes.submit(cluster,request("new","v1",3,null),requester)).getCode());
        live.set(deployment("v2",6,3,true));
        assertEquals("SUCCEEDED",changes.verify(cluster,original.id(),requester).status());
        verify(api,times(1)).put(any(),eq(DEPLOYMENT+"/scale"),any());
    }

    @Test void expiredApprovalCannotExecuteOrBlockANewApplication() {
        var first=changes.submit(cluster,request("expired","v1",3,null),requester);
        var row=scaleRows.findById(first.id()).orElseThrow();
        row.createdAt=Instant.now().minus(KubeScales.APPROVAL_TTL).minusSeconds(1);
        scaleRows.saveAndFlush(row);
        var summary=changes.list(cluster,"ops",admin).getFirst();
        assertFalse(summary.canApprove()); assertEquals("EXPIRED",summary.status());
        assertEquals("EXPIRED",changes.approve(cluster,first.id(),admin).status());
        assertEquals("PENDING",changes.submit(cluster,request("again","v1",3,null),requester).status());
        verify(api,never()).put(any(),anyString(),any());
    }

    @Test void versionConflictDuringWriteReReadsTheNewReplicaCount() {
        var original=changes.submit(cluster,request("raced","v1",3,null),requester);
        when(api.put(any(),eq(DEPLOYMENT+"/scale"),any())).thenAnswer(call->{
            live.set(deployment("v2",5,3,false));
            throw new BizException(409,"资源版本已变化");
        });
        var conflict=changes.approve(cluster,original.id(),admin);
        assertEquals("CONFLICT",conflict.status());
        assertEquals(5,conflict.current());
        assertFalse(conflict.canApprove());
        assertEquals("CONFLICT",changes.approve(cluster,original.id(),admin).status());
        verify(api,times(1)).put(any(),eq(DEPLOYMENT+"/scale"),any());
    }

    @Test void approvingAccountIsCheckedAgainBeforeDispatch() {
        var pending=changes.submit(cluster,request("reviewer","v1",3,null),requester);
        when(api.get(any(),contains("horizontalpodautoscalers"))).thenAnswer(call->{
            admin.setStatus(0);
            users.save(admin);
            return json.readTree("{\"items\":[]}");
        });
        var result=changes.approve(cluster,pending.id(),admin);
        assertEquals("FAILED",result.status());
        verify(api,never()).put(any(),anyString(),any());
    }

    @Test void logPreviewAndStoredEvidenceRespectObjectOwnerAndCurrentScope() {
        var pod=json.readTree("""
            {"metadata":{"name":"backend","namespace":"ops","uid":"pod","resourceVersion":"1",
              "ownerReferences":[{"uid":"app","kind":"StatefulSet","controller":true}]},
             "spec":{"containers":[{"name":"server","env":[{"name":"TOKEN","value":"never-export-env"}]}]}}
            """);
        when(api.get(any(),eq(POD))).thenReturn(pod);
        when(api.get(any(),eq("/apis/apps/v1/namespaces/ops/statefulsets/web"))).thenAnswer(call->live.get());
        when(api.log(any(),anyString())).thenReturn("2026-01-01T13:00:00Z token=private-test-value\n");
        var incident=cases.open(cluster,new KubeEvidenceService.OpenCase("ops","web","statefulsets","app",Instant.EPOCH,"diag"),requester);
        var preview=resources.logs(cluster,"ops","backend","pod","server",false,requester);
        assertFalse(preview.text().contains("private-test-value"));
        var log=new KubeEvidenceService.AddEvidence("log","backend","pod","server",false,1,1,preview.snapshotHash());
        assertEquals(1,cases.append(cluster,incident.id(),log,requester).entries().size());
        assertEquals(1,cases.access(cluster,incident.id(),requester).evidenceIds().size());
        assertEquals(1,cases.append(cluster,incident.id(),log,requester).entries().size());
        assertFalse(KubeResources.project("pods",pod).toString().contains("never-export-env"));
        assertThrows(BizException.class,()->cases.forDiagnosis(cluster,incident.id(),outsider));
        assertThrows(BizException.class,()->cases.forDiagnosis(cluster,incident.id(),admin));
        clusters.setPermissions(cluster,List.of(new KubeClusters.Permission("ops",true,false)),admin);
        assertTrue(cases.forDiagnosis(cluster,incident.id(),requester).entries().isEmpty());
        assertTrue(cases.access(cluster,incident.id(),requester).evidenceIds().isEmpty());
        assertThrows(BizException.class,()->cases.append(cluster,incident.id(),log,requester));
        assertThrows(BizException.class,()->resources.logs(cluster,"ops","backend","pod","server",false,requester));
        verify(api,times(1)).log(any(),anyString());
    }
}
