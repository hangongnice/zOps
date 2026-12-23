package com.aiops.notice;

import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;

/** 站内通知：审批结果与管理员公告。 */
@Service
public class NoticeService {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService config;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.team.TeamService teams;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager em;

    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<AppNotice> filtered(Long user, InboxFilter filter, Long before) {
        return filter.query(em,"select n from AppNotice n",user,teamMode(),
            before == null ? Long.MAX_VALUE : Math.max(1L,before)-1,false).setMaxResults(51).getResultList();
    }

    public long matched(Long user, InboxFilter filter, long through) {
        return (Long)filter.query(em,"select count(n) from AppNotice n",user,teamMode(),through,true).getSingleResult();
    }

    @Transactional
    public int readMatching(Long user, InboxFilter filter, long through) {
        return filter.query(em,"update AppNotice n set n.read=1",user,teamMode(),through,true).executeUpdate();
    }

    boolean teamMode() { return config == null || !config.personalMode(); }

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private final NoticeRepositories.NoticeRepo repo;
    private final UserRepositories.UserRepo userRepo;

    /** 实时推送：测试环境可能不装配 WebSocket，按可选依赖处理。 */
    private NotificationWebSocketHandler notificationWs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotificationWs(NotificationWebSocketHandler notificationWs) {
        this.notificationWs = notificationWs;
    }

