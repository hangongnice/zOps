package com.aiops.notice;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.TeamService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api")
public class TeamInboxController {
    private final JdbcTemplate db;
    private final TeamService teams;
    private final NoticeService notices;
    private final UserRepositories.UserRepo users;

    public TeamInboxController(JdbcTemplate db, TeamService teams, NoticeService notices, UserRepositories.UserRepo users) {
        this.db = db;
        this.teams = teams;
        this.notices = notices;
        this.users = users;
    }

    private long current(HttpServletRequest request) {
        var user = AuthInterceptor.currentUser(request, users);
        if (user == null) throw new BizException(401,"请先登录");
        if (!notices.teamMode()) throw new BizException(403,"仅限团队版");
        return user.getId();
    }

    private long manager(long team, HttpServletRequest request) {
        long user = current(request);
        teams.lockActiveTeam(team);
        if (!teams.isTeamAdmin(team,user)) throw new BizException(403,"仅组长可以管理本组公告");
        return user;
    }

    public record Draft(String title, String content, boolean requiredAck, List<Long> recipients, String requestId) {}
    record Member(long id, long user) {}
    record Published(long id, int sent) {}
    private static final String POSTS = "/teams/{team}/announcements";

    @PostMapping(POSTS)
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Published> publish(@PathVariable long team, @RequestBody Draft draft, HttpServletRequest request) throws Exception {
        long user = manager(team,request);
        if (draft.title()==null || draft.title().isBlank() || draft.title().length()>120 ||
            draft.content()==null || draft.content().isBlank() || draft.content().length()>5000 ||
            draft.requestId()==null || !draft.requestId().matches("[A-Za-z0-9_-]{8,64}"))
            throw new BizException(400,"请填写有效的标题、公告正文和请求标识");
        var recipients = draft.recipients();
        if (recipients!=null && (recipients.isEmpty() || recipients.stream().anyMatch(Objects::isNull)))
            throw new BizException(400,"请选择接收人");
        Set<Long> selected = recipients==null ? null : new TreeSet<>(recipients);
        String payload = draft.title().length()+":"+draft.title()+draft.content().length()+":"+draft.content()+draft.requiredAck()+selected;
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        String lookup = "select id from team_announcement where team_id=? and author_id=? and request_id=?";
        var existing = db.queryForList(lookup,Long.class,team,user,draft.requestId());
        if (!existing.isEmpty()) {
            long id = existing.getFirst();
            if (!hash.equals(db.queryForObject("select fingerprint from team_announcement where id=?",String.class,id)))
                throw new BizException(409,"请求已提交，内容已变化，请刷新");
            return ApiResponse.ok(new Published(id,db.queryForObject("select count(*) from team_announcement_recipient where post_id=?",Integer.class,id)));
        }
        var members = db.query("select m.id,m.user_id from team_member m join sys_user u on u.id=m.user_id where m.team_id=? and u.status=1",
                (rs,i)->new Member(rs.getLong(1),rs.getLong(2)),team);
        if (selected!=null) members.removeIf(m->!selected.contains(m.user()));
        if (members.isEmpty() || (selected!=null && members.size()!=selected.size()))
            throw new BizException(409,"成员已变更，请刷新后重新选择");
        db.update("insert into team_announcement(team_id,author_id,request_id,fingerprint,title,content,required_ack,created_at) values(?,?,?,?,?,?,?,?)",
                team,user,draft.requestId(),hash,draft.title().trim(),draft.content().trim(),draft.requiredAck(),Instant.now());
        long id = db.queryForObject(lookup,Long.class,team,user,draft.requestId());
        for (Member m:members) {
            db.update("insert into team_announcement_recipient(post_id,user_id,member_id) values(?,?,?)",id,m.user(),m.id());
            notices.pushTeamText(m.user(),team,draft.title().trim(),draft.content().trim(),"TEAM_ANNOUNCEMENT",
                draft.requiredAck() ? "ACK_REQUIRED" : "POSTED","POST",id,user);
        }
        return ApiResponse.ok(new Published(id,members.size()));
    }

