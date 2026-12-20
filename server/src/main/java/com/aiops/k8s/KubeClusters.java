package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.security.SecurityService;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class KubeClusters {
    public record Connection(String name,String endpoint,Long teamId,List<String> namespaces,String token,String caPem,
                             boolean canViewNodes,boolean canWrite,boolean logsEnabled,Boolean canCreateWorkloads){
        public Connection(String name,String endpoint,Long teamId,List<String> namespaces,String token,String caPem,
                          boolean canViewNodes,boolean canWrite,boolean logsEnabled){
            this(name,endpoint,teamId,namespaces,token,caPem,canViewNodes,canWrite,logsEnabled,false);
        }
    }
    public record Permission(String namespace,boolean canWrite,boolean logsEnabled,Boolean canCreateWorkloads,List<String> allowedImages){
        public Permission { canCreateWorkloads = Boolean.TRUE.equals(canCreateWorkloads); }
        public Permission(String namespace,boolean canWrite,boolean logsEnabled){ this(namespace,canWrite,logsEnabled,false,null); }
        public Permission(String namespace,boolean canWrite,boolean logsEnabled,Boolean canCreateWorkloads){ this(namespace,canWrite,logsEnabled,canCreateWorkloads,null); }
    }
    public record Summary(Long id,String name,String endpoint,Long teamId,List<String> namespaces,boolean canManage,
                          boolean canViewNodes,boolean canWrite,boolean logsEnabled,boolean managedEnabled,boolean canCreateWorkloads){}
    public record Probe(boolean reachable,boolean authenticated,boolean readable,String namespace,Instant checkedAt){}
    private final KubeStore.Clusters records;
    private final KubeStore.Scales scales;
    private final KubeWorkloadRepo workloads;
    private final SystemConfigService config;
    private final TeamService teams;
    private final SecurityService crypto;
    private final HostRepositories.HostRepo hosts;
    private final HostService hostAccess;
    private final ObjectMapper json;
    private final KubeApi api;
    private final Set<String> allowedHosts;
    private final AuditQueryService audit;
    private final com.aiops.managed.ManagedExecutor managed;
    private static final List<String> OPEN_CHANGES=List.of("PENDING","EXECUTING","VERIFYING","UNKNOWN");

    public KubeClusters(KubeStore.Clusters records,KubeStore.Scales scales,KubeWorkloadRepo workloads,SystemConfigService config,TeamService teams,
                        SecurityService crypto,HostRepositories.HostRepo hosts,HostService hostAccess,ObjectMapper json,KubeApi api,
                        @Value("${aiops.k8s.allowed-api-hosts:}") String allowed,AuditQueryService audit,
                        com.aiops.managed.ManagedExecutor managed){
        this.records=records;this.scales=scales;this.workloads=workloads;this.config=config;this.teams=teams;this.crypto=crypto;this.hosts=hosts;
        this.hostAccess=hostAccess;this.json=json;this.api=api;this.audit=audit;this.managed=managed;
        this.allowedHosts=new HashSet<>(Arrays.stream(allowed.toLowerCase(Locale.ROOT).split(",")).map(String::trim).filter(s->!s.isEmpty()).toList());
    }
    List<KubeStore.Cluster> visible(SysUser user){
        return config.personalMode()?records.findByActiveTrueAndTeamIdIsNullAndOwnerIdOrderByIdDesc(user.getId()):
            records.findByActiveTrueAndTeamIdInOrderByIdDesc(teams.getTeamIdsOfUser(user.getId()));
    }
    public List<Summary> list(SysUser user){return visible(user).stream().map(c->summary(c,user)).toList();}
    KubeStore.Cluster require(long id,SysUser u,boolean lock){
        var c=(lock?records.lockById(id):records.findById(id)).orElseThrow(KubeClusters::missing);
        if(!c.active||role(c,u)==null)throw missing();return c;
    }
    private static BizException missing(){return new BizException(404,"集群不存在或当前账号不可见");}
    TeamRole role(KubeStore.Cluster c,SysUser u){
        if(config.personalMode())return c.teamId==null&&Objects.equals(c.ownerId,u.getId())?TeamRole.ADMIN:null;
        return c.teamId==null?null:teams.getUserRoleInTeam(c.teamId,u.getId()).orElse(null);
    }
    void manager(KubeStore.Cluster c,SysUser u){if(role(c,u)!=TeamRole.ADMIN)throw new BizException(403,"仅集群所有者或本组组长可管理此次接入");}
    List<Permission> rules(KubeStore.Cluster c){return json.readValue(c.policy,new TypeReference<List<Permission>>(){});}
    Permission permission(KubeStore.Cluster c,String namespace){
        KubeApi.check(namespace,KubeApi.LABEL,"命名空间");
        return rules(c).stream().filter(p->p.namespace.equals(namespace)).findFirst().orElseThrow(()->new BizException(403,"当前接入未开放该命名空间"));
    }
    boolean canScale(KubeStore.Cluster c,SysUser u,String ns){var r=role(c,u);return r!=null&&r.canOperate()&&c.writeAllowed&&permission(c,ns).canWrite;}
    boolean canLog(KubeStore.Cluster c,String ns){return c.logsAllowed&&permission(c,ns).logsEnabled;}
    boolean canCreateWorkloads(KubeStore.Cluster c,SysUser u,String ns){
        var r=role(c,u);
        return r!=null && r.canOperate() && permission(c,ns).canCreateWorkloads();
    }
    List<String> allowedWorkloadImages(KubeStore.Cluster c,String ns){
        var images=permission(c,ns).allowedImages();
        return images==null?List.of():KubeImages.validate(images);
    }
    private Summary summary(KubeStore.Cluster c,SysUser u){var r=role(c,u);return new Summary(c.id,c.name,c.endpoint,c.teamId,
        rules(c).stream().map(Permission::namespace).toList(),r==TeamRole.ADMIN,c.nodeRead,r!=null&&r.canOperate()&&c.writeAllowed,c.logsAllowed,managed.isEnabled(),
        r!=null && r.canOperate() && rules(c).stream().anyMatch(Permission::canCreateWorkloads));}
    private void validateTarget(String host,SysUser u){
        if(allowedHosts.contains(host.toLowerCase(Locale.ROOT)))return;
        if(!hosts.findByHostIgnoreCaseAndHostKeyFpIsNotNull(host).stream().anyMatch(h->host.equalsIgnoreCase(h.getHost())&&h.getHostKeyFp()!=null
            &&!h.getHostKeyFp().isBlank()&&hostAccess.canManageHost(h,u.getUsername())))
            throw new BizException(403,"请先在主机管理中验证此主机的 SSH 连接并取得管理权限，或由管理员将 API 主机名加入 aiops.k8s.allowed-api-hosts");
    }
    private KubeStore.Cluster config(Connection in,SysUser u,KubeStore.Cluster c){
        if(in==null||in.name==null||in.name.isBlank()||in.name.strip().length()>64)throw new BizException(400,"集群名称应为 1 至 64 个字符");
        if(config.personalMode()){
            if(in.teamId!=null)throw new BizException(400,"个人版集群不能指定团队");
        }else if(in.teamId==null||!teams.isTeamAdmin(in.teamId,u.getId()))throw new BizException(403,"请选择自己担任组长的团队");
        String apiUrl=KubeApi.endpoint(in.endpoint);
        if(c.id!=null&&(!Objects.equals(c.teamId,in.teamId)||!c.endpoint.equals(apiUrl)))throw new BizException(400,"更换归属或 API 地址请创建新的集群接入");
        validateTarget(URI.create(apiUrl).getHost(),u);
        if(in.namespaces==null||in.namespaces.isEmpty()||in.namespaces.size()>128)throw new BizException(400,"请选择 1 至 128 个命名空间");
        Map<String,Permission> previous=new HashMap<>();
        if(c.id!=null)for(var p:rules(c))previous.put(p.namespace,p);
        var policy=new LinkedHashMap<String,Permission>();
        for(String ns:in.namespaces){
            KubeApi.check(ns,KubeApi.LABEL,"命名空间");
            var was=previous.get(ns);
            boolean create=was!=null ? was.canCreateWorkloads() : c.id==null && Boolean.TRUE.equals(in.canCreateWorkloads());
            var p=new Permission(ns,in.canWrite&&(was==null||was.canWrite),in.logsEnabled&&(was==null||was.logsEnabled),create,was==null?List.of():was.allowedImages);
            if(policy.putIfAbsent(ns,p)!=null)throw new BizException(400,"命名空间重复");
        }
        boolean newCA=in.caPem!=null&&!in.caPem.isBlank()&&!in.caPem.equals(c.caPem);
        if(c.id!=null){
            tx.executeWithoutResult(unused -> {
                scales.expirePending(c.id,Instant.now().minus(KubeScales.APPROVAL_TTL));
                workloads.expirePending(c.id,Instant.now().minus(KubeScales.APPROVAL_TTL));
            });
            var removed=previous.keySet().stream().filter(ns->!policy.containsKey(ns)).toList();
            if(newCA && hasOpenChanges(c.id) || !removed.isEmpty() &&
                (scales.existsByClusterIdAndNamespaceInAndStatusIn(c.id,removed,OPEN_CHANGES) ||
                 workloads.existsByClusterIdAndNamespaceInAndStatusIn(c.id,removed,OPEN_CHANGES)))
                throw new BizException(409,"请先处理受影响命名空间内的未结束变更，再更换证书或移除命名空间");
        }
        if(newCA){
            if(in.caPem.length()>64000||in.token==null||in.token.isBlank())throw new BizException(400,"更换 CA 需提供新凭据，证书不能超过 64 KB");
            try{KubeApi.tls(in.caPem);}catch(Exception e){throw new BizException(400,"CA 证书无效，请使用 PEM 格式的 CA 证书");}
            c.caPem=in.caPem;
            if(c.id!=null)c.binding++; // A new trust root may identify another cluster.
        }
        if(in.token!=null&&!in.token.isBlank()){
            if(in.token.length()>16384||!in.token.matches("[a-zA-Z0-9._~+/=-]+"))throw new BizException(400,"集群令牌格式不正确");
            c.tokenEnc=crypto.encrypt(in.token);
        }else if(c.tokenEnc==null)throw new BizException(400,"请输入集群访问令牌");
        c.endpoint=apiUrl;c.name=in.name.strip();c.ownerId=c.id==null?u.getId():c.ownerId;c.teamId=in.teamId;
        c.scopeName=(c.teamId==null?"U"+c.ownerId:"T"+c.teamId)+":"+c.name;
        c.nodeRead=in.canViewNodes;c.writeAllowed=in.canWrite;c.logsAllowed=in.logsEnabled;c.policy=json.writeValueAsString(policy.values());return c;
    }
    public Probe probeInput(Connection in,SysUser u){return probe(config(in,u,new KubeStore.Cluster()));}
    public Probe probeSaved(long id,SysUser u){return probe(require(id,u,false));}
    private Probe probe(KubeStore.Cluster c){
        var me=api.post(c,"/apis/authentication.k8s.io/v1/selfsubjectreviews",Map.of("apiVersion","authentication.k8s.io/v1","kind","SelfSubjectReview"));
        String user=me.path("status").path("userInfo").path("username").asString("");
        if(user.isBlank()||"system:anonymous".equals(user))throw new BizException(403,"未验证集群身份，请检查服务账号令牌");
        var rules=rules(c);
        for(var rule:rules){
            var read=api.get(c,KubeApi.path("deployments",rule.namespace,null)+"?limit=1");
            if(!read.path("items").isArray())throw new BizException(502,"API 未返回工作负载列表");
        }
        return new Probe(true,true,true,rules.getFirst().namespace,Instant.now());
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.support.TransactionTemplate tx;

    KubeStore.Cluster unchanged(KubeStore.Cluster before, SysUser user) {
        var current=require(before.id,user,true);
        if (current.version!=before.version || current.binding!=before.binding)
            throw new BizException(409,"集群连接或授权已变化，请重新核对");
        return current;
    }

    public Summary save(Long id,Connection in,SysUser u){
        var candidate=id==null?new KubeStore.Cluster():require(id,u,false);
        if(id!=null)manager(candidate,u);
        long version=candidate.version;
        probe(config(in,u,candidate));
        return tx.execute(unused -> {
        KubeStore.Cluster c=id==null?new KubeStore.Cluster():require(id,u,true);
        if(id!=null){
            manager(c,u);
            if(c.version!=version) throw new BizException(409,"测试连接期间配置已变更，请刷新");
        }
        config(in,u,c);
        try{records.saveAndFlush(c);}catch(org.springframework.dao.DataIntegrityViolationException e){throw new BizException(409,"同一归属下的集群名称已存在");}
        auditConfig(c,u,id==null?"登记接入":"更新接入");
        return summary(c,u);
        });
    }
    private void auditConfig(KubeStore.Cluster c,SysUser u,String action){
        audit.recordWithTeam(null,c.teamId,u.getUsername(),"K8s 集群 #"+c.id+" "+action,"K8S",true,null,null,null,null,0);
    }
    private boolean hasOpenChanges(long id) {
        return scales.existsByClusterIdAndStatusIn(id,OPEN_CHANGES) ||
            workloads.existsByClusterIdAndStatusIn(id,OPEN_CHANGES);
    }
    @Transactional public void detach(long id,SysUser u){var c=require(id,u,true);manager(c,u);
        scales.expirePending(id,Instant.now().minus(KubeScales.APPROVAL_TTL));
        workloads.expirePending(id,Instant.now().minus(KubeScales.APPROVAL_TTL));
        if(hasOpenChanges(id))throw new BizException(409,"请先处理未结束的变更，再解除接入");
        c.active=false;c.tokenEnc="";c.caPem=null;c.scopeName=null;c.binding++;records.save(c);auditConfig(c,u,"解除接入");
    }
    public List<Permission> permissions(long id,SysUser u){return rules(require(id,u,false));}
    @Transactional public List<Permission> setPermissions(long id,List<Permission> input,SysUser u){
        var c=require(id,u,true);manager(c,u);var previous=rules(c);
        if(input==null||input.size()!=previous.size()||input.stream().anyMatch(Objects::isNull))throw new BizException(400,"请提交完整的命名空间授权");
        var remaining=new HashSet<>(previous.stream().map(Permission::namespace).toList());
        for(var p:input)if(!remaining.remove(p.namespace)||p.logsEnabled&&!c.logsAllowed||p.canWrite&&!c.writeAllowed)
            throw new BizException(400,"命名空间重复、未接入或超出集群授权上限");
        var updated=input.stream().map(p->{
            var old=previous.stream().filter(v->v.namespace.equals(p.namespace)).findFirst().orElseThrow();
            var images=p.allowedImages==null?old.allowedImages:KubeImages.validate(p.allowedImages);
            return new Permission(p.namespace,p.canWrite,p.logsEnabled,p.canCreateWorkloads,images==null?List.of():images);
        }).toList();
        c.policy=json.writeValueAsString(updated);records.save(c);auditConfig(c,u,"更新命名空间授权及可用镜像目录");return updated;
    }
}
