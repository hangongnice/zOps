package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.group.HostGroup;
import com.aiops.group.HostGroupService;
import com.aiops.host.Host;
import com.aiops.user.SysUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class WebsiteClusterService {
    public record Deploy(String requestId, long groupId, long gatewayHostId, int listenPort, Integer nodePort,
                         String domain, List<String> targetIds, String packageId) {}
    public record Node(String targetId,long hostId,String hostName,int port,String runId,String status,String detail) {}
    public record Site(String id,String projectId,long groupId,String groupName,long gatewayHostId,String gatewayName,
                       String gatewayAddress,int listenPort,int nodePort,String domain,String requestId,String packageId,
                       String activePackageId,String operation,String status,String actor,String detail,long updatedMs,List<Node> nodes,
                       int pendingRelayCleanup) {}
    record Entry(String id,String projectId,long groupId,String groupName,long gatewayHostId,String gatewayName,
                 String gatewayAddress,String gatewayBinding,int listenPort,int nodePort,String domain,String gatewaySlot,
                 String currentRequest,String activeRequest) {}
    record Request(String id,String clusterId,String packageId,String operation,String status,long actorId,String actor,
                   Long reviewerId,String reviewer,String reviewNote,String requestHash,String detail,long updatedMs) {}
    record Member(String requestId,String targetId,long hostId,String hostName,String address,int port,String healthPath,
                  String runId,String status,String detail) {}
    static final String NODE_DISPLAY="""
        CASE WHEN n.status='RUNNING' AND c.status='SUCCESS' THEN 'RUNNING'
             WHEN n.status='RUNNING' THEN COALESCE(c.status,n.status) ELSE n.status END AS status,
        CASE WHEN n.status='RUNNING' AND c.status='SUCCESS' THEN '原站已通过验收，等待版本回源检查'
             WHEN n.status='RUNNING' THEN COALESCE(NULLIF(c.detail,''),c.stage,n.detail) ELSE n.detail END AS detail
        """;
    private static final Set<String> BUSY=Set.of("REVIEW","QUEUED","DEPLOYING","ACTIVATING","UNKNOWN");
    private final JdbcClient db;
    private final ReleaseService releases;
    private final HostGroupService groups;

    public WebsiteClusterService(JdbcClient db,ReleaseService releases,HostGroupService groups) {
        this.db=db; this.releases=releases; this.groups=groups;
    }

    Entry entry(String id,boolean lock) {
        return db.sql("SELECT * FROM release_website_cluster WHERE id=?"+(lock?" FOR UPDATE":""))
            .param(id).query(Entry.class).optional().orElseThrow(()->new BizException(404,"网站集群不存在"));
    }
    Request request(String id) {
        return db.sql("SELECT * FROM release_website_request WHERE id=?").param(id).query(Request.class).single();
    }
    List<Member> members(String id) {
        return db.sql("SELECT * FROM release_website_node WHERE request_id=? ORDER BY host_id")
            .param(id).query(Member.class).list();
    }
    static String uuid(String value) {
        try { if (UUID.fromString(value).toString().equals(value)) return value; }
        catch (RuntimeException ignored) { }
        throw new BizException(400,"请提供有效 UUID 请求编号或目标编号");
    }
    private static String domainName(String value) {
        String name=value==null?"":value.trim().toLowerCase(Locale.ROOT);
        if (!name.isEmpty() && (name.length()>253 || !name.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*")))
            throw new BizException(400,"请输入单个 ASCII 域名，不含协议、路径和通配符");
        return name;
    }
    private static boolean port(int p) { return p>=1 && p<=65535; }
    static String ipv4(String host) {
        if (host==null || !host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}"))
            throw new BizException(400,"集群成员资产必须登记可从入口主机访问的 IPv4 地址");
        var octets=Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();
        if (Arrays.stream(octets).anyMatch(i->i>255) || octets[0]==0 || octets[0]>=224 || octets[0]==127 ||
            octets[0]==169 && octets[1]==254)
            throw new BizException(400,"不同主机间的集群回源须使用有效单播 IPv4 地址");
        return host;
    }
    private String hash(String text) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    private String siteSlot(long hostId,int port) {return hostId+"/"+port;}
    private void freeOriginPort(long hostId,int port) {
        if (db.sql("SELECT COUNT(*) FROM release_target WHERE host_id=? AND port=?").params(hostId,port).query(Integer.class).single()!=0)
            throw new BizException(409,"入口或回源端口与已登记的单机发布环境冲突");
    }
    private List<Member> selectNodes(SysUser actor,Deploy form,String projectId,HostGroup group,int relayPort) {
        if (form.targetIds()==null || form.targetIds().size()<2 || form.targetIds().size()>32)
            throw new BizException(400,"须为 2 至 32 台集群成员分别选择一个发布环境");
        var chosen=new HashSet<Long>(); var endpoints=new HashSet<String>(); var result=new ArrayList<Member>();
        for(String key:form.targetIds()) {
            var t=releases.target(uuid(key)); var h=releases.context(t.hostId(),actor,true);
            if(!t.projectId().equals(projectId)) throw new BizException(400,"节点环境不属于此项目");
            releases.checkTarget(t,actor);
            if(!chosen.add(h.getId()) || !group.getHostIds().contains(h.getId())) throw new BizException(400,"节点必须是集群成员，每台主机只选一个环境");
            String addr=h.getId()==form.gatewayHostId()?"127.0.0.1":ipv4(h.getHost());
            if(!endpoints.add(h.getHost())) throw new BizException(400,"不同成员不能指向同一台后端主机");
            freeOriginPort(h.getId(),relayPort);
            result.add(new Member(form.requestId(),t.id(),t.hostId(),h.getName(),addr,t.port(),t.healthPath(),null,"WAITING","待节点发布"));
        }
        if(!chosen.equals(group.getHostIds())) throw new BizException(400,"请覆盖逻辑集群内的全部成员");
        return result;
    }

    @Transactional(readOnly=true)
    public List<Site> list(String projectId,long hostId,SysUser user) {
        releases.scoped(projectId,releases.context(hostId,user,false));
        var sites=db.sql("SELECT * FROM release_website_cluster WHERE project_id=? ORDER BY group_name,id")
            .param(projectId).query(Entry.class).list();
        var result=new ArrayList<Site>();
        for(var site:sites) {
            try {checkAccess(site,request(site.currentRequest()),user,false); result.add(view(site));}
            catch(BizException e) { if(e.getCode()!=403 && e.getCode()!=404) throw e; }
        }
        return result;
    }
    private Site view(Entry site) {
        var r=request(site.currentRequest());
        var rows=db.sql("SELECT n.target_id,n.host_id,n.host_name,n.port,n.run_id,"+NODE_DISPLAY+
            " FROM release_website_node n LEFT JOIN release_run c ON c.id=n.run_id WHERE n.request_id=? ORDER BY n.host_id")
            .param(r.id()).query(Node.class).list();
        int pending=db.sql("SELECT COUNT(*) FROM release_website_node n JOIN release_website_request r ON r.id=n.request_id WHERE r.cluster_id=? AND n.cleanup_request IS NOT NULL")
            .param(site.id()).query(Integer.class).single();
        return toSite(site,r,site.activeRequest()==null?null:request(site.activeRequest()).packageId(),rows,pending);
    }
    static Site toSite(Entry site,Request r,String activePackage,List<Node> rows,int pending) {
        return new Site(site.id(),site.projectId(),site.groupId(),site.groupName(),site.gatewayHostId(),site.gatewayName(),
            site.gatewayAddress(),site.listenPort(),site.nodePort(),site.domain(),r.id(),r.packageId(),
            activePackage,r.operation(),r.status(),r.actor(),r.detail(),r.updatedMs(),rows,pending);
    }
    Site view(String id) {return view(entry(id,false));}
    private Site duplicate(String requestId,SysUser actor,String signature,String siteId) {
        var hit=db.sql("SELECT * FROM release_website_request WHERE id=?").param(requestId).query(Request.class).optional();
        if(hit.isEmpty())return null;
        var r=hit.get();
        if(r.actorId()!=actor.getId() || !signature.equals(r.requestHash()) || (siteId!=null&&!siteId.equals(r.clusterId())))
            throw new BizException(409,"此请求编号已用于其他申请");
        var site=entry(r.clusterId(),false);
        if(!requestId.equals(site.currentRequest())) throw new BizException(409,"旧请求已完成，请刷新查看最新操作");
        checkAccess(site,r,actor,false); return view(site);
    }

    // Validation reads precede the project lock; a waiter must see requests committed while it waited.
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Site deploy(String projectId,Deploy f,SysUser actor) {
        String rid=uuid(f.requestId()); uuid(f.packageId());
        int relay=f.nodePort()==null?18089:f.nodePort();String domain=domainName(f.domain());
        if(!port(f.listenPort()) || !port(relay)) throw new BizException(400,"入口和回源端口应在 1 至 65535 之间");
        var gw=releases.context(f.gatewayHostId(),actor,true);var project=releases.scoped(projectId,gw);
        if(!"ZIP".equals(project.kind())) throw new BizException(400,"网站集群仅支持静态 ZIP 项目");
        var group=groups.requireOwned(f.groupId(),actor.getUsername());
        if(!HostGroup.TYPE_CLUSTER.equals(group.getType()))throw new BizException(400,"请选择集群类型的资源对象");
        var selected=selectNodes(actor,f,projectId,group,relay);
        if(selected.stream().anyMatch(m->m.hostId()==f.gatewayHostId()) && f.listenPort()==relay)
            throw new BizException(400,"同一主机的入口端口与回源端口不能相同");
        freeOriginPort(gw.getId(),f.listenPort());
        String signature=hash(List.of(projectId,group.getId(),f.gatewayHostId(),f.listenPort(),relay,domain,f.packageId(),
            selected.stream().map(Member::targetId).sorted().toList()).toString());
        // Lock a stable parent even when this is the first request for this logical cluster.
        db.sql("SELECT id FROM release_project WHERE id=? FOR UPDATE").param(projectId).query(String.class).single();
        Site repeated=duplicate(rid,actor,signature,null);if(repeated!=null)return repeated;
        var pkg=releases.lockPackage(f.packageId());
        if(!pkg.projectId().equals(projectId)||!pkg.available())throw new BizException(400,"请选择本项目未归档的业务包");
        var previous=db.sql("SELECT * FROM release_website_cluster WHERE project_id=? AND group_id=? FOR UPDATE")
            .params(projectId,group.getId()).query(Entry.class).optional();
        String id=previous.map(Entry::id).orElseGet(ReleaseService::id);
        if(previous.isPresent()) {
            var old=previous.get();var prior=request(old.currentRequest());
            if(BUSY.contains(prior.status()))throw new BizException(409,"集群有未结束的请求，请先完成或核实");
            if(old.gatewaySlot()!=null && (old.gatewayHostId()!=gw.getId() || old.listenPort()!=f.listenPort() ||
                old.nodePort()!=relay || !old.domain().equals(domain) || !old.gatewayBinding().equals(ReleaseService.binding(gw))))
                throw new BizException(409,"请先撤下旧入口，再更改入口主机、域名或端口");
        }
        try {
            if(previous.isEmpty()) db.sql("""
                INSERT INTO release_website_cluster(id,project_id,group_id,group_name,gateway_host_id,gateway_name,gateway_address,gateway_binding,listen_port,node_port,domain,gateway_slot,current_request)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(id,projectId,group.getId(),group.getName(),gw.getId(),gw.getName(),gw.getHost(),ReleaseService.binding(gw),f.listenPort(),relay,domain,siteSlot(gw.getId(),f.listenPort()),rid).update();
            else db.sql("""
                UPDATE release_website_cluster SET current_request=?,group_name=?,gateway_host_id=?,gateway_name=?,gateway_address=?,gateway_binding=?,
                listen_port=?,node_port=?,domain=?,gateway_slot=? WHERE id=?
                """).params(rid,group.getName(),gw.getId(),gw.getName(),gw.getHost(),ReleaseService.binding(gw),f.listenPort(),relay,domain,siteSlot(gw.getId(),f.listenPort()),id).update();
        } catch(DuplicateKeyException ex){throw new BizException(409,"该主机的入口端口已被其他网站集群占用");}
        insertRequest(rid,id,pkg.id(),"DEPLOY",project.scopeKey(),actor,signature);
        for(var n:selected)db.sql("""
            INSERT INTO release_website_node(request_id,target_id,host_id,host_name,address,port,health_path,status,detail) VALUES(?,?,?,?,?,?,?,?,?)
            """).params(rid,n.targetId(),n.hostId(),n.hostName(),n.address(),n.port(),n.healthPath(),n.status(),n.detail()).update();
        notifyReview(project,selected,gw.getId(),actor,group.getName(),"发布同一网站版本");
        return view(id);
    }

    private void notifyReview(ReleaseService.Project project,List<Member> nodes,long gateway,SysUser actor,String group,String operation) {
        var ids=new HashSet<Long>();ids.add(gateway);nodes.forEach(n->ids.add(n.hostId()));
        releases.notifyClusterReview(project,ids,actor,group,operation);
    }

    private void insertRequest(String rid,String cid,String pkg,String op,String scope,SysUser user,String hash) {
        boolean team=scope.startsWith("team:");
        try {
            db.sql("""
                INSERT INTO release_website_request(id,cluster_id,package_id,operation,status,actor_id,actor,request_hash,detail,updated_ms)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """).params(rid,cid,pkg,op,team?"REVIEW":"QUEUED",user.getId(),user.getUsername(),hash,team?"待另一位有变更权限的团队成员复核":"已排队",ReleaseService.now()).update();
        } catch(DuplicateKeyException ex){throw new BizException(409,"此请求编号已被使用");}
    }

    @Transactional
    public Site withdraw(String id,String rid,String expected,SysUser user) {
        uuid(rid);var site=entry(id,true);var old=request(site.currentRequest());String signature=hash("withdraw/"+id);
        Site repeated=duplicate(rid,user,signature,id);if(repeated!=null)return repeated;
        expect(site,expected);
        checkAccess(site,old,user,true);
        if(BUSY.contains(old.status()))throw new BizException(409,"集群有未结束的请求，请先完成或核实");
        if("WITHDRAWN".equals(old.status()))return view(site);
        var reference=site.activeRequest()==null?old:request(site.activeRequest());
        checkAccess(site,reference,user,true);
        insertRequest(rid,id,reference.packageId(),"WITHDRAW",releases.project(site.projectId()).scopeKey(),user,signature);
        db.sql("""
            INSERT INTO release_website_node(request_id,target_id,host_id,host_name,address,port,health_path,status,detail)
            SELECT ?,target_id,host_id,host_name,address,port,health_path,'UNCHANGED','撤下操作不修改节点' FROM release_website_node WHERE request_id=?
            """).params(rid,reference.id()).update();
        db.sql("UPDATE release_website_cluster SET current_request=? WHERE id=?").params(rid,id).update();
        notifyReview(releases.project(site.projectId()),members(rid),site.gatewayHostId(),user,site.groupName(),"撤下统一入口");
        return view(id);
    }

    void checkAccess(Entry site,Request req,SysUser user,boolean write) {
        var gw=releases.context(site.gatewayHostId(),user,write);releases.scoped(site.projectId(),gw);
        if(write && !site.gatewayBinding().equals(ReleaseService.binding(gw))) throw new BizException(409,"入口主机连接身份已变化，不能修改原入口");
        for(var n:members(req.id())) {
            var t=releases.target(n.targetId());
            if(write) releases.checkTarget(t,user);
            else releases.scoped(site.projectId(),releases.context(n.hostId(),user,false));
        }
    }
    void checkGroup(Entry site,Request r) {
        if(!"DEPLOY".equals(r.operation()))return;
        var g=groups.requireOwned(site.groupId(),r.actor());
        var memberIds=new HashSet<>(members(r.id()).stream().map(Member::hostId).toList());
        if(!HostGroup.TYPE_CLUSTER.equals(g.getType()) || !memberIds.equals(g.getHostIds()))
            throw new BizException(409,"逻辑集群成员已变化，请重新申请发布");
    }
    @Transactional
    public Site review(String id,String expected,SysUser user,boolean approve,String note) {
        var site=entry(id,true);expect(site,expected);var r=request(site.currentRequest());checkAccess(site,r,user,true);
        if(!"REVIEW".equals(r.status()) || !releases.project(site.projectId()).scopeKey().startsWith("team:"))
            throw new BizException(409,"当前没有待复核的集群请求");
        if(r.actorId()==user.getId())throw new BizException(403,"申请人不能复核自己的集群变更");
        String text=note==null?"":note.trim();
        if(text.length()>240 || (!approve && text.isEmpty())) throw new BizException(400,"驳回须填写原因，最多 240 字");
        if(approve)checkGroup(site,r);
        db.sql("UPDATE release_website_request SET reviewer_id=?,reviewer=?,review_note=?,status=?,detail=?,updated_ms=? WHERE id=?")
            .params(user.getId(),user.getUsername(),text,approve?"QUEUED":"REJECTED",approve?"复核通过，已排队":"复核驳回："+text,ReleaseService.now(),r.id()).update();
        if(!approve)releaseUnusedGateway(r.id());
        releases.notifyClusterDecision(releases.project(site.projectId()),r.actorId(),site.groupName(),approve,user.getUsername());
        return view(site);
    }
    void expect(Entry site,String expected) {
        if(!Objects.equals(site.currentRequest(),expected))throw new BizException(409,"集群请求已变化，请刷新后重试");
    }

    void releaseUnusedGateway(String requestId) {
        db.sql("""
            UPDATE release_website_cluster SET gateway_slot=NULL
            WHERE id=(SELECT cluster_id FROM release_website_request WHERE id=? AND status IN ('FAILED','REJECTED'))
              AND current_request=? AND active_request IS NULL
            """).params(requestId,requestId).update();
    }
}
