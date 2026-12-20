package com.aiops.alert;

import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailService;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.notice.NoticeService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.mockito.Mockito.*;

class AlertNotifierPrivacyTest {
    private final NoticeService notice = mock(NoticeService.class);
    private final MailService mail = mock(MailService.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final TeamService teams = mock(TeamService.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final AlertNotifier notifier = new AlertNotifier(notice, mail, users, teams, config);

    private SysUser account(Long id) {
        SysUser user = new SysUser(); user.setId(id); user.setUsername("user" + id); return user;
    }
    @Test void personalModeDoesNotUseDormantTeamMembershipForNotifications() {
        when(config.personalMode()).thenReturn(true);
        when(users.findByUsername("alice")).thenReturn(Optional.of(account(1L)));
        notifier.deliver("告警", "private", "alice", 8L);
        verify(notice).pushText(1L, "告警", "private", AlertNotifier.NOTICE_TYPE_PERSONAL);
        verify(mail).sendToUser(1L, "alert", "告警", "private");
        verify(notice, never()).pushTextToAdmins(any(), any(), any());
        verifyNoInteractions(teams);
        verifyNoMoreInteractions(notice);
    }
    @Test void removedCreatorNoLongerReceivesTeamHostAlerts() {
        when(users.findByUsername("alice")).thenReturn(Optional.of(account(1L)));
        when(teams.getUserRoleInTeam(8L, 1L)).thenReturn(Optional.empty());
        TeamMember member = new TeamMember(); member.setUserId(2L);
        when(teams.getTeamMembers(8L)).thenReturn(List.of(member));
        when(users.findById(2L)).thenReturn(Optional.of(account(2L)));
        notifier.deliver("告警", "team", "alice", 8L);
        verify(notice, never()).pushText(eq(1L), any(), any(), any());
        verify(mail, never()).sendToUser(eq(1L), eq("alert"), any(), any());
        verify(notice).pushTeamText(2L, 8L, "告警", "team", "ALERT");
    }
    @Test void disabledAccountDoesNotReceivePersonalAlert() {
        when(config.personalMode()).thenReturn(true);
        SysUser inactive = account(1L); inactive.setStatus(0);
        when(users.findByUsername("alice")).thenReturn(Optional.of(inactive));
        notifier.deliver("告警", "private", "alice", null);
        verifyNoInteractions(notice, mail);
    }

    @Test void hostMovedBeforeDeliveryDoesNotNotifyOldTeam() {
        var hosts = mock(HostRepositories.HostRepo.class);
        Host current = new Host(); current.setId(4L); current.setTeamId(9L); current.setCreatedBy("alice");
        when(hosts.lockById(4L)).thenReturn(Optional.of(current));
        org.springframework.test.util.ReflectionTestUtils.setField(notifier, "hosts", hosts);
        notifier.deliverScoped("告警", "内容", 4L, "alice", 8L, false);
        verifyNoInteractions(notice, mail);
    }

    @Test void sharedAlertOwnerNoticeKeepsTeamScope() {
        when(users.findByUsername("alice")).thenReturn(Optional.of(account(1L)));
        when(teams.getUserRoleInTeam(8L, 1L)).thenReturn(Optional.of(com.aiops.team.TeamRole.ADMIN));
        notifier.deliver("告警", "team", "alice", 8L);
        verify(notice).pushTeamText(1L, 8L, "告警", "team", "ALERT");
    }
}
