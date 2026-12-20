package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class WebsiteClusterWorker {
    private final JdbcClient db;
    private final WebsiteClusterService sites;
    private final ReleaseService releases;
    private final WebsiteClusterRemote remote;
    private final UserRepositories.UserRepo users;
    private final TransactionTemplate tx;
    private final TaskExecutor pool;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private DistributedLeaseService leases;
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    private <T> T owned(String id, java.util.function.Function<LeaseHandle,T> task) {
        if (!active.add(id)) throw new BizException(409,"集群正在执行其他步骤");
        try {
            if (leases == null) return task.apply(null);
            var lease = leases.reserveWork("website-step:" + id)
                .orElseThrow(() -> new BizException(409,"集群步骤已由其他节点领取"));
            try { return leases.runWhileOwned(lease, () -> task.apply(lease)); }
            finally { leases.releaseWork(lease); }
        } finally { active.remove(id); }
    }

    private void commit(LeaseHandle lease,Runnable change) {
        if (lease == null) tx.executeWithoutResult(ignored -> change.run());
        else leases.writeWhileOwned(lease,change);
    }

    private final Set<String> dispatched=ConcurrentHashMap.newKeySet();
    private volatile boolean ready;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(WebsiteClusterWorker.class);
    record Due(String clusterId,String requestId) {}
    record Cleanup(String clusterId,String requestId,String targetId,String cleanupRequest) {}
    private static class NodeFailure extends RuntimeException {
        final String targetId;
        NodeFailure(WebsiteClusterService.Member n,RuntimeException cause) {
            super("节点 "+n.hostName()+"："+reason(cause),cause);targetId=n.targetId();
        }
    }

    WebsiteClusterWorker(JdbcClient db,WebsiteClusterService sites,ReleaseService releases,WebsiteClusterRemote remote,
                         UserRepositories.UserRepo users,TransactionTemplate tx,@Qualifier("scheduledWorkExecutor") TaskExecutor pool) {
        this.db=db;this.sites=sites;this.releases=releases;this.remote=remote;this.users=users;this.tx=tx;this.pool=pool;
    }
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        ready=db.sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_NAME)='release_website_request' AND LOWER(TABLE_SCHEMA)=LOWER(SCHEMA())")
            .query(Integer.class).single()==1;
    }
    @Scheduled(fixedDelay=2000,initialDelay=6500)
    public void tick() {
        if(!ready || dispatched.size()>=2)return;
        var due=db.sql("""
            SELECT r.cluster_id,r.id AS request_id FROM release_website_request r JOIN release_website_cluster c ON c.current_request=r.id
            WHERE r.status IN ('QUEUED','DEPLOYING','ACTIVATING') ORDER BY r.updated_ms,r.id LIMIT 8
            """).query(Due.class).list();
        for(var item:due) {
            if(dispatched.size()>=2)break;
            if(!dispatched.add(item.clusterId()))continue;
            try {
                pool.execute(()->{
                    try {step(item);}
                    catch(RuntimeException ex){LOG.error("集群发布调度失败 {}",item.requestId(),ex);}
                    finally {dispatched.remove(item.clusterId());}
                });
            }catch(RuntimeException ex){dispatched.remove(item.clusterId());throw ex;}
        }
        if(dispatched.size()<2)dispatchCleanup();
    }
    private void dispatchCleanup() {
        var rows=db.sql("""
            SELECT r.cluster_id,n.request_id,n.target_id,n.cleanup_request FROM release_website_node n
            JOIN release_website_request r ON n.request_id=r.id
            JOIN release_website_cluster c ON c.id=r.cluster_id JOIN release_website_request current_op ON current_op.id=c.current_request
            WHERE n.cleanup_due<=? AND current_op.status NOT IN ('UNKNOWN','ACTIVATING')
            ORDER BY n.cleanup_due,n.request_id,n.target_id LIMIT 4
            """).param(ReleaseService.now()).query(Cleanup.class).list();
        for(var row:rows) {
            if(!dispatched.add(row.clusterId()))continue;
            try {
                pool.execute(()->{
                    try {cleanup(row);}
                    catch(RuntimeException e) {
                        db.sql("UPDATE release_website_node SET cleanup_due=? WHERE request_id=? AND target_id=? AND cleanup_request=?")
                            .params(ReleaseService.now()+300000,row.requestId(),row.targetId(),row.cleanupRequest()).update();
                        LOG.warn("网站集群节点回源待回收 {} / {}：{}",row.clusterId(),row.targetId(),reason(e));
                    } finally {dispatched.remove(row.clusterId());}
                });
            }catch(RuntimeException e){dispatched.remove(row.clusterId());throw e;}
            return;
        }
    }
    void cleanup(Cleanup task) {
        owned(task.clusterId(),lease -> { cleanupOwned(task,lease); return null; });
    }
    private void cleanupOwned(Cleanup task, LeaseHandle lease) {
            var s=sites.entry(task.clusterId(),false);
            if(task.requestId().equals(s.activeRequest()) ||
                Set.of("UNKNOWN","ACTIVATING").contains(sites.request(s.currentRequest()).status()))return;
            boolean stillDue=db.sql("SELECT COUNT(*) FROM release_website_node WHERE request_id=? AND target_id=? AND cleanup_request=? AND relay_removed=FALSE")
                .params(task.requestId(),task.targetId(),task.cleanupRequest()).query(Integer.class).single()==1;
            if(!stillDue)return;
            var consent=sites.request(task.cleanupRequest());var target=releases.target(task.targetId());
            var actor=user(consent.actorId(),consent.actor());releases.checkTarget(target,actor);
            if(!target.projectId().equals(s.projectId()))throw new BizException(409,"回收目标不属于原项目");
            if(releases.project(s.projectId()).scopeKey().startsWith("team:")) {
                if(consent.reviewerId()==null || consent.reviewerId()==consent.actorId())throw new BizException(403,"回收缺少团队授权");
                releases.checkTarget(target,user(consent.reviewerId(),consent.reviewer()));
            }
            remote.retireRelay(s.id(),task.requestId(),target.hostId(),actor.getUsername());
        commit(lease,()->{
            var locked=sites.entry(task.clusterId(),true);
            if(task.requestId().equals(locked.activeRequest())) throw new BizException(409,"入口版本已变化");
            db.sql("UPDATE release_website_node SET cleanup_request=NULL,cleanup_due=NULL,relay_removed=TRUE WHERE request_id=? AND target_id=? AND cleanup_request=?")
                .params(task.requestId(),task.targetId(),task.cleanupRequest()).update();
        });
    }
    private SysUser user(long id,String username) {
        return users.findById(id).filter(u->username.equals(u.getUsername()) && Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(()->new BizException(403,"集群变更账号已失效"));
    }
    private SysUser reviewer(WebsiteClusterService.Entry s,WebsiteClusterService.Request r) {
        if(!releases.project(s.projectId()).scopeKey().startsWith("team:"))return null;
        if(r.reviewerId()==null || r.reviewerId()==r.actorId())throw new BizException(403,"缺少独立的团队复核");
        var other=user(r.reviewerId(),r.reviewer());sites.checkAccess(s,r,other,true);return other;
    }
    void step(Due due) {
        owned(due.clusterId(), lease -> { runStep(due,lease); return null; });
    }
    private void runStep(Due due, LeaseHandle lease) {
        try {
            advance(due,lease);
        } catch(RuntimeException e) {
            // A sub-transaction may be rollback-only. Persist the outcome in a fresh transaction.
            commit(lease, () -> {
                var site=sites.entry(due.clusterId(),true);
                if(!due.requestId().equals(site.currentRequest()))return;
                var req=sites.request(site.currentRequest());
                if(!Set.of("QUEUED","DEPLOYING","ACTIVATING").contains(req.status()))return;
                if(e instanceof NodeFailure node) {
                    db.sql("UPDATE release_website_node SET status='FAILED',detail=? WHERE request_id=? AND target_id=?")
                        .params(reason(e),req.id(),node.targetId).update();
                }
                String status=req.status().equals("ACTIVATING")?"UNKNOWN":"FAILED";
                change(req.id(),status,(status.equals("UNKNOWN")?"入口结果待核实：":"发布未完成：")+reason(e));
                if("FAILED".equals(status) && "DEPLOY".equals(req.operation()))retireCandidate(req.id());
            });
        }
    }
    private void complete(LeaseHandle lease, WebsiteClusterService.Entry snapshot,
                          WebsiteClusterService.Request request, Runnable write) {
        commit(lease, () -> {
            var current=sites.entry(snapshot.id(),true);
            sites.expect(current,request.id());
            var latest=sites.request(request.id());
            if (!latest.status().equals(request.status()) || !java.util.Objects.equals(snapshot.activeRequest(),current.activeRequest()))
                throw new BizException(409,"集群状态已变化，请核实当前版本");
            sites.checkAccess(current,latest,user(latest.actorId(), latest.actor()),true);
            reviewer(current,latest);
            write.run();
        });
    }

    private void advance(Due due, LeaseHandle lease) {
        var s=sites.entry(due.clusterId(),false);
        if(!due.requestId().equals(s.currentRequest()))return;
        var r=sites.request(s.currentRequest());
        if(!Set.of("QUEUED","DEPLOYING","ACTIVATING").contains(r.status()))return;
        var actor=user(r.actorId(),r.actor());sites.checkAccess(s,r,actor,true);
        var other=reviewer(s,r);sites.checkGroup(s,r);
        if("QUEUED".equals(r.status())) {
            complete(lease,s,r,()->change(r.id(),"WITHDRAW".equals(r.operation())?"ACTIVATING":"DEPLOYING","开始处理已授权的变更")); return;
        }
        if("ACTIVATING".equals(r.status())) {
            if("WITHDRAW".equals(r.operation())) {
                remote.remove(s,r.actor());
                complete(lease,s,r,()->withdrawn(s,r));
            } else {
                var members=sites.members(r.id());
                if(members.size()<2 || members.stream().anyMatch(m->!"VERIFIED".equals(m.status())))
                    throw new BizException(409,"尚有成员未验收");
                remote.activate(s,r,members,releases.artifact(r.packageId()));
                complete(lease,s,r,()->live(s,r,"所有成员和统一入口均通过同一版本验收"));
            }
            return;
        }
        for(var n:sites.members(r.id())) {
            if("VERIFIED".equals(n.status()))continue;
            try {advanceNode(s,r,n,actor,other,lease);}
            catch(RuntimeException ex){throw new NodeFailure(n,ex);}
            return;
        }
        complete(lease,s,r,()->change(r.id(),"ACTIVATING","正在从入口逐节点核实并切换版本"));
    }
    private void advanceNode(WebsiteClusterService.Entry s,WebsiteClusterService.Request r,WebsiteClusterService.Member n,
                             SysUser actor,SysUser other, LeaseHandle lease) {
        if(n.runId()==null) {
            var pkg=releases.artifact(r.packageId());
            if(!pkg.available())throw new BizException(409,"待发布业务包已归档");
            remote.origin(s,n,r.actor());
            complete(lease,s,r,()->{
            String child=UUID.nameUUIDFromBytes((r.id()+":"+n.targetId()).getBytes(StandardCharsets.UTF_8)).toString();
            String run=releases.scheduleClusterNode(actor,other,n.targetId(),r.packageId(),child,r.id());
            db.sql("UPDATE release_website_node SET run_id=?,status='RUNNING',detail='等待原站版本验收' WHERE request_id=? AND target_id=?")
                .params(run,r.id(),n.targetId()).update();
            change(r.id(),"DEPLOYING","正在发布节点 "+n.hostName());
            });return;
        }
        var run=releases.run(n.runId());
        if(!run.packageId().equals(r.packageId()) || !run.targetId().equals(n.targetId()))throw new IllegalStateException("节点发布记录不一致");
        if(!"SUCCESS".equals(run.status())) {
            complete(lease,s,r,()->{
            if(Set.of("PENDING","RUNNING","REVIEW","UNKNOWN").contains(run.status())) {
                change(r.id(),"DEPLOYING","节点 "+n.hostName()+"："+run.stage()+("UNKNOWN".equals(run.status())?"；请在该节点发布记录核实回执":""));
                return;
            }
            db.sql("UPDATE release_website_node SET status=?,detail=? WHERE request_id=? AND target_id=?")
                .params(run.status(),shortText(run.detail()),r.id(),n.targetId()).update();
            change(r.id(),"FAILED","节点 "+n.hostName()+" 未通过："+run.detail());retireCandidate(r.id());
            });return;
        }
        remote.relay(s,r,n,releases.artifact(r.packageId()));
        complete(lease,s,r,()->{
        db.sql("UPDATE release_website_node SET status='VERIFIED',detail='原站版本和不可变回源目录已确认' WHERE request_id=? AND target_id=?")
            .params(r.id(),n.targetId()).update();
        change(r.id(),"DEPLOYING","已验收 "+n.hostName());
        });
    }
    private static String shortText(String text) {
        return text==null?"":text.substring(0,Math.min(490,text.length()));
    }
    private static String reason(Exception e){return e.getMessage()==null?"远端未返回明确回执":shortText(e.getMessage());}
    private void change(String id,String status,String detail) {
        db.sql("UPDATE release_website_request SET status=?,detail=?,updated_ms=? WHERE id=?")
            .params(status,shortText(detail),ReleaseService.now(),id).update();
        if("FAILED".equals(status))sites.releaseUnusedGateway(id);
    }
    private void live(WebsiteClusterService.Entry s,WebsiteClusterService.Request r,String detail) {
        db.sql("UPDATE release_website_cluster SET active_request=? WHERE id=?").params(r.id(),s.id()).update();change(r.id(),"LIVE",detail);
        retireSuperseded(s,r.id(),r.id(),s.activeRequest());
    }
    private void withdrawn(WebsiteClusterService.Entry s,WebsiteClusterService.Request r) {
        db.sql("UPDATE release_website_cluster SET active_request=NULL,gateway_slot=NULL WHERE id=?").param(s.id()).update();
        change(r.id(),"WITHDRAWN","集群入口已撤下，节点发布环境保留");
        retireSuperseded(s,r.id(),null,null);
    }
    private void retireCandidate(String request) {
        db.sql("""
            UPDATE release_website_node SET cleanup_request=?,cleanup_due=? WHERE request_id=? AND relay_removed=FALSE
            AND run_id IN (SELECT id FROM release_run WHERE status='SUCCESS')
            """)
            .params(request,ReleaseService.now(),request).update();
    }
    private void retireSuperseded(WebsiteClusterService.Entry s,String consent,String keep,String previous) {
        db.sql("""
            UPDATE release_website_node SET cleanup_request=?,cleanup_due=?
            WHERE request_id IN (SELECT id FROM release_website_request WHERE cluster_id=? AND operation='DEPLOY')
            AND request_id<>? AND request_id<>? AND run_id IN (SELECT id FROM release_run WHERE status='SUCCESS') AND relay_removed=FALSE
            """).params(consent,ReleaseService.now(),s.id(),keep==null?"":keep,previous==null?"":previous).update();
    }

    public WebsiteClusterService.Site reconcile(String id,String expected,SysUser operator) {
        return owned(id,lease->{
            var snapshot=sites.entry(id,false);
            sites.expect(snapshot,expected);
            var request=sites.request(snapshot.currentRequest());
            sites.checkAccess(snapshot,request,operator,true);
            if(!"UNKNOWN".equals(request.status()))throw new BizException(409,"仅结果待核实的入口需要核实");
            var receipt=remote.probe(snapshot,operator.getUsername());
            return tx.execute(ignored->{
            if(lease!=null)leases.requireWorkLease(lease);
            var s=sites.entry(id,true);sites.expect(s,expected);var r=sites.request(s.currentRequest());
            sites.checkAccess(s,r,operator,true);
            if(!"UNKNOWN".equals(r.status()))throw new BizException(409,"仅结果待核实的入口需要核实");
            if(!receipt.has("present") || !receipt.get("present").isBoolean())throw new BizException(409,"远端未报告入口是否存在");
            if(!receipt.get("present").asBoolean()) {
                if("WITHDRAW".equals(r.operation()))withdrawn(s,r);
                else {
                    db.sql("UPDATE release_website_cluster SET active_request=NULL WHERE id=?").param(id).update();
                    change(r.id(),"FAILED","核实到入口未启用，允许重新提交");
                    retireSuperseded(s,r.id(),null,null);
                }
            } else {
                String installed=receipt.path("requestId").asText("");
                if("DEPLOY".equals(r.operation()) && installed.equals(r.id()) &&
                    releases.artifact(r.packageId()).digest().equals(receipt.path("digest").asText(""))) {
                    live(s,r,receipt.path("healthy").asBoolean(false)?"已核实本次版本在入口生效":"入口运行本次版本，部分成员当前健康检查异常");
                }else if(s.activeRequest()!=null && s.activeRequest().equals(installed) &&
                    releases.artifact(sites.request(s.activeRequest()).packageId()).digest().equals(receipt.path("digest").asText(""))) {
                    change(r.id(),"FAILED","远端仍运行上一版入口；本次变更未生效");
                    if("DEPLOY".equals(r.operation()))retireCandidate(r.id());
                }else throw new BizException(409,"入口实际版本与当前及上一版申请都不匹配，已保留待核实状态");
            }
            return sites.view(id);
            });
        });
    }
}
