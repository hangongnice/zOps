package com.aiops.k8s;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

@Service
public class KubeEvidenceService {
    public record OpenCase(String namespace,String name,String kind,String uid,Instant windowStart,String requestId){}
    public record AddEvidence(String kind,String name,String uid,String container,boolean previous,Integer lineStart,Integer lineEnd,String snapshotHash){}
    public record Entry(Long id,String kind,String name,String uid,String source,Instant sampledAt,String text){}
    public record CaseView(Long id,Long clusterId,String namespace,String name,String kind,String uid,Instant windowStart,Long sessionId,List<Entry> entries){}
    public record CaseAccess(String namespace,String name,String uid,Long sessionId,List<Long> evidenceIds){}
    private final KubeClusters clusters;
    private final KubeResources resources;
    private final KubeStore.Cases cases;
    private final KubeStore.Proofs proofs;
    private final SessionRepositories.SessionRepo sessions;
    private final ObjectMapper json;
    private final com.aiops.agent.SessionEventService events;
    public KubeEvidenceService(KubeClusters clusters,KubeResources resources,KubeStore.Cases cases,KubeStore.Proofs proofs,
                               SessionRepositories.SessionRepo sessions,ObjectMapper json,com.aiops.agent.SessionEventService events){
        this.clusters=clusters;this.resources=resources;this.cases=cases;this.proofs=proofs;this.sessions=sessions;this.json=json;this.events=events;
    }
    static String hash(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private KubeStore.Incident require(KubeStore.Cluster c,long id,SysUser actor){
        var incident=cases.findById(id).filter(x->x.clusterId.equals(c.id)&&x.actorId.equals(actor.getId())&&x.binding==c.binding)
            .orElseThrow(()->new BizException(404,"排查会话不存在或不可见"));
        clusters.permission(c,incident.namespace);return incident;
    }
    private CaseView view(KubeStore.Cluster c,KubeStore.Incident i,boolean includeEntries){
        var entries=includeEntries?proofs.findByCaseIdOrderByIdAsc(i.id).stream().filter(p->!p.kind.equals("log")||clusters.canLog(c,i.namespace))
            .map(p->new Entry(p.id,p.kind,p.name,p.uid,p.sourceLabel,p.sampledAt,p.evidenceText)).toList():List.<Entry>of();
        return new CaseView(i.id,i.clusterId,i.namespace,i.name,i.kind,i.uid,i.windowStart,i.sessionId,entries);
    }
    public List<CaseView> list(long id,String ns,SysUser u){
        var c=clusters.require(id,u,false);clusters.permission(c,ns);
        return cases.findTop100ByClusterIdAndNamespaceAndActorIdAndBindingOrderByIdDesc(id,ns,u.getId(),c.binding).stream().map(i->view(c,i,false)).toList();
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.support.TransactionTemplate tx;

    public CaseView open(long id,OpenCase in,SysUser actor){
        var c=clusters.require(id,actor,false);clusters.permission(c,in.namespace);
        KubeApi.check(in.requestId,KubeApi.ID,"请求标识");
        if(in.requestId.length()>80||in.windowStart==null||in.windowStart.isAfter(Instant.now().plusSeconds(30))||
            in.kind==null||!List.of("deployments","daemonsets","statefulsets","jobs").contains(in.kind))throw new BizException(400,"请选择工作负载及有效的故障开始时间");
        KubeResources.match(resources.raw(c,in.kind,in.namespace,in.name),in.uid);
        return tx.execute(unused -> {
        clusters.unchanged(c,actor);
        var old=cases.findByClusterIdAndActorIdAndRequestKey(id,actor.getId(),in.requestId);
        Instant start=in.windowStart.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        if(old.isPresent()){
            var x=old.get();if(!x.uid.equals(in.uid)||!x.kind.equals(in.kind)||!x.name.equals(in.name)||!x.namespace.equals(in.namespace)||!x.windowStart.equals(start)||x.binding!=c.binding)
                throw new BizException(409,"此请求标识已用于其他排查，请重新打开目标");
            return view(c,x,true);
        }
        var same=cases.findFirstByClusterIdAndNamespaceAndActorIdAndBindingAndUidAndWindowStart(id,in.namespace,actor.getId(),c.binding,in.uid,start);
        if(same.isPresent())return view(c,same.get(),true);
        var i=new KubeStore.Incident();i.clusterId=id;i.binding=c.binding;i.actorId=actor.getId();i.requestKey=in.requestId;i.namespace=in.namespace;
        i.name=in.name;i.kind=in.kind;i.uid=in.uid;i.windowStart=start;return view(c,cases.save(i),true);
        });
    }
    public CaseView forDiagnosis(long clusterId,long caseId,SysUser actor){var c=clusters.require(clusterId,actor,false);return view(c,require(c,caseId,actor),true);}
    @Transactional(readOnly=true)
    public CaseAccess access(long clusterId,long caseId,SysUser actor) {
        var c=clusters.require(clusterId,actor,false);
        var i=require(c,caseId,actor);
        return new CaseAccess(i.namespace,i.name,i.uid,i.sessionId,proofs.visibleIds(i.id,clusters.canLog(c,i.namespace)));
    }
    public Optional<CaseView> forSession(long sessionId,SysUser actor){
        return cases.findBySessionId(sessionId).map(i->forDiagnosis(i.clusterId,i.id,actor));
    }
    public List<Long> boundSessions(SysUser actor) { return cases.boundSessions(actor.getId()); }
    @Transactional public void bindSession(long clusterId,long caseId,SysUser actor,long sessionId,Long expectedOldSessionId){
        var c=clusters.require(clusterId,actor,true);var i=require(c,caseId,actor);
        if(!Objects.equals(i.sessionId,expectedOldSessionId))throw new BizException(409,"该排查的会话已变更，请刷新后重试");
        var session=sessions.findById(sessionId).filter(s->actor.getUsername().equals(s.getCreatedBy())&&"MATERIAL".equals(s.getTaskMode())&&s.getHostId()==null&&s.getGroupId()==null)
            .orElseThrow(()->new BizException(403,"只能绑定当前账号的材料诊断会话"));
        var source=events.materialSource(sessionId);
        if(source==null||!"k8s".equals(source.kind())||!Objects.equals(source.clusterId(),clusterId)||!Objects.equals(source.caseId(),caseId)
            ||!i.uid.equals(source.uid())||!i.namespace.equals(source.namespace())||!i.name.equals(source.name()))throw new BizException(403,"此会话的材料来源与当前排查不一致");
        if(cases.findBySessionId(session.getId()).filter(x->!x.id.equals(i.id)).isPresent())throw new BizException(409,"此会话已绑定其他资源");
        i.sessionId=sessionId;cases.save(i);
    }
    private boolean owned(KubeStore.Cluster c,KubeStore.Incident i,JsonNode p){
        if(KubeResources.controlled(p,i.uid))return true;
        if(!i.kind.equals("deployments"))return false;
        for(var ref:KubeResources.meta(p).path("ownerReferences"))if(ref.path("controller").asBoolean(false)&&"ReplicaSet".equals(KubeResources.val(ref,"kind"))){
            var rs=resources.raw(c,"replicasets",i.namespace,KubeResources.val(ref,"name"));KubeResources.match(rs,KubeResources.val(ref,"uid"));return KubeResources.controlled(rs,i.uid);}
        return false;
    }
    private void requireOwner(KubeStore.Cluster c,KubeStore.Incident i,JsonNode p){
        if(!owned(c,i,p))throw new BizException(409,"该证据不属于当前工作负载，请返回对应对象继续排查");
    }
    public CaseView append(long cid,long caseId,AddEvidence in,SysUser actor){
        var c=clusters.require(cid,actor,false);var i=require(c,caseId,actor);KubeResources.match(resources.raw(c,i.kind,i.namespace,i.name),i.uid);
        KubeApi.check(in.uid,KubeApi.ID,"证据对象 UID");KubeApi.check(in.name,KubeApi.RESOURCE_NAME,"证据对象名称");
        if(in.kind==null)throw new BizException(400,"请选择证据类型");
        var e=new KubeStore.Evidence();e.caseId=i.id;e.kind=in.kind;e.uid=in.uid;e.name=in.name;e.sampledAt=Instant.now();
        switch(in.kind){
            case "pod","log" -> {
                var p=resources.raw(c,"pods",i.namespace,in.name);KubeResources.match(p,in.uid);requireOwner(c,i,p);
                if(in.kind.equals("pod")){
                    var doc=KubeResources.project("pods",p);
                    e.evidenceText=json.writeValueAsString(Map.of("pod",in.name,"spec",doc.get("spec"),"status",doc.get("status")));
                    e.sourceLabel=in.name+" · Pod 状态";
                }else{
                    if(in.lineStart==null||in.lineEnd==null||in.lineStart<1||in.lineEnd<in.lineStart||in.lineEnd-in.lineStart>=30||in.lineEnd>200)
                        throw new BizException(400,"请选择有效的日志范围，每次最多 30 行");
                    var log=resources.selectedLog(c,i.namespace,in.name,in.uid,in.container,in.previous,in.snapshotHash);
                    var lines=log.text().lines().toList();if(in.lineEnd>lines.size())throw new BizException(400,"选区超出日志行数");
                    for(String line:lines.subList(in.lineStart-1,in.lineEnd)){
                        int end=line.indexOf(' ');if(end<1)throw new BizException(409,"日志缺少可核验的时间戳");
                        inWindow(line.substring(0,end),i.windowStart);
                    }
                    e.sampledAt=log.sampledAt();
                    e.evidenceText=String.join("\n",lines.subList(in.lineStart-1,in.lineEnd));
                    e.sourceLabel=in.name+" / "+in.container+(in.previous?" · 上一次实例":" · 当前实例")+" · 第 "+in.lineStart+"–"+in.lineEnd+" 行";
                }
            }
            case "event" -> {
                var event=resources.raw(c,"events",i.namespace,in.name);KubeResources.match(event,in.uid);
                String time=java.util.stream.Stream.of(event.path("series").path("lastObservedTime"),event.path("lastTimestamp"),
                    event.path("eventTime"),KubeResources.meta(event).path("creationTimestamp")).map(n->n.asString("")).filter(v->!v.isBlank()).findFirst().orElse("");
                inWindow(time,i.windowStart);
                var involved=event.path("involvedObject");String uid=KubeResources.val(involved,"uid");
                if(!i.namespace.equals(KubeResources.val(involved,"namespace")))throw new BizException(409,"事件命名空间不一致");
                if(!uid.equals(i.uid)){
                    String targetKind=switch(KubeResources.val(involved,"kind")){case "Pod"->"pods";case "ReplicaSet"->"replicasets";default->throw new BizException(409,"事件不属于该工作负载");};
                    var subject=resources.raw(c,targetKind,i.namespace,KubeResources.val(involved,"name"));KubeResources.match(subject,uid);requireOwner(c,i,subject);
                }
                e.evidenceText=json.writeValueAsString(KubeResources.project("events",event));e.sourceLabel=in.name+" · "+KubeResources.val(event,"reason");
            }
            default -> throw new BizException(400,"不支持的证据类型");
        }
        e.evidenceText=AuditQueryService.redactOnly(e.evidenceText);
        if(e.evidenceText.length()>12000)throw new BizException(413,"这份证据过长，请缩小范围");
        e.fingerprint=hash(e.kind+"\n"+e.uid+"\n"+e.sourceLabel+"\n"+e.evidenceText);
        return tx.execute(unused -> {
        var current = clusters.unchanged(c,actor);
        require(current,caseId,actor);
        if(!proofs.existsByCaseIdAndFingerprint(i.id,e.fingerprint)){
            if(proofs.countByCaseId(i.id)>=50)throw new BizException(409,"本次排查已收集 50 份证据，请移除无关材料");
            proofs.save(e);
        }
        return view(c,i,true);
        });
    }
    private static void inWindow(String source,Instant start){
        try{
            if(Instant.parse(source).isBefore(start))throw new BizException(409,"此证据早于故障开始时间，请选择对应时间段内的记录");
        }catch(java.time.format.DateTimeParseException e){throw new BizException(409,"缺少可核验的记录时间，请刷新后重新选择");}
    }
    @Transactional public CaseView remove(long cid,long caseId,long eid,SysUser actor){
        var c=clusters.require(cid,actor,true);var i=require(c,caseId,actor);var p=proofs.findById(eid).filter(x->x.caseId.equals(i.id)).orElseThrow(()->new BizException(404,"证据不存在"));
        if(p.kind.equals("log")&&!clusters.canLog(c,i.namespace))throw new BizException(403,"当前无日志访问权限");
        proofs.delete(p);return view(c,i,true);
    }
}