    record Post(long id,String title,String content,boolean requiredAck,Instant createdAt,boolean revoked,boolean confirmed) {}
    private static final String FIELDS = "select p.id,p.title,p.content,p.required_ack,p.created_at,p.revoked_at,";
    private static final String RECIPIENT = " from team_announcement p join team_announcement_recipient r on r.post_id=p.id join team_member m on m.id=r.member_id and m.user_id=r.user_id and m.team_id=p.team_id ";
    private static final org.springframework.jdbc.core.RowMapper<Post> POST = (rs,i)->{
        boolean revoked = rs.getTimestamp(6)!=null;
        return new Post(rs.getLong(1),rs.getString(2),revoked ? "" : rs.getString(3),rs.getBoolean(4),
                rs.getTimestamp(5).toInstant(),revoked,rs.getTimestamp(7)!=null);
    };

    @GetMapping(POSTS)
    @Transactional
    public ApiResponse<List<Post>> managed(@PathVariable long team, @RequestParam(defaultValue="9223372036854775807") long beforeId,
                                            HttpServletRequest request) {
        manager(team,request);
        return ApiResponse.ok(db.query(FIELDS+"null from team_announcement p where p.team_id=? and p.id<? order by p.id desc limit 50",POST,team,beforeId));
    }

    @PostMapping(POSTS+"/{id}/{action:open|confirm}")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Post> respond(@PathVariable long team,@PathVariable long id,@PathVariable String action,HttpServletRequest request) {
        long user = current(request);
        teams.lockActiveTeam(team);
        var rows = db.query(FIELDS+"r.confirmed_at"+RECIPIENT+"where p.team_id=? and p.id=? and r.user_id=? and p.revoked_at is null for update",POST,team,id,user);
        if (rows.isEmpty()) throw new BizException(404,"公告已撤回或不可访问");
        Post post = rows.getFirst();
        boolean confirm = action.equals("confirm");
        if (confirm && !post.requiredAck()) throw new BizException(409,"公告无需确认");
        db.update("update team_announcement_recipient set opened_at=coalesce(opened_at,current_timestamp(6))"+
                (confirm ? ", confirmed_at=coalesce(confirmed_at,current_timestamp(6))":"")+" where post_id=? and user_id=?",id,user);
        db.update("update notification set is_read=1 where team_id=? and user_id=? and ref_id=? and type='TEAM_ANNOUNCEMENT'",team,user,id);
        return ApiResponse.ok(new Post(id,post.title(),post.content(),post.requiredAck(),post.createdAt(),false,confirm || post.confirmed()));
    }

    record Receipt(String name,boolean active,Instant openedAt,Instant confirmedAt) {}
    @GetMapping(POSTS+"/{id}/receipts")
    @Transactional
    public ApiResponse<List<Receipt>> receipts(@PathVariable long team,@PathVariable long id,HttpServletRequest request) {
        manager(team,request);
        return ApiResponse.ok(db.query("""
            select u.username,m.id,r.opened_at,r.confirmed_at from team_announcement_recipient r
            join team_announcement p on p.id=r.post_id left join sys_user u on u.id=r.user_id
            left join team_member m on m.id=r.member_id and m.team_id=p.team_id and m.user_id=r.user_id and u.status=1
            where p.team_id=? and p.id=? order by r.user_id
            """,(rs,i)->new Receipt(rs.getString(1),rs.getObject(2)!=null,rs.getObject(3)==null?null:rs.getTimestamp(3).toInstant(),
                rs.getObject(4)==null?null:rs.getTimestamp(4).toInstant()),team,id));
    }

    @PostMapping(POSTS+"/{id}/revoke")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<Void> revoke(@PathVariable long team,@PathVariable long id,HttpServletRequest request) {
        long user = manager(team,request);
        if (db.update("update team_announcement set revoked_at=current_timestamp(6),revoked_by=? where team_id=? and id=? and revoked_at is null",user,team,id)==0)
            throw new BizException(409,"公告不存在或已撤回");
        db.update("delete from notification where team_id=? and ref_id=? and type='TEAM_ANNOUNCEMENT'",team,id);
        db.queryForList("select user_id from team_announcement_recipient where post_id=?",Long.class,id).forEach(notices::notifyAfterCommit);
        return ApiResponse.ok(null);
    }

