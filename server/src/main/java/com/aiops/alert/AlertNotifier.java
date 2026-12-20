package com.aiops.alert;

import com.aiops.mail.MailService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 告警通知的独立事务。
 *
 * <p>为什么必须是 REQUIRES_NEW：告警事务提交后，Spring 的 afterCommit 回调仍在
 * 原事务的资源绑定中执行。此时直接调用 REQUIRED 的通知方法只会加入一个已经
 * 提交过的事务，写入可能迟迟不落库甚至丢失。用独立的新事务把通知落库，
 * 既保证「提交后才通知」，也保证「回滚时没有通知」。
 */
@Service
public class AlertNotifier {

    static final String NOTICE_TYPE_PERSONAL = "ALERT_PERSONAL";
    static final String NOTICE_TYPE_GOVERNANCE = "ALERT_GOVERNANCE";

    private final NoticeService notice;
    private final MailService mail;
    private final UserRepositories.UserRepo userRepo;
    private final TeamService teamService;
    private final com.aiops.config.SystemConfigService config;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.HostRepositories.HostRepo hosts;

    public AlertNotifier(NoticeService notice, MailService mail,
                         UserRepositories.UserRepo userRepo, TeamService teamService,
                         com.aiops.config.SystemConfigService config) {
        this.notice = notice;
        this.mail = mail;
        this.userRepo = userRepo;
        this.teamService = teamService;
        this.config = config;
    }

    /** 个人主机告警：沿用原有逻辑（管理员 + 主机负责人 + 邮件）。 */
    public void deliver(String title, String content, String ownerUsername) {
        deliver(title, content, ownerUsername, null);
    }

    /** 个人规则的告警只通知规则持有人，不向团队或平台管理员广播。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deliverPersonal(String title, String content, String ownerUsername, Long teamId) {
        deliverPersonal(title, content, ownerUsername, teamId, null, null);
    }

    private void deliverPersonal(String title, String content, String ownerUsername, Long teamId,
                                 Long alertId, com.aiops.host.Host host) {
        var owner = ownerUsername == null ? null : userRepo.findByUsername(ownerUsername).orElse(null);
        if (owner == null || !Integer.valueOf(1).equals(owner.getStatus())) return;
        if (!config.personalMode() && teamId != null
            && teamService.getUserRoleInTeam(teamId, owner.getId()).isEmpty()) return;
        if (!config.personalMode() && teamId != null) {
            notice.pushTeamText(owner.getId(), teamId, title, content, NOTICE_TYPE_PERSONAL);
        } else {
            notice.pushText(owner.getId(), title, content, NOTICE_TYPE_PERSONAL);
        }
        if (host != null) mail.sendToUserForHost(owner.getId(), "alert", title, content, "ALERT", alertId, host);
        else mail.sendToUser(owner.getId(), "alert", title, content);
    }

    /** 提交通知前重新核对主机归属，避免采集期间迁组后向旧团队发送内容。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deliverScoped(String title, String content, Long hostId, String ownerUsername,
                              Long teamId, boolean personalRule) {
        deliverScoped(title, content, hostId, ownerUsername, teamId, personalRule, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deliverScoped(String title, String content, Long hostId, String ownerUsername,
                              Long teamId, boolean personalRule, Long alertId) {
        if (hosts == null) throw new IllegalStateException("主机权限不可用");
        var current = hosts.lockById(hostId).orElse(null);
        if (current == null || !java.util.Objects.equals(current.getTeamId(), teamId)
                || !java.util.Objects.equals(current.getCreatedBy(), ownerUsername)) return;
        if (personalRule) deliverPersonal(title, content, ownerUsername, teamId, alertId, current);
        else deliver(title, content, ownerUsername, teamId, alertId, current);
    }

    /**
     * 在一个独立事务里发送站内通知与邮件。
     *
     * <p>由 {@link AlertEngine} 在告警事务提交后调用。方法内部不再吞异常：
     * 通知失败应该回滚这一个小事务并留下日志，而不是把半条通知留在库里。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deliver(String title, String content, String ownerUsername, Long teamId) {
        deliver(title, content, ownerUsername, teamId, null, null);
    }

    private void deliver(String title, String content, String ownerUsername, Long teamId,
                         Long alertId, com.aiops.host.Host host) {
        boolean personal = config.personalMode();
        if (!personal) notice.pushTextToAdmins(title, content, NOTICE_TYPE_GOVERNANCE);
        var owner = ownerUsername == null ? null
            : userRepo.findByUsername(ownerUsername).orElse(null);
        boolean ownerCanRead = owner != null && Integer.valueOf(1).equals(owner.getStatus())
            && (personal || teamId == null || teamService.getUserRoleInTeam(teamId, owner.getId()).isPresent());
        if (ownerCanRead) {
            // 主机归属人比管理员更该先知道：机器是他登记的。
            if (personal || teamId == null) {
                if (personal || !owner.isAdmin()) notice.pushText(owner.getId(), title, content, NOTICE_TYPE_PERSONAL);
            } else if (!owner.isAdmin()) {
                notice.pushTeamText(owner.getId(), teamId, title, content, "ALERT");
            }
            if (host != null) mail.sendToUserForHost(owner.getId(), "alert", title, content, "ALERT", alertId, host);
            else mail.sendToUser(owner.getId(), "alert", title, content);
        }
        // 企业版：团队共享主机告警，给团队全员发一条团队通知（站内）。
        // 负责人已经在上面收过个人通知，这里跳过，避免同一件事两条。
        if (!personal && teamId != null) {
            for (TeamMember member : teamService.getTeamMembers(teamId)) {
                if (owner != null && owner.getId().equals(member.getUserId())) {
                    continue;
                }
                var recipient = userRepo.findById(member.getUserId()).orElse(null);
                if (recipient == null || !Integer.valueOf(1).equals(recipient.getStatus()) || recipient.isAdmin()) continue;
                notice.pushTeamText(member.getUserId(), teamId, title, content, "ALERT");
            }
        }
    }
}
