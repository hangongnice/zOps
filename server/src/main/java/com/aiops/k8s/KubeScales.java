package com.aiops.k8s;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamRole;
import com.aiops.user.SysUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Service
public class KubeScales {
    public record Request(String namespace,String name,String uid,String resourceVersion,Integer base,Integer desired,
                          String reason,String requestId,Long previousId) {}
    public record View(Long id,String namespace,String name,String uid,String resourceVersion,int base,int desired,Integer current,
                       String reason,String status,String operator,String approver,Long previousId,Instant createdAt,String detail,
                       boolean canApprove,boolean canCancel,boolean canReapply,Instant expiresAt) {}
    static final java.time.Duration APPROVAL_TTL = java.time.Duration.ofHours(24);
    private static final List<String> ACTIVE=List.of("PENDING","EXECUTING","VERIFYING","UNKNOWN");
    private final KubeStore.Scales scales;
    private final KubeClusters clusters;
    private final KubeResources resources;
    private final KubeApi api;
    private final ManagedExecutor managed;
    private final AuditQueryService audit;
    private final UserRepositories.UserRepo users;
    private final TransactionTemplate tx;

    public KubeScales(KubeStore.Scales scales,KubeClusters clusters,KubeResources resources,KubeApi api,ManagedExecutor managed,
                      AuditQueryService audit,UserRepositories.UserRepo users,TransactionTemplate tx){
        this.scales=scales;this.clusters=clusters;this.resources=resources;this.api=api;this.managed=managed;
        this.audit=audit;this.users=users;this.tx=tx;
    }
    private KubeStore.Scale find(KubeStore.Cluster c,long id){
        var s=scales.findById(id).filter(x->x.clusterId.equals(c.id)&&x.binding==c.binding)
            .orElseThrow(()->new BizException(404,"变更申请不存在"));
        clusters.permission(c,s.namespace);
        return s;
    }
    private boolean canApprove(KubeStore.Cluster c,KubeStore.Scale s,SysUser actor){
        if(!managed.isEnabled()||!"PENDING".equals(s.status)||!clusters.canScale(c,actor,s.namespace))return false;
        return c.teamId==null?s.actorId.equals(actor.getId()):!s.actorId.equals(actor.getId())&&clusters.role(c,actor)==TeamRole.ADMIN;
    }
    private boolean canCancel(KubeStore.Cluster c,KubeStore.Scale s,SysUser actor){
        return List.of("PENDING","UNKNOWN").contains(s.status)&&(s.actorId.equals(actor.getId())||clusters.role(c,actor)==TeamRole.ADMIN);
    }
    private View view(KubeStore.Cluster c,KubeStore.Scale s,SysUser actor){
        var expiresAt=s.createdAt.plus(APPROVAL_TTL);
        boolean expired="PENDING".equals(s.status)&&!expiresAt.isAfter(Instant.now());
        return new View(s.id,s.namespace,s.name,s.uid,s.resourceVersion,s.originalReplicas,s.desired,s.observedReplicas,s.reason,expired?"EXPIRED":s.status,
            s.operatorName,s.approver,s.previousId,s.createdAt,expired?"已超过 24 小时审批期限，请按当前状态重新申请":s.detail,
            !expired&&canApprove(c,s,actor),!expired&&canCancel(c,s,actor),
            "CONFLICT".equals(s.status)&&s.actorId.equals(actor.getId())&&managed.isEnabled()&&clusters.canScale(c,actor,s.namespace),expiresAt);
    }
    private void writable(KubeStore.Cluster c,String ns,SysUser actor){
        if(!managed.isEnabled())throw new BizException(403,"此实例未启用托管操作");
        if(!clusters.canScale(c,actor,ns))throw new BizException(403,"当前账号没有此命名空间的扩缩容权限");
    }
    public List<View> list(long cid,String ns,SysUser actor){
        var c=clusters.require(cid,actor,false);clusters.permission(c,ns);
        return scales.findTop100ByClusterIdAndNamespaceOrderByIdDesc(cid,ns).stream().filter(s->s.binding==c.binding).map(s->view(c,s,actor)).toList();
    }
    private void record(KubeStore.Cluster c,KubeStore.Scale s,String status,String detail,SysUser actor){
        if (s.id != null && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            tx.executeWithoutResult(unused -> {
                var locked = clusters.unchanged(c,actor);
                var latest = find(locked,s.id);
                if (!latest.status.equals(s.status) || !latest.resourceVersion.equals(s.resourceVersion))
                    throw new BizException(409,"变更状态已更新，请重新读取");
                if ("EXECUTING".equals(status) && !canApprove(locked,latest,actor))
                    throw new BizException(403,"当前账号无法审批此变更");
                record(locked,s,status,detail,actor);
            });
            return;
        }
        s.status=status;s.detail=detail;scales.saveAndFlush(s);
        String command="K8s 集群 #"+c.id+" 申请 #"+s.id+" "+s.namespace+"/Deployment/"+s.name+" "+s.originalReplicas+" → "+s.desired+" ["+status+"]";
        boolean ok=!List.of("CONFLICT","FAILED","UNKNOWN").contains(status);
        audit.recordWithTeam(null,c.teamId,actor.getUsername(),command,"K8S",ok,ok?null:detail,null,detail,null,0);
    }
    private boolean same(KubeStore.Scale old,Request in){
        return old.namespace.equals(in.namespace)&&old.name.equals(in.name)&&old.uid.equals(in.uid)&&old.resourceVersion.equals(in.resourceVersion)
            &&old.originalReplicas==in.base&&old.desired==in.desired&&old.reason.equals(in.reason.strip())&&Objects.equals(old.previousId,in.previousId);
    }
    private static void validate(Request in){
        KubeApi.check(in.namespace,KubeApi.LABEL,"命名空间");KubeApi.check(in.name,KubeApi.RESOURCE_NAME,"工作负载名称");
        KubeApi.check(in.uid,KubeApi.ID,"资源 UID");KubeApi.check(in.resourceVersion,KubeApi.ID,"资源版本");KubeApi.check(in.requestId,KubeApi.ID,"请求标识");
        if(in.requestId.length()>80||in.reason==null||in.reason.isBlank()||in.reason.strip().length()>320)
            throw new BizException(400,"请填写 1 至 320 字的变更原因及有效请求标识");
        if(in.desired==null||in.base==null||in.base<0||in.desired<1||in.desired>12||in.base.equals(in.desired))
            throw new BizException(400,"目标副本数应为 1 至 12 且不同于原副本数");
    }
    public View submit(long cid,Request in,SysUser actor){
        validate(in);
        var before=clusters.require(cid,actor,false);
        writable(before,in.namespace,actor);
        var previousRequest=scales.findByClusterIdAndActorIdAndRequestKey(cid,actor.getId(),in.requestId);
        var live=previousRequest.isPresent() ? null : resources.raw(before,"deployments",in.namespace,in.name);
        if(live!=null) {
            var probe=new KubeStore.Scale();
            probe.namespace=in.namespace;probe.name=in.name;probe.uid=in.uid;
            probe.resourceVersion=in.resourceVersion;probe.originalReplicas=in.base;
            if(unchanged(probe,live)) requireManualScale(before,probe);
        }
        var result=tx.execute(t->{
            var c=clusters.unchanged(before,actor);writable(c,in.namespace,actor);
            scales.expirePending(cid,Instant.now().minus(APPROVAL_TTL));
            var existing=scales.findByClusterIdAndActorIdAndRequestKey(cid,actor.getId(),in.requestId);
            if(existing.isPresent()){
                var s=existing.get();if(s.binding!=c.binding||!same(s,in))throw new BizException(409,"此请求标识已用于另一项变更");
                return view(c,s,actor);
            }
            if(in.previousId!=null){
                var previous=find(c,in.previousId);
                if(!"CONFLICT".equals(previous.status)||!previous.actorId.equals(actor.getId())||!previous.uid.equals(in.uid)||!previous.name.equals(in.name)
                    ||!previous.namespace.equals(in.namespace))throw new BizException(409,"只能根据本人在同一资源上的冲突记录重新提交");
            }
            if(scales.existsByClusterIdAndNamespaceAndUidAndStatusIn(cid,in.namespace,in.uid,ACTIVE))throw new BizException(409,"该工作负载已有未结束的申请");
            var s=new KubeStore.Scale();s.clusterId=cid;s.actorId=actor.getId();s.binding=c.binding;s.requestKey=in.requestId;s.namespace=in.namespace;
            s.name=in.name;s.uid=in.uid;s.resourceVersion=in.resourceVersion;s.originalReplicas=in.base;s.desired=in.desired;s.reason=in.reason.strip();
            s.operatorName=actor.getUsername();s.previousId=in.previousId;
            if(live==null)throw new BizException(409,"原变更已移除，请刷新");
            if(unchanged(s,live)){
                record(c,s,"PENDING",c.teamId==null?"已记录变更，等待执行":"等待另一名本组组长审批",actor);
            }else record(c,s,"CONFLICT","工作负载已变化，请核对当前副本数并重新提交",actor);
            return view(c,s,actor);
        });
        return result.canApprove()?approve(cid,result.id(),actor):result;
    }
    private boolean unchanged(KubeStore.Scale s,JsonNode live){
        s.observedReplicas=live.path("spec").path("replicas").asInt(-1);
        var meta=KubeResources.meta(live);
        return s.uid.equals(KubeResources.val(meta,"uid"))&&s.resourceVersion.equals(KubeResources.val(meta,"resourceVersion"))&&s.observedReplicas==s.originalReplicas;
    }
    private void requireManualScale(KubeStore.Cluster c,KubeStore.Scale s){
        for(var h:resources.rawList(c,"horizontalpodautoscalers",s.namespace)){
            var ref=h.path("spec").path("scaleTargetRef");
            if("Deployment".equals(KubeResources.val(ref,"kind"))&&s.name.equals(KubeResources.val(ref,"name")))
                throw new BizException(409,"此工作负载由自动扩缩容策略管理，请在对应策略中调整");
        }
    }
    public View approve(long cid,long sid,SysUser actor){
        boolean claimed=claim(cid,sid,actor);
        if(!claimed)return current(cid,sid,actor);
        // Persist the claim before contacting Kubernetes. The version precondition makes stale approvals harmless.
        var c=clusters.require(cid,actor,false);var s=find(c,sid);
        if(!"EXECUTING".equals(s.status))return view(c,s,actor);
        boolean sent=false;
        try{
            var reviewer=users.findById(actor.getId()).filter(u->Objects.equals(u.getStatus(),1))
                .orElseThrow(()->new BizException(403,"审批账号已停用，本次申请已停止"));
            writable(c,s.namespace,reviewer);
            var requester=users.findById(s.actorId).filter(u->Objects.equals(u.getStatus(),1))
                .orElseThrow(()->new BizException(403,"申请账号已失效"));
            writable(c,s.namespace,requester);
            if(c.teamId!=null&&clusters.role(c,reviewer)!=TeamRole.ADMIN)throw new BizException(403,"审批权限已变更");
            requireManualScale(c,s);
            String path=KubeApi.path("deployments",s.namespace,s.name)+"/scale";
            var scale=api.get(c,path);
            if(!unchanged(s,scale)){record(c,s,"CONFLICT","提交前副本数或版本已变化，请重新确认",actor);return view(c,s,actor);}
            var body=Map.of("apiVersion","autoscaling/v1","kind","Scale","metadata",Map.of("name",s.name,"namespace",s.namespace,
                "uid",s.uid,"resourceVersion",s.resourceVersion),"spec",Map.of("replicas",s.desired));
            sent=true;
            api.put(c,path,body);
        }catch(RuntimeException ex){
            boolean uncertain=sent&&(!(ex instanceof BizException b)||b.getCode()>=500||b.getCode()==413);
            boolean conflict=ex instanceof BizException b&&(b.getCode()==409||b.getCode()==404);
            if(conflict)try{s.observedReplicas=resources.raw(c,"deployments",s.namespace,s.name).path("spec").path("replicas").asInt(-1);}catch(RuntimeException unavailable){s.observedReplicas=null;}
            String status=uncertain?"UNKNOWN":conflict?"CONFLICT":"FAILED";
            String detail=uncertain?"集群响应中断，变更结果待核对，请先查看实际状态":ex instanceof BizException?ex.getMessage():"读取集群状态失败，请重新检查接入";
            record(c,s,status,detail,actor);return view(c,s,actor);
        }
        record(c,s,"VERIFYING","集群已接受变更，等待控制器确认副本就绪",actor);return view(c,s,actor);
    }
    private boolean claim(long cid, long sid, SysUser actor) {
        var c=clusters.require(cid,actor,false);
        tx.executeWithoutResult(t -> scales.expirePending(cid, Instant.now().minus(APPROVAL_TTL)));
        var s=find(c,sid);
        if(!"PENDING".equals(s.status))return false;
        if(!canApprove(c,s,actor))throw new BizException(403,"请由有权审批的其他组长确认此变更");
        var requester=users.findById(s.actorId).filter(u->Objects.equals(u.getStatus(),1));
        if(requester.isEmpty()||!clusters.canScale(c,requester.get(),s.namespace)){
            record(c,s,"FAILED","申请账号或其副本调整权限已失效，本次申请已停止",actor);
            return false;
        }
        JsonNode live;
        try {
            live=resources.raw(c,"deployments",s.namespace,s.name);
        } catch(BizException e) {
            if(e.getCode()!=404)throw e;
            s.observedReplicas=null;
            record(c,s,"CONFLICT","目标资源已移除，请核对当前工作负载",actor);
            return false;
        }
        if(!unchanged(s,live)){record(c,s,"CONFLICT","审批期间资源已变化，请查看当前状态并重新确认",actor);return false;}
        try { requireManualScale(c,s); }
        catch(BizException e) {
            if(e.getCode()!=409)throw e;
            record(c,s,"CONFLICT",e.getMessage(),actor);
            return false;
        }
        long generation=KubeResources.meta(live).path("generation").asLong(-1);
        if(generation<1)throw new BizException(502,"集群缺少工作负载的版本信息");
        if(!s.createdAt.plus(APPROVAL_TTL).isAfter(Instant.now())){
            record(c,s,"EXPIRED","已超过审批期限，请按当前状态重新申请",actor);
            return false;
        }
        return Boolean.TRUE.equals(tx.execute(t -> {
            var locked = clusters.unchanged(c,actor);
            var pending = find(locked,sid);
            if(!"PENDING".equals(pending.status)) return false;
            if (!canApprove(locked,pending,actor) || !pending.resourceVersion.equals(s.resourceVersion))
                throw new BizException(409,"审批权限或资源版本已变化");
            pending.approver=actor.getUsername();
            pending.acceptedAt=Instant.now();
            pending.acceptedGeneration=generation+1;
            pending.observedReplicas=s.observedReplicas;
            record(locked,pending,"EXECUTING","正在向集群提交已确认的目标副本数",actor);
            return true;
        }));
    }
    private View current(long cid,long sid,SysUser actor){
        var c=clusters.require(cid,actor,false);return view(c,find(c,sid),actor);
    }
    public View verify(long cid,long sid,SysUser actor){
        var c=clusters.require(cid,actor,false);var s=find(c,sid);
        if(!List.of("VERIFYING","EXECUTING","UNKNOWN").contains(s.status))return view(c,s,actor);
        if("EXECUTING".equals(s.status)&&s.acceptedAt.plusSeconds(60).isAfter(Instant.now()))return view(c,s,actor);
        JsonNode d;
        try{d=resources.raw(c,"deployments",s.namespace,s.name);}
        catch(BizException e){if(e.getCode()!=404)throw e;s.observedReplicas=null;record(c,s,"CONFLICT","工作负载已被移除，请核对当前对象",actor);return view(c,s,actor);}
        var meta=KubeResources.meta(d);var state=d.path("status");long generation=meta.path("generation").asLong(-1);
        s.observedReplicas=d.path("spec").path("replicas").asInt(-1);
        if(!s.uid.equals(KubeResources.val(meta,"uid"))||generation>s.acceptedGeneration){
            record(c,s,"CONFLICT","对象已重建或出现后续变更，请核对当前状态",actor);
        }else if(generation==s.acceptedGeneration&&s.observedReplicas==s.desired&&state.path("observedGeneration").asLong(-1)>=generation
            &&state.path("updatedReplicas").asInt(0)==s.desired&&state.path("readyReplicas").asInt(0)==s.desired
            &&state.path("availableReplicas").asInt(0)==s.desired&&state.path("replicas").asInt(0)==s.desired){
            record(c,s,"SUCCEEDED","已核实目标版本的全部副本就绪且可用",actor);
        }else if(!"UNKNOWN".equals(s.status)&&s.acceptedAt.plusSeconds(300).isBefore(Instant.now())){
            record(c,s,"UNKNOWN","尚未核实全部副本就绪，可继续核实或结束跟踪",actor);
        }
        return view(c,s,actor);
    }
    public View cancel(long cid,long sid,SysUser actor){
        return tx.execute(t->{
            var c=clusters.require(cid,actor,true);
            scales.expirePending(cid,Instant.now().minus(APPROVAL_TTL));
            var s=find(c,sid);
            if("CANCELLED".equals(s.status)||"EXPIRED".equals(s.status))return view(c,s,actor);
            if(!canCancel(c,s,actor))throw new BizException(403,"当前申请不可撤销");
            boolean unknown="UNKNOWN".equals(s.status);
            record(c,s,unknown?"CLOSED":"CANCELLED",unknown?"已结束跟踪，集群变更结果仍未确认":"已撤销待审批申请",actor);return view(c,s,actor);
        });
    }
}
