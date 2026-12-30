package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.metric.HostMetric;
import com.aiops.monitor.MonitorService;
import com.aiops.notice.NoticeService;
import com.aiops.notice.NotificationController;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.Team;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 真实数据库事务下验证共享告警和个人告警的隔离。 */
@SpringBootTest
@ActiveProfiles("test")
class TeamAlertVisibilityIntegrationTest {
    @Autowired TeamService teams;
    @Autowired UserRepositories.UserRepo users;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired AlertRepositories.AlertRuleRepo rules;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired NoticeRepositories.NoticeRepo notices;
    @Autowired NoticeService noticeService;
    @Autowired NotificationController notificationController;
    @Autowired AlertEngine engine;
    @Autowired AlertController controller;
    @Autowired MonitorService monitor;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    private SysUser user(String prefix) {
        SysUser u = new SysUser();
        u.setUsername(prefix + UUID.randomUUID().toString().substring(0, 8));
        u.setPassword("x"); u.setRole(SysUser.ROLE_USER); u.setStatus(1);
        return users.save(u);
    }

    private MockHttpServletRequest request(SysUser user) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, user.getUsername());
        return req;
    }

    private void join(Team t, SysUser owner, SysUser member, TeamRole role) {
        var invitation = teams.inviteMember(t.getId(), member.getId(), role, owner.getId());
        teams.acceptInvitation(invitation.getId(), member.getId());
    }

    private AlertRule rule(String name, Host host, String scope, String owner) {
        AlertRule r = new AlertRule();
        r.setName(name); r.setMetric(AlertRule.METRIC_CPU); r.setThreshold(50.0);
        r.setDurationCount(1); r.setScope(scope); r.setTargetIds(host.getId().toString());
        r.setCreatedBy(owner);
        return rules.save(r);
    }

    @Test
    void recoveryKeepsPrivateRuleOutOfTeamAndAdminInboxes() {
        SysUser owner = user("owner");
        SysUser member = user("member");
        SysUser admin = user("admin");
        admin.setRole(SysUser.ROLE_ADMIN);
        users.save(admin);
        Team team = teams.createTeam("recovery-" + UUID.randomUUID(), "", owner);
        join(team, owner, member, TeamRole.READONLY);
        Host host = new Host();
        host.setName("recovery"); host.setHost("10.0.0.10"); host.setPort(22);
        host.setUsername("root"); host.setPasswordEnc("x");
        host.setCreatedBy(owner.getUsername()); host.setTeamId(team.getId());
        hosts.save(host);
        String personal = "personal-" + UUID.randomUUID();
        String shared = "shared-" + UUID.randomUUID();
        rule(personal, host, AlertRule.SCOPE_OWNED_HOSTS, owner.getUsername());
        rule(shared, host, AlertRule.SCOPE_HOSTS, owner.getUsername());
        HostMetric metric = new HostMetric();
        metric.setCpuPct(90.0);
        engine.evaluate(host, metric);
        metric.setCpuPct(0.0);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            engine.evaluate(host, metric);
            tx.setRollbackOnly();
        });
        assertEquals(2, controller.list("open", null, 100, 0, request(owner)).getData().size());
        engine.evaluate(host, metric);
        engine.evaluate(host, metric);
        for (SysUser recipient : List.of(owner, member, admin)) {
            var recoveries = notificationController.my("ALERT", false, 50, request(recipient)).getData().stream()
                .filter(n -> n.title().contains("指标已恢复")).toList();
            assertEquals(1, recoveries.stream().filter(n -> n.content().contains(shared)).count());
            assertEquals(recipient == owner ? 1 : 0,
                recoveries.stream().filter(n -> n.content().contains(personal)).count());
        }
    }

    @Test
    void sharedAndPrivateAlertsKeepScopeAfterRuleDeletionAndMemberRemoval() throws Exception {
        SysUser alice = user("alice");
        SysUser bob = user("bob");
        SysUser carol = user("carol");
        SysUser dave = user("dave");
        Team team = teams.createTeam("alert-" + UUID.randomUUID(), "", alice);
        join(team, alice, bob, TeamRole.OPERATOR);
        join(team, alice, carol, TeamRole.READONLY);
        join(team, alice, dave, TeamRole.OPERATOR);
        Host host = new Host();
        host.setName("host"); host.setHost("10.0.0.9"); host.setPort(22);
        host.setUsername("root"); host.setPasswordEnc("x");
        host.setCreatedBy(alice.getUsername()); host.setTeamId(team.getId());
        host = hosts.save(host);
        Long hostId = host.getId();
        String privateName = "个人规则-" + UUID.randomUUID();
        AlertRule shared = rule("共享规则-" + UUID.randomUUID(), host, AlertRule.SCOPE_HOSTS, alice.getUsername());
        AlertRule personal = rule(privateName, host, AlertRule.SCOPE_OWNED_HOSTS, alice.getUsername());
        HostMetric metric = new HostMetric(); metric.setCpuPct(90.0);
        engine.evaluate(host, metric);

        var aliceRows = controller.byHost(host.getId(), 20, request(alice)).getData();
        var bobRows = controller.byHost(host.getId(), 20, request(bob)).getData();
        var carolRows = controller.byHost(host.getId(), 20, request(carol)).getData();
        assertEquals(2, aliceRows.size());
        assertEquals(1, bobRows.size());
        assertEquals(1, carolRows.size());
        assertEquals(shared.getId(), bobRows.getFirst().ruleId());
        assertFalse(carolRows.getFirst().canOperate());
        assertTrue(bobRows.getFirst().canOperate());
        assertEquals(1, controller.list("open", null, 100, 0, request(bob)).getData().size());
        assertEquals(1, controller.stats("open", "warning", request(bob)).getData().matched());
        assertEquals(controller.list("open", "critical", 100, 0, request(bob)).getData().size(),
            controller.stats("open", "critical", request(bob)).getData().matched());
        assertEquals(1, monitor.summary(bob.getUsername()).openAlerts());
        for (SysUser recipient : List.of(alice, bob, carol, dave)) {
            var sharedNotices = noticeService.listForUser(recipient.getId(), null, 50).stream()
                .filter(n -> n.getTitle().contains(shared.getName()))
                .toList();
            assertEquals(1, sharedNotices.size());
            assertEquals("ALERT", sharedNotices.getFirst().getType());
            assertEquals(team.getId(), sharedNotices.getFirst().getTeamId());
            var alertViews = notificationController.my("ALERT", false, 50, request(recipient)).getData();
            assertTrue(alertViews.stream().anyMatch(n -> n.id().equals(sharedNotices.getFirst().getId())));
            assertFalse(notificationController.my("TEAM", null, 50, request(recipient)).getData()
                .stream().anyMatch(n -> n.id().equals(sharedNotices.getFirst().getId())));
        }
        assertTrue(notices.findTop50ByUserIdOrderByCreatedAtDesc(bob.getId()).stream()
            .noneMatch(n -> n.getTitle().contains(privateName)));
        assertTrue(notices.findTop50ByUserIdOrderByCreatedAtDesc(carol.getId()).stream()
            .noneMatch(n -> n.getTitle().contains(privateName)));
        assertThrows(BizException.class, () -> controller.ack(carolRows.getFirst().id(), request(carol)));
        var privateId = aliceRows.stream().filter(a -> a.ruleId().equals(personal.getId())).findFirst().orElseThrow().id();
        assertThrows(BizException.class, () -> controller.ack(privateId, request(bob)));
        rules.delete(personal);
        assertEquals(1, controller.byHost(host.getId(), 20, request(bob)).getData().size());

        Long sharedId = bobRows.getFirst().id();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(); return controller.ack(sharedId, request(bob)).getData(); });
            var two = pool.submit(() -> { start.await(); return controller.ack(sharedId, request(dave)).getData(); });
            start.countDown();
            var a = one.get(10, TimeUnit.SECONDS);
            var b = two.get(10, TimeUnit.SECONDS);
            assertEquals(a.ackBy(), b.ackBy(), "并发确认应保留首次确认人");
        }
        controller.resolve(sharedId, request(bob));
        assertThrows(BizException.class, () -> controller.ack(sharedId, request(dave)));
        assertEquals(OpsAlert.STATUS_RESOLVED, alerts.findById(sharedId).orElseThrow().getStatus());
        teams.removeMember(team.getId(), bob.getId(), alice.getId());
        assertTrue(controller.list(null, null, 100, 0, request(bob)).getData().isEmpty());
        assertThrows(BizException.class, () -> controller.byHost(hostId, 20, request(bob)));
        assertTrue(noticeService.listForUser(bob.getId(), null, 50).stream()
            .noneMatch(n -> n.getTeamId() != null && n.getTeamId().equals(team.getId())));
    }
}
