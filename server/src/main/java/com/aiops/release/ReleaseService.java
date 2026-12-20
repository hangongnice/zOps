package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.notice.NoticeService;
import com.aiops.upload.UploadSession;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipFile;
import java.util.jar.JarFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

@Service
public class ReleaseService {
    public record Project(String id, String scopeKey, String name, String kind) {}
    public record Target(String id, String projectId, String name, long hostId, String hostBinding,
                         int port, int innerPort, String healthPath, String lastGood) {}
    public record Artifact(String id, String projectId, String version, String filename, String digest,
                           long sizeBytes, String uploader, long createdMs, boolean available) {}
    public record Run(String id, String targetId, String packageId, long actorId, String actor,
                      long scheduledMs, Long startedMs, Long endedMs, String status, String stage,
                      String detail, boolean recovery) {}
    public record Review(String runId, boolean immediateRequest, Long reviewerId, String reviewer, Long reviewedMs, String note) {}
    public record Overview(List<Project> projects, List<Target> targets, List<Artifact> packages, List<Run> runs, List<Review> reviews, boolean writable, boolean releaseEnabled) {}
    public record TargetForm(String name, long hostId, int port, int innerPort, String healthPath) {}
    private final JdbcClient db;
    private final HostService hosts;
    private final ManagedExecutor managed;
    private final SystemConfigService config;
    private final DeployGrantService grants;
    private final NoticeService notices;
    private final com.aiops.team.TeamService teams;
    private final Path storage;
    private final long quota;

    public ReleaseService(JdbcClient db, HostService hosts, ManagedExecutor managed, SystemConfigService config,
                          DeployGrantService grants, NoticeService notices, com.aiops.team.TeamService teams,
                          @Value("${aiops.storage.upload-dir:uploads}") String root,
                          @Value("${aiops.upload.owner-quota-bytes:10737418240}") long quota) {
        this.db = db;
        this.hosts = hosts;
        this.managed = managed;
        this.config = config;
        this.grants = grants;
        this.notices = notices;
        this.teams = teams;
        this.storage = Path.of(root).toAbsolutePath().normalize().resolve("release-packages");
        this.quota = quota;
    }

