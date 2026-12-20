package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
class WebsiteClusterRemote {
    private final ManagedExecutor managed;
    private final ObjectMapper json;
    private final String program;

    WebsiteClusterRemote(ManagedExecutor managed,ObjectMapper json) throws IOException {
        this.managed=managed; this.json=json;
        try(var in=getClass().getResourceAsStream("/remote/website_cluster.py")) {
            program=in==null?null:Base64.getEncoder().encodeToString(in.readAllBytes());
        }
    }
    private JsonNode invoke(long host,String actor,String name,Map<String,Object> payload) {
        if(program==null)throw new IllegalStateException("网站集群远端助手缺失");
        String encoded=Base64.getEncoder().encodeToString(json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
        String command="python3 -c 'import base64;exec(base64.b64decode(\""+program+"\"))' '"+encoded+"'";
        String result=managed.writeRelease(host,actor,name,command,120);
        JsonNode receipt=json.readTree(result);
        if(receipt==null || !receipt.path("ok").asBoolean(false))
            throw new BizException(409,receipt==null?"网站集群远端未返回回执":receipt.path("error").asText("网站集群远端操作未完成"));
        return receipt;
    }
    void origin(WebsiteClusterService.Entry s,WebsiteClusterService.Member n,String actor) {
        invoke(n.hostId(),actor,"准备网站节点回环源站",Map.of("action","apply","role","origin","clusterId",s.id(),"targetId",n.targetId(),"targetPort",n.port()));
    }
    void relay(WebsiteClusterService.Entry s,WebsiteClusterService.Request r,WebsiteClusterService.Member n,ReleaseService.Artifact pkg) {
        String source=invoke(s.gatewayHostId(),r.actor(),"识别集群入口回源地址",Map.of("action","source","backendIp",n.address())).path("sourceIp").asText("");
        Map<String,Object> p=new HashMap<>();
        p.put("action","apply");p.put("role","relay");p.put("clusterId",s.id());p.put("requestId",r.id());p.put("targetId",n.targetId());
        p.put("runId",n.runId());p.put("digest",pkg.digest());p.put("listenIp",n.address());p.put("nodePort",s.nodePort());p.put("sourceIp",source);
        var receipt=invoke(n.hostId(),r.actor(),"建立不可变网站节点版本",p);
        if(!("r-"+r.id()+".opsmind.invalid").equals(receipt.path("versionHost").asText("")))
            throw new BizException(409,"节点版本入口回执与本次请求不一致");
    }
    void activate(WebsiteClusterService.Entry s,WebsiteClusterService.Request r,List<WebsiteClusterService.Member> nodes,ReleaseService.Artifact pkg) {
        Map<String,Object> p=new HashMap<>();p.put("action","apply");p.put("role","gateway");p.put("clusterId",s.id());
        p.put("requestId",r.id());p.put("expectedRequestId",s.activeRequest());p.put("digest",pkg.digest());p.put("listenPort",s.listenPort());p.put("domain",s.domain());
        p.put("members",nodes.stream().map(n->Map.of("address",n.address(),"nodePort",s.nodePort(),"healthPath",n.healthPath())).toList());
        var receipt=invoke(s.gatewayHostId(),r.actor(),"验收所有网站节点并切换统一入口",p);
        if(!r.id().equals(receipt.path("requestId").asText("")) || !receipt.path("present").asBoolean(false)
            || !pkg.digest().equals(receipt.path("digest").asText("")) || receipt.path("verifiedNodes").asInt(-1)!=nodes.size())
            throw new BizException(409,"入口回执未确认同一版本和全部成员");
    }
    void remove(WebsiteClusterService.Entry s,String actor) {
        if(s.activeRequest()==null) {
            var existing=probe(s,actor);
            if(!existing.has("present") || !existing.get("present").isBoolean() || existing.get("present").asBoolean())
                throw new BizException(409,"入口身份不明，未撤下未经确认的配置");
            return;
        }
        Map<String,Object> p=new HashMap<>();p.put("action","remove");p.put("role","gateway");p.put("clusterId",s.id());p.put("expectedRequestId",s.activeRequest());
        var receipt=invoke(s.gatewayHostId(),actor,"撤下网站集群入口",p);
        if(!receipt.has("removed") || !receipt.get("removed").isBoolean())throw new BizException(409,"入口未返回撤下确认");
    }
    JsonNode probe(WebsiteClusterService.Entry s,String actor) {
        return invoke(s.gatewayHostId(),actor,"核实网站集群入口",Map.of("action","probe","role","gateway","clusterId",s.id()));
    }
    void retireRelay(String cluster,String revision,long host,String actor) {
        var receipt=invoke(host,actor,"回收已下线的网站节点版本入口",Map.of(
            "action","remove","role","relay","clusterId",cluster,"requestId",revision));
        if(!receipt.has("removed") || !receipt.get("removed").isBoolean())throw new BizException(409,"节点未返回回收确认");
    }
}
