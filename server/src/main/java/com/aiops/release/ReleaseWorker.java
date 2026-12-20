package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ReleaseWorker {
    private static final String PROGRAM;
    static {
        try (var stream = ReleaseWorker.class.getResourceAsStream("/remote/project_release.py")) {
            PROGRAM = Base64.getEncoder().encodeToString(java.util.Objects.requireNonNull(stream).readAllBytes());
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    private final ReleaseService service;
    private final ManagedExecutor managed;
    private final HostService hosts;
    private final SshExecutor ssh;
    private final UserRepositories.UserRepo users;
    private final JdbcClient db;
    private final TaskExecutor pool;
    private final ObjectMapper json;
    private final Set<String> dispatched = ConcurrentHashMap.newKeySet();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.DistributedLeaseService leases;

    private volatile boolean ready;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ReleaseWorker.class);

    public ReleaseWorker(ReleaseService service, ManagedExecutor managed, HostService hosts, SshExecutor ssh,
                         UserRepositories.UserRepo users, JdbcClient db, ObjectMapper json,
                         @Qualifier("scheduledWorkExecutor") TaskExecutor pool) {
        this.service=service;
        this.managed=managed;
        this.hosts=hosts;
        this.ssh=ssh;
        this.users=users;
        this.db=db;
        this.json=json;
        this.pool=pool;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        // H2 test contexts use Hibernate-generated tables. Production checks migration 106 at startup.
        if (!db.sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_NAME)='release_run' AND LOWER(TABLE_SCHEMA)=LOWER(SCHEMA())")
            .query(Integer.class).optional().orElse(0).equals(1)) return;
        ready=true;
        recoverRuns();
    }

    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void checkAbandoned() {
        if (ready && leases != null) recoverRuns();
    }

    private void recoverRuns() {
        for (var row : db.sql("SELECT id FROM release_run WHERE status='RUNNING'").query(String.class).list()) {
            Runnable recover = () -> {
                var run = service.run(row);
                if (!"RUNNING".equals(run.status())) return;
                boolean sent = "切换与验收".equals(run.stage());
                service.finish(run,service.target(run.targetId()),sent ? "UNKNOWN" : "FAILED",sent ? "待核实" : "已中断",
                    sent ? "发布进程已停止，请核对目标端执行回执" : "发布在切换前中断，可重新安排");
            };
            if (leases == null) recover.run();
            else leases.recoverKnownExpired("release:" + row, recover);
        }
    }

    @Scheduled(fixedDelay=2000,initialDelay=5000)
    public void tick() {
        if (!ready || dispatched.size() >= 4) return;
        long overdue=ReleaseService.now()-300_000;
        var expired=db.sql("SELECT r.id FROM release_run r JOIN release_review v ON v.run_id=r.id WHERE r.status='REVIEW' AND v.immediate_request=FALSE AND r.scheduled_ms<? LIMIT 8")
            .param(overdue).query(String.class).list();
        for (String id:expired) {
            if (db.sql("UPDATE release_run SET status='RUNNING',stage='复核超时' WHERE id=? AND status='REVIEW'").param(id).update()==1) {
                var run=service.run(id);
                service.finish(run,service.target(run.targetId()),"MISSED","已错过","预约窗口内未完成团队复核");
            }
        }
        var due = db.sql("SELECT id FROM release_run WHERE status='PENDING' AND scheduled_ms<=? ORDER BY scheduled_ms,id LIMIT 4")
            .param(ReleaseService.now()).query(String.class).list();
        for (String id : due) {
            if (dispatched.size() >= 4 || !dispatched.add(id)) continue;
            try {
                pool.execute(() -> {
                    try { execute(id); }
                    catch (RuntimeException e) { log.error("发布处理异常 {}",id,e); }
                    finally { dispatched.remove(id); }
                });
            } catch (RuntimeException e) { dispatched.remove(id); throw e; }
        }
    }

    private void stage(String id, String value) {
        db.sql("UPDATE release_run SET stage=? WHERE id=? AND status='RUNNING'").params(value,id).update();
    }

    static String command(String action, ReleaseService.Run run, ReleaseService.Project p, ReleaseService.Target t, ReleaseService.Artifact pkg) {
        // All arguments originate from validated project records. Quote again at the transport boundary.
        return "python3 -c 'import base64;exec(base64.b64decode(\"" + PROGRAM + "\"))' " +
            java.util.stream.Stream.of(action,t.id(),run.id(),p.kind(),pkg.digest(),Integer.toString(t.port()),
                Integer.toString(t.innerPort()),t.healthPath()).map(s -> "'" + s.replace("'","'\\''") + "'")
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private void execute(String id) {
        if (leases == null) { executeOwned(id,null); return; }
        leases.reserveWork("release:" + id).ifPresent(lease -> {
            try { leases.runWhileOwned(lease, () -> { executeOwned(id,lease); return null; }); }
            finally { leases.releaseWork(lease); }
        });
    }

    private void commit(com.aiops.config.DistributedLeaseService.LeaseHandle lease, Runnable action) {
        if(lease == null) action.run();
        else leases.writeWhileOwned(lease,action);
    }

    private void executeOwned(String id, com.aiops.config.DistributedLeaseService.LeaseHandle lease) {
        long at=ReleaseService.now();
        if (db.sql("UPDATE release_run SET status='RUNNING',started_ms=?,stage='预检' WHERE id=? AND status='PENDING'")
            .params(at,id).update()!=1) return;
        var r=service.run(id);
        var t=service.target(r.targetId());
        if (at-r.scheduledMs()>300_000) {
            service.finish(r,t,"MISSED","已错过","已超过五分钟调度宽限，请重新预约");
            return;
        }
        boolean switching=false;
        String phase="预检";
        try {
            SysUser actor=users.findById(r.actorId()).filter(u -> r.actor().equals(u.getUsername()))
                .orElseThrow(() -> new BizException(403,"发布账号已失效"));
            service.checkTarget(t,actor);
            service.checkReviewer(r,t);
            var p=service.project(t.projectId());
            var pkg=service.artifact(r.packageId());
            var host=hosts.require(t.hostId());
            managed.writeRelease(t.hostId(),r.actor(),"准备项目发布目录",command("prepare",r,p,t,pkg),30);
            phase="推送";
            if(lease!=null) leases.requireWorkLease(lease);
            stage(id,phase);
            service.checkTarget(t,actor);
            try (var in=Files.newInputStream(service.file(pkg))) {
                ssh.uploadFile(host,hosts.decryptPassword(host),"/opt/opsmind-publish/"+t.id()+"/"+id+".package",in,pkg.sizeBytes());
            }
            service.checkTarget(t,actor);
            commit(lease, () -> stage(id,"切换与验收"));
            service.checkReviewer(r,t);
            switching=true;
            String result=managed.writeRelease(t.hostId(),r.actor(),"发布 "+p.name()+" "+pkg.version(),command("apply",r,p,t,pkg),300);
            commit(lease, () -> receipt(r,t,result));
        } catch (Exception e) {
            String reason=e.getMessage()==null ? "目标机未返回结果" : e.getMessage();
            boolean uncertain = switching;
            String failedPhase = phase;
            commit(lease, () -> service.finish(r,t,uncertain ? "UNKNOWN" : "FAILED",uncertain ? "待核实" : failedPhase+"失败",reason));
        }
    }

    private void receipt(ReleaseService.Run r,ReleaseService.Target t,String result) {
        if (result == null || result.isBlank()) throw new BizException(409,"目标机未返回发布回执");
        var node=json.readTree(result);
        String status=node.path("status").asText("");
        if (!java.util.Set.of("SUCCESS","FAILED","INTERRUPTED","ROLLED_BACK","ROLLBACK_ERR").contains(status)) throw new BizException(409,"目标端尚无确定结果");
        service.finish(r,t,status,node.path("stage").asText("执行结束"),node.path("detail").asText(""));
    }

    void reconcile(SysUser actor,String id) {
        var r=service.run(id);
        var t=service.target(r.targetId());
        service.checkTarget(t,actor);
        if (!"UNKNOWN".equals(r.status())) throw new BizException(409,"仅待核实的发布需要读取回执");
        var project = service.project(t.projectId());
        var artifact = service.artifact(r.packageId());
        String result=managed.writeRelease(t.hostId(),actor.getUsername(),"核实项目发布回执",
            command("status",r,project,t,artifact),30);
        if (result != null && !result.isBlank() && "NEEDS_ROLLBACK".equals(json.readTree(result).path("status").asText())) {
            SysUser original = users.findById(r.actorId()).filter(u -> r.actor().equals(u.getUsername()))
                .orElseThrow(() -> new BizException(403,"原发布账号已失效，无法自动恢复"));
            service.checkTarget(t, original);
            service.checkReviewer(r,t);
            result = managed.writeRelease(t.hostId(),actor.getUsername(),"恢复中断的发布切换",
                command("repair",r,project,t,artifact),240);
        }
        receipt(r,t,result);
    }
}