    // Each source produces one row per actionable business record, independent of notification copies.
    private static final String TASKS = """
        with mine as (select m.id,m.team_id,m.role,t.name from team_member m join team t on t.id=m.team_id
          where m.user_id=:uid and t.dissolved_at is null),
        tasks as (
        select 'COMMAND' as kind,a.id as ref_id,a.team_id,m.name,'待审批' as label,a.created_at
        from team_approval a join mine m on m.team_id=a.team_id
        where m.role='ADMIN' and a.applicant_id<>:uid and a.status='PENDING' and (a.expires_at is null or a.expires_at>:now)
        union all select 'QUOTA',a.id,a.team_id,m.name,'待审批',a.created_at
        from team_vm_quota_request a join mine m on m.team_id=a.team_id
        where m.role='ADMIN' and a.applicant_id<>:uid and a.status='PENDING' and (a.expires_at is null or a.expires_at>:now)
        union all select 'HANDOFF',h.id,h.team_id,m.name,case when h.status='PENDING' then '待接手' else '待复核' end,h.created_at
        from team_handoff h join mine m on m.team_id=h.team_id join host s on s.id=h.host_id and s.team_id=h.team_id
        where m.role in ('ADMIN','OPERATOR') and h.recipient_id=:uid and h.status in ('PENDING','ACCEPTED')
        union all select 'CHANGE',c.id,c.team_id,m.name,'待处理',c.created_at
        from team_work_change c join mine m on m.team_id=c.team_id join host s on s.id=c.host_id and s.team_id=c.team_id
        where m.role in ('ADMIN','OPERATOR') and c.owner_id=:uid and c.state='OPEN'
        union all select 'KNOWLEDGE',k.id,k.team_id,m.name,'待审核',k.created_at
        from team_knowledge_proposal k join mine m on m.team_id=k.team_id
        where m.role='ADMIN' and k.author_id<>:uid and k.state='PENDING'
        union all select 'POST',p.id,p.team_id,m.name,'待确认',p.created_at
        from team_announcement p join team_announcement_recipient r on r.post_id=p.id join mine m on m.id=r.member_id and m.team_id=p.team_id
        where r.user_id=:uid and p.revoked_at is null and p.required_ack=true and r.confirmed_at is null
        union all select 'INVITE',i.id,null,t.name,'待响应',i.created_at
        from team_invitation i join team t on t.id=i.team_id where i.invitee_id=:uid and i.status='PENDING' and t.dissolved_at is null
        and not exists(select 1 from mine m where m.team_id=i.team_id))
        select * from tasks where 1=1
        """;

    record Task(String kind,long refId,Long teamId,String teamName,String label,Instant createdAt) {}
    record Tasks(List<Task> items,long total,String nextCursor) {}
    @GetMapping("/notifications/tasks")
    @Transactional(readOnly=true)
    public ApiResponse<Tasks> tasks(@RequestParam(required=false) Long teamId,@RequestParam(required=false) String kind,
            @RequestParam(required=false) String cursor,HttpServletRequest request) {
        long user = current(request);
        var args = new HashMap<String,Object>();
        args.put("uid",user);
        args.put("now",Instant.now());
        String sql=TASKS;
        if(teamId!=null) { sql+=" and team_id=:team"; args.put("team",teamId); }
        if(kind!=null) { sql+=" and kind=:kind"; args.put("kind",kind); }
        var jdbc = new NamedParameterJdbcTemplate(db);
        long total = jdbc.queryForObject("select count(*) from ("+sql+") counts",args,Long.class);
        if(cursor!=null) {
            try {
                String[] parts=cursor.split("/");
                args.put("time",Instant.parse(parts[0]));
                args.put("source",parts[1]);
                args.put("ref",Long.parseLong(parts[2]));
            } catch(RuntimeException e) { throw new BizException(400,"无效分页位置"); }
            sql+=" and (created_at,kind,ref_id)<(:time,:source,:ref)";
        }
        var items=jdbc.query(sql+" order by created_at desc,kind desc,ref_id desc limit 51",args,
            (rs,i)->new Task(rs.getString(1),rs.getLong(2),rs.getObject(3,Long.class),rs.getString(4),rs.getString(5),rs.getTimestamp(6).toInstant()));
        String next=null;
        if(items.size()>50) {
            items.removeLast();
            var last=items.getLast();
            next=last.createdAt()+"/"+last.kind()+"/"+last.refId();
        }
        return ApiResponse.ok(new Tasks(items,total,next));
    }
}
