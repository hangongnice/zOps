package com.aiops.k8s;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

@Service
public class KubeResources {
    private final KubeClusters clusters;
    private final KubeApi api;
    // An active pod may write more lines between preview and selection. Keep a short, bounded
    // cache of the redacted preview. On another application replica, verify by reading again.
    private record Snapshot(Long cluster,long version,String namespace,String pod,String uid,String container,boolean previous,String hash) {}
    private final Map<Snapshot,LogView> previews=new LinkedHashMap<>();
    public KubeResources(KubeClusters clusters,KubeApi api){this.clusters=clusters;this.api=api;}
    public record ResourceList(List<Map<String,Object>> items){}
    public record LogView(String text, Instant sampledAt,String resourceVersion,String snapshotHash){}
    static String val(JsonNode n,String field){return n.path(field).asString("");}
    static JsonNode meta(JsonNode n){return n.path("metadata");}
    static void match(JsonNode doc,String uid){KubeApi.check(uid,KubeApi.ID,"资源 UID");
        if(!uid.equals(val(meta(doc),"uid")))throw new BizException(409,"对象已重新创建，请刷新后选择当前资源");}
    static boolean controlled(JsonNode child,String uid){for(var ref:meta(child).path("ownerReferences"))
        if(ref.path("controller").asBoolean(false)&&uid.equals(val(ref,"uid")))return true;return false;}
    static Map<String,Object> fields(JsonNode n,String... keys){
        Map<String,Object> m=new LinkedHashMap<>();
        for(String k:keys)if(n.has(k)&&!n.path(k).isNull())m.put(k,n.get(k));return m;
    }
    private static List<Map<String,Object>> maps(JsonNode n,Function<JsonNode,Map<String,Object>> mapping){
        var list=new ArrayList<Map<String,Object>>();for(var entry:n)list.add(mapping.apply(entry));return list;
    }
    static Map<String,Object> project(String kind,JsonNode doc){
        Map<String,Object> out=new LinkedHashMap<>(fields(doc,"apiVersion","kind"));
        var m=meta(doc);out.put("metadata",fields(m,"name","namespace","uid","resourceVersion","generation","labels","creationTimestamp","deletionTimestamp","ownerReferences"));
        var spec=doc.path("spec");var status=doc.path("status");
        switch(kind){
            case "jobs" -> {
                out.put("spec",fields(spec,"completions","parallelism","activeDeadlineSeconds"));
                out.put("status",fields(status,"active","succeeded","failed","startTime","completionTime"));
            }
            case "deployments","replicasets","daemonsets","statefulsets" -> {
                var sp=fields(spec,"replicas","selector");var tpl=spec.path("template");
                sp.put("template",Map.of("metadata",fields(meta(tpl),"labels"),"spec",Map.of("containers",maps(tpl.path("spec").path("containers"),v->fields(v,"name","image")))));
                out.put("spec",sp);out.put("status",fields(status,"readyReplicas","availableReplicas","updatedReplicas","replicas","observedGeneration","desiredNumberScheduled","numberReady","updatedNumberScheduled","currentRevision","updateRevision"));
            }
            case "nodes" -> {
                out.put("spec",fields(spec,"unschedulable","taints","podCIDR"));var st=fields(status,"addresses","capacity","allocatable");
                st.put("nodeInfo",fields(status.path("nodeInfo"),"kubeletVersion","containerRuntimeVersion","architecture","operatingSystem","osImage"));
                st.put("conditions",maps(status.path("conditions"),v->fields(v,"type","status","reason","lastTransitionTime")));out.put("status",st);
            }
            case "pods" -> {
                var sp=fields(spec,"nodeName");sp.put("containers",maps(spec.path("containers"),v->fields(v,"name","image")));out.put("spec",sp);
                var st=fields(status,"phase","reason","podIP","hostIP","startTime");
                st.put("conditions",maps(status.path("conditions"),v->fields(v,"type","status","reason")));
                st.put("containerStatuses",maps(status.path("containerStatuses"),v->{var cs=fields(v,"name","ready","restartCount","started","image","containerID");
                    for(String slot:List.of("state","lastState")){var state=v.path(slot);var detail=new LinkedHashMap<String,Object>();
                        for(String s:List.of("running","waiting","terminated"))if(state.has(s))detail.put(s,fields(state.path(s),"reason","startedAt","finishedAt","exitCode"));
                        cs.put(slot,detail);}
                    return cs;}));out.put("status",st);
            }
            case "services" -> out.put("spec",fields(spec,"type","clusterIP","clusterIPs","selector","ports","externalName"));
            case "endpointslices" -> {out.putAll(fields(doc,"addressType","ports"));out.put("endpoints",maps(doc.path("endpoints"),ep->{
                var map=fields(ep,"addresses","conditions","nodeName");map.put("targetRef",fields(ep.path("targetRef"),"kind","namespace","name","uid"));return map;}));}
            case "events" -> {out.putAll(fields(doc,"type","reason","count","firstTimestamp","lastTimestamp","eventTime","series"));
                out.put("message",AuditQueryService.redactOnly(val(doc,"message")));out.put("involvedObject",fields(doc.path("involvedObject"),"name","uid","kind","namespace"));}
            default -> throw new BizException(400,"不支持的资源类型");
        }
        return out;
    }
    List<JsonNode> rawList(KubeStore.Cluster c,String kind,String ns){
        String path=KubeApi.path(kind,ns,null)+"?limit=250",cursor="";List<JsonNode> rows=new ArrayList<>();
        for(int i=0;i<20;i++){
            var page=api.get(c,path+(cursor.isEmpty()?"":"&continue="+URLEncoder.encode(cursor,StandardCharsets.UTF_8)));
            var items=page.path("items");if(!items.isArray())throw new BizException(502,"集群未返回有效资源列表");
            items.forEach(rows::add);if(rows.size()>5000)break;cursor=val(meta(page),"continue");if(cursor.isEmpty())return rows;
        }
        throw new BizException(413,"当前查询范围的资源数量过多，暂时无法完整显示");
    }
    JsonNode raw(KubeStore.Cluster c,String kind,String ns,String name){return api.get(c,KubeApi.path(kind,ns,name));}
    public ResourceList list(long id,String kind,String ns,SysUser actor){
        var c=clusters.require(id,actor,false);
        if("nodes".equals(kind)){if(!c.nodeRead)throw new BizException(403,"本次接入未授予集群级节点读取权限");}
        else clusters.permission(c,ns);
        if("horizontalpodautoscalers".equals(kind))throw new BizException(400,"不支持的资源类型");
        return new ResourceList(rawList(c,kind,ns).stream().map(n->project(kind,n)).toList());
    }
    LogView logs(KubeStore.Cluster c,String ns,String pod,String uid,String container,boolean previous,Instant since){
        if(!clusters.canLog(c,ns))throw new BizException(403,"当前命名空间未授予读取日志权限");
        KubeApi.check(container,KubeApi.LABEL,"容器名");
        var p=raw(c,"pods",ns,pod);match(p,uid);
        boolean contains=false;for(var item:p.path("spec").path("containers"))if(container.equals(val(item,"name")))contains=true;
        if(!contains)throw new BizException(400,"此 Pod 没有所选容器");
        String path=KubeApi.path("pods",ns,pod)+"/log?timestamps=true&tailLines=200&limitBytes=65536&previous="+previous+"&container="+container;
        if(since!=null)path+="&sinceTime="+URLEncoder.encode(since.toString(),StandardCharsets.UTF_8);
        var text=api.log(c,path);match(raw(c,"pods",ns,pod),uid);
        String safe=AuditQueryService.redactOnly(text);
        return new LogView(safe,Instant.now(),val(meta(p),"resourceVersion"),KubeEvidenceService.hash(safe));
    }
    public LogView logs(long id,String ns,String pod,String uid,String container,boolean previous,SysUser actor){
        var c=clusters.require(id,actor,false);
        var result=logs(c,ns,pod,uid,container,previous,null);
        synchronized(previews){
            previews.entrySet().removeIf(e->e.getValue().sampledAt().isBefore(Instant.now().minusSeconds(300)));
            if(previews.size()>=128)previews.remove(previews.keySet().iterator().next());
            previews.put(new Snapshot(c.id,c.version,ns,pod,uid,container,previous,result.snapshotHash),result);
        }
        return result;
    }
    LogView selectedLog(KubeStore.Cluster c,String ns,String pod,String uid,String container,boolean previous,String hash){
        if(!clusters.canLog(c,ns))throw new BizException(403,"当前命名空间未授予读取日志权限");
        if(hash==null||!hash.matches("[a-f0-9]{64}"))throw new BizException(400,"请先预览日志再选择证据");
        synchronized(previews){
            var sample=previews.get(new Snapshot(c.id,c.version,ns,pod,uid,container,previous,hash));
            if(sample!=null&&sample.sampledAt().isAfter(Instant.now().minusSeconds(300)))return sample;
        }
        var current=logs(c,ns,pod,uid,container,previous,null);
        if(!hash.equals(current.snapshotHash))throw new BizException(409,"日志预览已过期，请刷新后重新选择行号");
        return current;
    }
}