    /** 事务提交后再推，避免前端收到信号时新通知还没落库。 */
    void notifyAfterCommit(Long userId) {
        if (notificationWs == null || userId == null) {
            return;
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    notificationWs.notifyUser(userId);
                                }
                            });
        } else {
            notificationWs.notifyUser(userId);
        }
    }

    public NoticeService(NoticeRepositories.NoticeRepo repo, UserRepositories.UserRepo userRepo) {
        this.repo = repo;
        this.userRepo = userRepo;
    }

    @Transactional
    public void push(Long userId, String title, String content, String type) {
        push(userId, title, content, type, null);
    }

    private void push(Long userId, String title, String content, String type, String announcementId) {
        if (userId == null || title == null || title.isBlank()) {
            return;
        }
        // 新团队审批必须走携带团队 ID 的入口。
        if (AppNotice.TYPE_TEAM_APPROVAL.equals(type)) {
            return;
        }
        // 旧部署授权通知只允许发给团队版的当前团队成员。
        if (AppNotice.TYPE_DEPLOY_GRANT.equals(type)
                && (!teamMode() || teams == null || teams.getUserTeams(userId).isEmpty())) {
            return;
        }
        AppNotice n = new AppNotice();
        n.setUserId(userId);
        n.setTitle(title.length() > 120 ? title.substring(0, 120) : title);
        n.setContent(content);
        n.setType(type == null ? AppNotice.TYPE_ANNOUNCEMENT : type);
        n.setAnnouncementId(announcementId);
        n.setRead(0);
        repo.save(n);
        notifyAfterCommit(userId);
    }

    /** 给所有管理员发一条通知（例如新权限申请）。 */
    @Transactional
    public void pushToAdmins(String title, String content, String type) {
        for (var u : userRepo.findAllByOrderByIdAsc()) {
            if (effectiveAdmin(u)) {
                push(u.getId(), title, content, type);
            }
        }
    }

    /**
     * 发一条**纯文本**通知：正文按 HTML 转义后再入库。
     *
     * <p>系统自动生成的通知（权限申请、审批结果等）里会拼接用户提交的文本，
     * 必须走这个入口；只有管理员自己撰写的公告（{@link #broadcast}）才允许带 HTML。
     */
    @Transactional
    public void pushText(Long userId, String title, String content, String type) {
        push(userId, title, com.aiops.common.HtmlEscape.text(content), type);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void notifyAuditFailure(String operator, Long hostId, boolean commandOk) {
        userRepo.findByUsername(operator).ifPresent(user -> pushText(user.getId(), "托管操作审计未确认",
            "主机 #" + hostId + (commandOk ? " 的命令返回成功" : " 的命令未返回成功")
                + "，审计记录未确认写入。请核对主机状态和服务日志，避免重复执行。", "AUDIT_WARNING"));
    }

    /** 给所有管理员发一条纯文本通知。 */
    @Transactional
    public void pushTextToAdmins(String title, String content, String type) {
        for (var u : userRepo.findAllByOrderByIdAsc()) {
            if (effectiveAdmin(u)) {
                pushText(u.getId(), title, content, type);
            }
        }
    }

    /** 团队通知保留团队归属，读取时复核当前成员资格。 */
    @Transactional
    public void pushTeamText(Long userId, Long teamId, String title, String content, String type) {
        pushTeamText(userId, teamId, title, content, type, null, null, null, null);
    }

    @Transactional
    public void pushTeamText(Long userId, Long teamId, String title, String content, String type,
                             String event, String kind, Long ref, Long actor) {
        if (userId == null || (teamId == null && !"INVITE".equals(type)) || title == null || title.isBlank()) {
            return;
        }
        if ((AppNotice.TYPE_TEAM_APPROVAL.equals(type) || AppNotice.TYPE_DEPLOY_GRANT.equals(type))
                && (!teamMode() || teams == null || !teams.isTeamMember(teamId, userId))) {
            return;
        }
        AppNotice n = new AppNotice();
        n.setUserId(userId);
        n.setTeamId(teamId);
        n.link(event, kind, ref, actor);
        if (teamId != null) n.setScope("TEAM");
        if ("TEAM_ANNOUNCEMENT".equals(type)) n.setAnnouncementId("team-" + ref);
        n.setTitle(title.length() > 120 ? title.substring(0, 120) : title);
        n.setContent(com.aiops.common.HtmlEscape.text(content));
        n.setType(type);
        n.setRead(0);
        repo.save(n);
        notifyAfterCommit(userId);
    }

    @Transactional(readOnly = true)
    public List<AppNotice> list(Long userId) {
        return listForUser(userId, null, 50);
    }

    @Transactional(readOnly = true)
    public List<AppNotice> page(Long userId, Long beforeId, int limit) {
        long before = beforeId == null ? Long.MAX_VALUE : beforeId;
        if (before <= 0) throw new com.aiops.common.BizException(400, "分页位置无效");
        return repo.findVisibleBefore(userId, before, teamMode(), PageRequest.of(0, limit));
    }

    @Transactional(readOnly = true)
    public long unread(Long userId) {
        return repo.countVisibleUnread(userId, teamMode());
    }

    @Transactional
    public void markRead(Long id, Long userId) {
        AppNotice notice = repo.visibleOne(id, userId, teamMode())
            .orElseThrow(() -> new com.aiops.common.BizException(404, "消息不存在"));
        notice.setRead(1);
        repo.save(notice);
    }

    @Transactional
    public int markAllRead(Long userId) {
        return markReadThrough(userId, Long.MAX_VALUE);
    }

    /** 通知中心：按用户取最近通知，read 为空表示不过滤已读状态。 */
    @Transactional(readOnly = true)
    public List<AppNotice> listForUser(Long userId, Integer read, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return repo.findVisible(userId, read, teamMode(), PageRequest.of(0, size));
    }

    /** 通知中心：批量标记已读（只影响当前用户自己的通知）。 */
    @Transactional
    public int markReadBatch(Long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        return repo.markReadByIds(ids, userId, teamMode());
    }

    /** 通知中心：删除当前用户的一条通知。 */
    @Transactional
    public void deleteForUser(Long userId, Long id) {
        if (id == null || repo.deleteByIdAndUserId(id, userId, teamMode()) == 0) {
            throw new com.aiops.common.BizException(404, "通知不存在");
        }
    }

    @Transactional
    public int markReadThrough(Long userId, long throughId) {
        return repo.markReadThrough(userId, throughId, teamMode());
    }

    /** 给所有账号发一条公告，返回接收人数。 */
    @Transactional
    public int broadcast(String title, String content) {
        if (title == null || title.isBlank()) {
            throw new com.aiops.common.BizException(400, "请填写公告标题");
        }
        if (title.trim().length() > 120) {
            throw new com.aiops.common.BizException(400, "公告标题最长 120 个字符");
        }
        String announcementId = UUID.randomUUID().toString();
        int count = 0;
        for (var u : userRepo.findAllByOrderByIdAsc()) {
            push(u.getId(), title.trim(), content, AppNotice.TYPE_ANNOUNCEMENT, announcementId);
            count++;
        }
        return count;
    }

    /** Only copies belonging to the selected announcement are revoked. */
    @Transactional
    public int revokeBroadcast(Long noticeId, Long operatorId) {
        AppNotice notice = repo.findById(noticeId)
            .filter(n -> operatorId.equals(n.getUserId()) && AppNotice.TYPE_ANNOUNCEMENT.equals(n.getType()))
            .orElseThrow(() -> new com.aiops.common.BizException(404, "公告不存在"));
        if (notice.getAnnouncementId() == null) {
            throw new com.aiops.common.BizException(409, "历史公告缺少批次标识，无法安全撤回所有副本");
        }
        return repo.deleteAnnouncement(notice.getAnnouncementId());
    }
}