    static String id() { return UUID.randomUUID().toString(); }
    static long now() { return System.currentTimeMillis(); }
    static String label(String raw, int max) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty() || s.length() > max || s.chars().anyMatch(Character::isISOControl))
            throw new BizException(400, "名称或版本为空、过长或含控制字符");
        return s;
    }

    String scope(Host h) {
        return scope(h,config.personalMode());
    }

    static String scope(Host h,boolean personal) {
        return !personal && h.getTeamId()!=null ? "team:"+h.getTeamId() : "user:"+h.getCreatedBy();
    }

    boolean writable(SysUser actor,long hostId) {
        return managed.isReleaseEnabled() && grants.canMakeChanges(actor,hostId);
    }

    static String binding(Host h) {
        String endpoint = List.of(h.getHost(), Integer.toString(h.getPort()), h.getUsername(),
            java.util.Objects.toString(h.getHostKeyFp(), "")).toString();
        return HexFormat.of().formatHex(sha().digest(endpoint.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    Host context(long hostId, SysUser u, boolean write) {
        Host h = hosts.require(hostId);
        hosts.assertCanView(h, u.getUsername());
        if (write) managed.assertReleaseWritable(hostId, u.getUsername());
        return h;
    }

    Project project(String id) {
        return db.sql("SELECT * FROM release_project WHERE id=?").param(id).query(Project.class).optional()
            .orElseThrow(() -> new BizException(404, "项目不存在"));
    }

    Project scoped(String projectId, Host host) {
        Project p = project(projectId);
        if (!p.scopeKey().equals(scope(host))) throw new BizException(404, "项目不属于当前空间");
        return p;
    }

    Target target(String id) {
        return db.sql("SELECT * FROM release_target WHERE id=?").param(id).query(Target.class).optional()
            .orElseThrow(() -> new BizException(404, "环境不存在"));
    }

    Artifact artifact(String id) {
        return db.sql("SELECT * FROM release_package WHERE id=?").param(id).query(Artifact.class).optional()
            .orElseThrow(() -> new BizException(404, "业务包不存在"));
    }

    Run run(String id) {
        return db.sql("SELECT * FROM release_run WHERE id=?").param(id).query(Run.class).optional()
            .orElseThrow(() -> new BizException(404, "发布记录不存在"));
    }

    public Overview overview(long hostId, SysUser actor) {
        Host h = context(hostId, actor, false);
        String scope = scope(h);
        String projects = "SELECT id FROM release_project WHERE scope_key=?";
        String targets = "SELECT id FROM release_target WHERE project_id IN (" + projects + ")";
        return new Overview(db.sql("SELECT * FROM release_project WHERE scope_key=? ORDER BY name").param(scope).query(Project.class).list(),
            db.sql("SELECT * FROM release_target WHERE project_id IN (" + projects + ") ORDER BY name").param(scope).query(Target.class).list(),
            db.sql("SELECT * FROM release_package WHERE project_id IN (" + projects + ") ORDER BY created_ms DESC").param(scope).query(Artifact.class).list(),
            db.sql("SELECT * FROM release_run WHERE target_id IN (" + targets + ") ORDER BY scheduled_ms DESC, id DESC LIMIT 300").param(scope).query(Run.class).list(),
            db.sql("SELECT rr.* FROM release_review rr JOIN release_run r ON rr.run_id=r.id WHERE r.target_id IN ("+targets+") ORDER BY r.scheduled_ms DESC,r.id DESC LIMIT 300").param(scope).query(Review.class).list(),
            writable(actor,hostId), managed.isReleaseEnabled());
    }

    String create(SysUser actor, long hostId, String name, String kind) {
        Host host = context(hostId, actor, true);
        if (kind == null || !List.of("ZIP","JAR","DOCKER").contains(kind)) throw new BizException(400, "业务包类型无效");
        String id = id();
        try { db.sql("INSERT INTO release_project(id,scope_key,name,kind) VALUES(?,?,?,?)")
            .params(id,scope(host),label(name,80),kind).update(); }
        catch (DuplicateKeyException e) { throw new BizException(409, "该空间已有同名项目"); }
        return id;
    }

    String addTarget(SysUser u, String projectId, TargetForm form) {
        Host host = context(form.hostId(), u, true);
        Project project = scoped(projectId, host);
        if (form.port() < 1 || form.port() > 65535 || form.healthPath() == null ||
            !form.healthPath().matches("/[a-zA-Z0-9_./~-]{0,158}") || form.healthPath().contains("//") || form.healthPath().contains(".."))
            throw new BizException(400, "请填写有效端口和本站健康检查路径");
        int inner = "DOCKER".equals(project.kind()) ? form.innerPort() : form.port();
        if (inner < 1 || inner > 65535) throw new BizException(400, "容器端口无效");
        String id = id();
        try { db.sql("INSERT INTO release_target(id,project_id,name,host_id,host_binding,port,inner_port,health_path) VALUES(?,?,?,?,?,?,?,?)")
            .params(id,projectId,label(form.name(),64),host.getId(),binding(host),form.port(),inner,form.healthPath()).update(); }
        catch (DuplicateKeyException e) { throw new BizException(409, "该项目已有同名环境，或主机端口已登记"); }
        return id;
    }

    Project uploadProject(SysUser actor, Long anchor, String projectId, String filename) {
        if (anchor == null) throw new BizException(400, "请选择所属主机");
        Project p = scoped(projectId,context(anchor,actor,true));
        String suffix = switch (p.kind()) { case "ZIP" -> ".zip"; case "JAR" -> ".jar"; default -> ".tar"; };
        if (filename == null || !filename.toLowerCase(java.util.Locale.ROOT).endsWith(suffix))
            throw new BizException(400,"该项目需要 " + suffix + " 文件");
        return p;
    }

    static void checkFile(Path file, String kind) throws IOException {
        switch (kind) {
            case "ZIP" -> {
                try (ZipFile zip = new ZipFile(file.toFile())) {
                    if (zip.getEntry("index.html") == null || zip.getEntry("index.html").isDirectory())
                        throw new BizException(400,"静态 ZIP 根目录缺少 index.html");
                }
            }
            case "JAR" -> {
                try (JarFile jar = new JarFile(file.toFile(), false)) {
                    if (jar.getManifest() == null || jar.getManifest().getMainAttributes().getValue("Main-Class") == null)
                        throw new BizException(400,"JAR 缺少 Main-Class 入口");
                }
            }
            case "DOCKER" -> {
                try (var tar = new TarArchiveInputStream(Files.newInputStream(file))) {
                    org.apache.commons.compress.archivers.tar.TarArchiveEntry entry;
                    while ((entry = tar.getNextEntry()) != null) {
                        if (entry.isFile() && "manifest.json".equals(entry.getName())) return;
                    }
                    throw new BizException(400,"需要 docker save 导出的单镜像 TAR");
                }
            }
            default -> throw new BizException(400,"未知业务包类型");
        }
    }

    Path file(Artifact item) { return storage.resolve(UUID.fromString(item.id()).toString()); }

    synchronized Map<String,Object> store(SysUser u, UploadSession session, Path merged, String projectId, String version) {
        Project p = uploadProject(u, session.getTargetHostId(), projectId, session.getFileName());
        version = label(version,64);
        long used = db.sql("SELECT COALESCE(SUM(size_bytes),0) FROM release_package WHERE available=TRUE AND project_id IN (SELECT id FROM release_project WHERE scope_key=?)")
            .param(p.scopeKey()).query(Long.class).single();
        if (session.getFileSize() > quota - used) throw new BizException(413,"业务包存储额度不足");
        Path dest = storage.resolve(UUID.fromString(session.getId()).toString());
        try {
            checkFile(merged, p.kind());
            var digest = sha();
            try (var stream = new java.security.DigestInputStream(Files.newInputStream(merged), digest)) {
                stream.transferTo(java.io.OutputStream.nullOutputStream());
            }
            Files.createDirectories(storage);
            Files.move(merged, dest, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try {
                db.sql("INSERT INTO release_package(id,project_id,version,filename,digest,size_bytes,uploader,created_ms) VALUES(?,?,?,?,?,?,?,?)")
                    .params(session.getId(),p.id(),version,session.getFileName(),HexFormat.of().formatHex(digest.digest()),session.getFileSize(),u.getUsername(),now()).update();
            } catch (RuntimeException e) {
                Files.deleteIfExists(dest);
                if (e instanceof DuplicateKeyException) throw new BizException(409,"该项目版本已经入库，请更换版本号");
                throw e;
            }
            return Map.of("packageId",session.getId());
        } catch (IOException e) { throw new BizException(400,"业务包无法读取、校验或保存：" + e.getMessage()); }
    }

    public Map<String,Object> completeUpload(SysUser u, UploadSession s, Path merged) {
        String[] pair = s.getRemotePath().split("/",2);
        return store(u,s,merged,pair[0],pair[1]);
    }

    public void checkUpload(SysUser u, Long host, String key, String filename) {
        String[] pair = key == null ? new String[0] : key.split("/",2);
        if (pair.length != 2) throw new BizException(400,"请选择项目并填写版本");
        label(pair[1],64);
        uploadProject(u,host,pair[0],filename);
    }

    public boolean uploaded(String id) {
        return db.sql("SELECT COUNT(*) FROM release_package WHERE id=?").param(id).query(Integer.class).single() > 0;
    }

    Artifact lockPackage(String id) {
        return db.sql("SELECT * FROM release_package WHERE id=? FOR UPDATE").param(id).query(Artifact.class).optional()
            .orElseThrow(() -> new BizException(404,"业务包不存在"));
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void archive(SysUser user, long hostId, String id) {
        Host h = context(hostId,user,true);
        Artifact pkg = lockPackage(id);
        scoped(pkg.projectId(),h);
        if (db.sql("""
                SELECT COUNT(*) FROM release_website_cluster c JOIN release_website_request r
                ON c.active_request=r.id OR c.current_request=r.id
                WHERE r.package_id=? AND (c.active_request=r.id OR r.status IN ('REVIEW','QUEUED','DEPLOYING','ACTIVATING','UNKNOWN'))
                """).param(id).query(Integer.class).single()>0)
            throw new BizException(409,"活动网站集群或待处理的集群请求仍在使用该包");
        if (db.sql("SELECT COUNT(*) FROM release_target WHERE last_good=?").param(id).query(Integer.class).single() > 0 ||
                db.sql("SELECT COUNT(*) FROM release_run WHERE package_id=? AND active_target IS NOT NULL").param(id).query(Integer.class).single()>0)
            throw new BizException(409,"环境的最后成功版本或活动计划仍在使用该包");
        db.sql("UPDATE release_package SET available=FALSE WHERE id=?").param(id).update();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                public void afterCommit() {
                    try { Files.deleteIfExists(file(pkg)); }
                    catch (IOException e) { throw new BizException(500,"包已归档，但磁盘文件未清除，可重试清理"); }
                }
            });
    }

    void checkTarget(Target t, SysUser u) {
        Host h = context(t.hostId(),u,true);
        scoped(t.projectId(),h);
        if (!t.hostBinding().equals(binding(h))) throw new BizException(409,"主机连接身份已变更，请登记新的发布环境");
    }

    @Transactional
    public String schedule(SysUser u, String targetId, String packageId, Long scheduled, boolean recovery, String requestId) {
        return schedule(u,targetId,packageId,scheduled,recovery,requestId,true);
    }

    private String schedule(SysUser u,String targetId,String packageId,Long scheduled,boolean recovery,String requestId,boolean notifyReviewers) {
        Target t = target(targetId);
        checkTarget(t,u);
        Artifact pkg = lockPackage(packageId);
        if (!t.projectId().equals(pkg.projectId())) throw new BizException(400,"业务包与环境分属不同项目");
        if (!pkg.available()) throw new BizException(409,"该版本的包文件已归档");
        if (recovery && db.sql("SELECT COUNT(*) FROM release_run WHERE target_id=? AND package_id=? AND status='SUCCESS'")
            .params(targetId,packageId).query(Integer.class).single() == 0) throw new BizException(409,"只能恢复本环境验收成功过的版本");
        String id;
        try { id = UUID.fromString(requestId).toString(); }
        catch (RuntimeException e) { throw new BizException(400,"缺少有效发布请求编号"); }
        var existing = db.sql("SELECT * FROM release_run WHERE id=?").param(id).query(Run.class).optional();
        if (existing.isPresent()) {
            var r = existing.get();
            if (r.actorId()==u.getId() && r.targetId().equals(targetId) && r.packageId().equals(packageId) &&
                r.recovery()==recovery && (scheduled==null || scheduled==r.scheduledMs())) return id;
            throw new BizException(409,"该请求编号已使用");
        }
        if (scheduled != null && scheduled <= now()) throw new BizException(400,"请选择未来的发布时间");
        Project project = project(t.projectId());
        boolean needsReview = project.scopeKey().startsWith("team:");
        try { db.sql("INSERT INTO release_run(id,target_id,package_id,actor_id,actor,scheduled_ms,status,stage,detail,active_target,recovery) VALUES(?,?,?,?,?,?,?,?,'',?,?)")
            .params(id,targetId,packageId,u.getId(),u.getUsername(),scheduled==null ? now() : scheduled,
                needsReview ? "REVIEW" : "PENDING",needsReview ? "待团队复核" : "待执行",targetId,recovery).update(); }
        catch (DuplicateKeyException e) { throw new BizException(409,"该环境已有待执行、执行中或待核实的计划"); }
        if (needsReview) {
            db.sql("INSERT INTO release_review(run_id,immediate_request) VALUES(?,?)").params(id,scheduled==null).update();
            long teamId = Long.parseLong(project.scopeKey().substring(5));
            if(notifyReviewers) for (var member : teams.getTeamMembers(teamId)) {
                if (!u.getId().equals(member.getUserId()) && grants.canMakeChanges(member.getUserId(),t.hostId()))
                    notices.pushTeamText(member.getUserId(),teamId,"项目发布待复核",project.name()+" / "+t.name()+" / "+pkg.version()+"，申请人 "+u.getUsername(),"RELEASE");
            }
        }
        return id;
    }

    @Transactional
    public void review(SysUser reviewer,String id,boolean approve,String note) {
        review(reviewer,id,approve,note,true);
    }

    private void review(SysUser reviewer,String id,boolean approve,String note,boolean notifyApplicant) {
        Run r=run(id);
        Target t=target(r.targetId());
        checkTarget(t,reviewer);
        if (r.actorId()==reviewer.getId()) throw new BizException(403,"团队发布需要另一位有操作权限的成员复核");
        Review request=db.sql("SELECT * FROM release_review WHERE run_id=? FOR UPDATE").param(id).query(Review.class).optional()
            .orElseThrow(()->new BizException(409,"这条记录没有团队复核申请"));
        String comment=note==null?"":note.trim();
        if (comment.length()>240 || (!approve && comment.isEmpty())) throw new BizException(400,"驳回须填写原因，最多 240 字");
        long at=now();
        String state=approve?"PENDING":"REJECTED";
        int count=db.sql("UPDATE release_run SET status=?,stage=?,scheduled_ms=?,active_target=CASE WHEN ? THEN target_id ELSE NULL END,ended_ms=CASE WHEN ? THEN NULL ELSE ? END WHERE id=? AND status='REVIEW'")
            .params(state,approve?"待执行":"复核驳回",approve && request.immediateRequest()?at:r.scheduledMs(),approve,approve,at,id).update();
        if(count!=1) throw new BizException(409,"该计划已取消、已过期或已完成复核");
        db.sql("UPDATE release_review SET reviewer_id=?,reviewer=?,reviewed_ms=?,note=? WHERE run_id=?")
            .params(reviewer.getId(),reviewer.getUsername(),at,comment,id).update();
        var p=project(t.projectId());
        if(notifyApplicant) notices.pushTeamText(r.actorId(),Long.parseLong(p.scopeKey().substring(5)),approve?"项目发布已获批准":"项目发布已被驳回",
            p.name()+" / "+t.name()+"，复核人 "+reviewer.getUsername()+" "+comment,"RELEASE");
    }

    @Transactional
    public String scheduleClusterNode(SysUser applicant,SysUser reviewer,String targetId,String packageId,String runId,String clusterRequestId) {
        var approved=db.sql("""
            SELECT r.actor_id, r.reviewer_id FROM release_website_request r
            JOIN release_website_cluster c ON c.current_request=r.id JOIN release_website_node n ON n.request_id=r.id
            WHERE r.id=? AND n.target_id=? AND r.package_id=? AND r.operation='DEPLOY' AND r.status='DEPLOYING'
            """).params(clusterRequestId,targetId,packageId).query((rs,row)->
                rs.getLong("actor_id")==applicant.getId() && java.util.Objects.equals(rs.getObject("reviewer_id",Long.class),
                    reviewer==null?null:reviewer.getId())).optional().orElse(false);
        if(!approved)throw new BizException(409,"节点计划与当前集群申请或复核人不一致");
        String child=schedule(applicant,targetId,packageId,null,false,runId,false);
        if(project(target(targetId).projectId()).scopeKey().startsWith("team:")) {
            if(reviewer==null)throw new BizException(403,"缺少集群变更复核人");
            review(reviewer,child,true,"网站集群请求 "+clusterRequestId+" 已复核",false);
        }
        return child;
    }

    void notifyClusterReview(Project p,Collection<Long> hosts,SysUser actor,String group,String operation) {
        if(!p.scopeKey().startsWith("team:"))return;
        long team=Long.parseLong(p.scopeKey().substring(5));
        for(var member:teams.getTeamMembers(team)) {
            if(!actor.getId().equals(member.getUserId()) && hosts.stream().allMatch(h->grants.canMakeChanges(member.getUserId(),h)))
                notices.pushTeamText(member.getUserId(),team,"网站集群变更待复核",p.name()+" / "+group+" / "+operation+"，申请人 "+actor.getUsername(),"RELEASE");
        }
    }
    void notifyClusterDecision(Project p,long applicant,String group,boolean approved,String reviewer) {
        notices.pushTeamText(applicant,Long.parseLong(p.scopeKey().substring(5)),approved?"网站集群变更已获批准":"网站集群变更已驳回",
            p.name()+" / "+group+"，复核人 "+reviewer,"RELEASE");
    }

    void checkReviewer(Run run,Target target) {
        if (!project(target.projectId()).scopeKey().startsWith("team:")) return;
        var review=db.sql("SELECT * FROM release_review WHERE run_id=?").param(run.id()).query(Review.class).optional();
        if (review.isEmpty() || review.get().reviewerId()==null || review.get().reviewerId()==run.actorId() ||
            !grants.canMakeChanges(review.get().reviewerId(),target.hostId()))
            throw new BizException(403,"复核人对目标主机的操作权限无效，请重新提交团队复核");
    }

    void cancel(SysUser u, String id) {
        checkTarget(target(run(id).targetId()),u);
        if (db.sql("UPDATE release_run SET status='CANCELLED',stage='已取消',detail=?,ended_ms=?,active_target=NULL WHERE id=? AND status IN ('PENDING','REVIEW')")
            .params("由 " + u.getUsername() + " 取消",now(),id).update()!=1) throw new BizException(409,"计划已开始或结束，无法取消");
    }

    @Transactional
    public void finish(Run r, Target t, String status, String stage, String detail) {
        String summary = detail == null ? "" : detail.substring(0, Math.min(detail.length(),480));
        int changed = db.sql("UPDATE release_run SET status=?,stage=?,detail=?,ended_ms=?,active_target=CASE WHEN ?='UNKNOWN' THEN target_id ELSE NULL END WHERE id=? AND status IN ('RUNNING','UNKNOWN')")
            .params(status,stage,summary,now(),status,r.id()).update();
        if (changed == 0) return;
        if ("SUCCESS".equals(status)) db.sql("UPDATE release_target SET last_good=? WHERE id=?").params(r.packageId(),t.id()).update();
        Project p = project(t.projectId());
        String title = (r.recovery() ? "版本恢复" : "项目发布") + " · " + stage;
        String message = p.name()+" / "+t.name()+" / "+artifact(r.packageId()).version()+"　"+summary;
        if (p.scopeKey().startsWith("team:")) notices.pushTeamText(r.actorId(),Long.parseLong(p.scopeKey().substring(5)),title,message,"RELEASE");
        else notices.pushText(r.actorId(),title,message,"RELEASE");
    }
}
