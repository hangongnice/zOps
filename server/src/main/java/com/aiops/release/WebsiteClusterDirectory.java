package com.aiops.release;

import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.user.SysUser;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class WebsiteClusterDirectory {
    public record Context(String scopeKey,long hostId,String hostName,boolean writable) {}
    public record Project(String id,String name,String scopeKey,long hostId,boolean writable) {}
    public record Group(long id,String name,String scopeKey,long hostId,List<Long> hostIds) {}
    public record Listing(WebsiteClusterService.Site site,String projectName,String scopeKey,long hostId,boolean writable,
                          String requestedVersion,String activeVersion,Map<String,String> targetNames) {}
    public record Directory(List<Context> contexts,List<Project> projects,List<Listing> sites,List<Group> groups) {}
    private record MemberRow(long id,String name,long hostId) {}
    private record Version(String id,String projectId,String version) {}
    private record Cleanup(String clusterId,int pending) {}
    private record NodeRow(String requestId,String targetId,long hostId,String hostName,int port,String runId,String status,String detail,
                           String targetName,String targetProject,long targetHost,String hostBinding) {
        WebsiteClusterService.Node node() {return new WebsiteClusterService.Node(targetId,hostId,hostName,port,runId,status,detail);}
    }
    private final JdbcClient db;
    private final HostService hosts;
    private final SystemConfigService config;
    private final ReleaseService release;

    WebsiteClusterDirectory(JdbcClient db,HostService hosts,SystemConfigService config,ReleaseService release) {
        this.db=db;this.hosts=hosts;this.config=config;this.release=release;
    }

    @Transactional(readOnly=true)
    public Directory list(SysUser user) {
        var visible=hosts.listVisible(user.getUsername());
        if(visible.isEmpty())return new Directory(List.of(),List.of(),List.of(),List.of());
        boolean personal=config.personalMode();
        Map<Long,Host> byHost=new HashMap<>();
        Map<Long,String> hostScopes=new HashMap<>();
        Map<String,Context> scopes=new TreeMap<>();
        for(var host:visible.stream().sorted(Comparator.comparing(Host::getId)).toList()) {
            byHost.put(host.getId(),host);
            String scope=ReleaseService.scope(host,personal);
            hostScopes.put(host.getId(),scope);
            // Existing release write policy is per personal owner or current team role.
            scopes.computeIfAbsent(scope,k->new Context(k,host.getId(),host.getName(),release.writable(user,host.getId())));
        }
        var projects=db.sql("SELECT * FROM release_project WHERE kind='ZIP' AND scope_key IN (:scopes) ORDER BY name,id")
            .param("scopes",scopes.keySet()).query(ReleaseService.Project.class).list();
        var listed=projects.stream().map(p->{
            var c=scopes.get(p.scopeKey());return new Project(p.id(),p.name(),c.scopeKey(),c.hostId(),c.writable());
        }).toList();
        Map<String,Project> byProject=listed.stream().collect(Collectors.toMap(Project::id,Function.identity()));
        return new Directory(List.copyOf(scopes.values()),listed,sites(byProject,byHost,hostScopes),groups(user,hostScopes));
    }

    private List<Group> groups(SysUser user,Map<Long,String> scopes) {
        var rows=db.sql("""
            SELECT g.id,g.name,m.host_id FROM host_group g JOIN host_group_member m ON m.group_id=g.id
            WHERE g.created_by=? AND g.type='CLUSTER' ORDER BY g.name,g.id,m.host_id
            """).param(user.getUsername()).query(MemberRow.class).list();
        var grouped=rows.stream().collect(Collectors.groupingBy(MemberRow::id,LinkedHashMap::new,Collectors.toList()));
        List<Group> result=new ArrayList<>();
        for(var members:grouped.values()) {
            var first=members.getFirst();String scope=scopes.get(first.hostId());
            if(scope==null || members.stream().anyMatch(n->!scope.equals(scopes.get(n.hostId()))))continue;
            result.add(new Group(first.id(),first.name(),scope,first.hostId(),members.stream().map(MemberRow::hostId).toList()));
        }
        return result;
    }

    private List<Listing> sites(Map<String,Project> projects,Map<Long,Host> hosts,Map<Long,String> scopes) {
        if(projects.isEmpty())return List.of();
        var entries=db.sql("SELECT * FROM release_website_cluster WHERE project_id IN (:ids) ORDER BY group_name,id")
            .param("ids",projects.keySet()).query(WebsiteClusterService.Entry.class).list();
        if(entries.isEmpty())return List.of();
        var ids=entries.stream().flatMap(e->Stream.of(e.currentRequest(),e.activeRequest())).filter(Objects::nonNull).collect(Collectors.toSet());
        if(ids.isEmpty())return List.of();
        var requests=db.sql("SELECT * FROM release_website_request WHERE id IN (:ids)").param("ids",ids)
            .query(WebsiteClusterService.Request.class).list().stream().collect(Collectors.toMap(WebsiteClusterService.Request::id,Function.identity()));
        var nodes=db.sql("SELECT n.request_id,n.target_id,n.host_id,n.host_name,n.port,n.run_id,"+WebsiteClusterService.NODE_DISPLAY+
            ",t.name AS target_name,t.project_id AS target_project,t.host_id AS target_host,t.host_binding "+
            "FROM release_website_node n JOIN release_target t ON t.id=n.target_id LEFT JOIN release_run c ON c.id=n.run_id "+
            "WHERE n.request_id IN (:ids) ORDER BY n.host_id").param("ids",ids).query(NodeRow.class).list()
            .stream().collect(Collectors.groupingBy(NodeRow::requestId));
        var packages=requests.values().stream().map(WebsiteClusterService.Request::packageId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String,Version> versions=packages.isEmpty()?Map.of():db.sql("SELECT id,project_id,version FROM release_package WHERE id IN (:ids)")
            .param("ids",packages).query(Version.class).list().stream().collect(Collectors.toMap(Version::id,Function.identity()));
        var cleanup=db.sql("""
            SELECT r.cluster_id,COUNT(*) AS pending FROM release_website_node n JOIN release_website_request r ON r.id=n.request_id
            WHERE r.cluster_id IN (:ids) AND n.cleanup_request IS NOT NULL GROUP BY r.cluster_id
            """).param("ids",entries.stream().map(WebsiteClusterService.Entry::id).toList())
            .query(Cleanup.class).list().stream().collect(Collectors.toMap(Cleanup::clusterId,Cleanup::pending));
        List<Listing> result=new ArrayList<>();
        for(var e:entries) {
            var p=projects.get(e.projectId());var current=requests.get(e.currentRequest());var active=requests.get(e.activeRequest());
            if(!p.scopeKey().equals(scopes.get(e.gatewayHostId())) || current==null || !e.id().equals(current.clusterId()) ||
                (e.activeRequest()!=null && (active==null || !e.id().equals(active.clusterId()))))continue;
            var currentNodes=nodes.getOrDefault(current.id(),List.of());
            var activeNodes=active==null?List.<NodeRow>of():nodes.getOrDefault(active.id(),List.of());
            var involved=Stream.concat(currentNodes.stream(),activeNodes.stream()).toList();
            if(currentNodes.isEmpty() || (active!=null && activeNodes.isEmpty()) ||
                involved.stream().anyMatch(n->n.hostId()!=n.targetHost() || !p.id().equals(n.targetProject()) || !p.scopeKey().equals(scopes.get(n.hostId()))))continue;
            String live=active==null?null:active.packageId();
            var site=WebsiteClusterService.toSite(e,current,live,currentNodes.stream().map(NodeRow::node).toList(),cleanup.getOrDefault(e.id(),0));
            boolean writable=p.writable() && e.gatewayBinding().equals(ReleaseService.binding(hosts.get(e.gatewayHostId()))) &&
                involved.stream().allMatch(n->n.hostBinding().equals(ReleaseService.binding(hosts.get(n.hostId()))));
            var names=currentNodes.stream().collect(Collectors.toMap(NodeRow::targetId,NodeRow::targetName));
            result.add(new Listing(site,p.name(),p.scopeKey(),e.gatewayHostId(),writable,version(versions,p.id(),current.packageId()),version(versions,p.id(),live),names));
        }
        return result;
    }
    private static String version(Map<String,Version> versions,String project,String id) {
        if(id==null)return null;
        var v=versions.get(id);return v!=null && project.equals(v.projectId())?v.version():null;
    }
}
