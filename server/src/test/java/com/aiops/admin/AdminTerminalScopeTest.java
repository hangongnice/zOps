package com.aiops.admin;

import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.ops.terminal.TerminalRecording;
import com.aiops.ops.terminal.TerminalRecordingService;
import com.aiops.ops.terminal.TerminalWebSocketHandler;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用真实成员、主机和录像索引验证范围；SSH 与录像磁盘仅在本测试替换。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:fortress_scope;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.aiops.admin.AdminTerminalScopeTest$SqlCounter"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminTerminalScopeTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo users;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired TeamRepository teams;
    @Autowired TeamMemberRepository members;
    @Autowired AuditRepositories.TerminalRecordingRepo indexes;
    @Autowired SystemConfigService config;
    @Autowired SecurityService jwt;
    @MockitoBean TerminalWebSocketHandler sockets;
    @MockitoBean TerminalRecordingService recordings;

    @Autowired AdminController controller;
    @Autowired com.aiops.punish.PunishmentController restrictions;
    @Autowired UserRepositories.UserPunishmentRepo punishments;

    public static final class SqlCounter implements org.hibernate.resource.jdbc.spi.StatementInspector {
        static final ThreadLocal<int[]> current = new ThreadLocal<>();
        @Override public String inspect(String sql) {
            if (current.get() != null) current.get()[0]++;
            return sql;
        }
    }

    private static void checkReads(String feature, int limit, Runnable action) {
        action.run();
        long[] times = new long[7];
        int[] count = {0};
        SqlCounter.current.set(count);
        try {
            for (int i = 0; i < times.length; i++) {
                long start = System.nanoTime();
                action.run();
                times[i] = System.nanoTime() - start;
            }
        } finally { SqlCounter.current.remove(); }
        java.util.Arrays.sort(times);
        System.out.println("ADMIN_READ " + feature + " statements=" + count[0]/times.length + " ns=" + java.util.Arrays.toString(times));
        org.junit.jupiter.api.Assertions.assertTrue(count[0] > 0 && count[0] <= times.length * limit, feature);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void resourceOwnerQueriesReturnOnlyRequestedIds(
            @Autowired com.aiops.repo.InspectRepositories.InspectionPolicyRepo inspections,
            @Autowired com.aiops.repo.TaskRepositories.ScheduledTaskRepo schedules,
            @Autowired HostRepositories.HostGroupRepo groups) {
        var policy = new com.aiops.inspect.InspectionPolicy();
        policy.setName("sample"); policy.setHostIds("1"); policy.setFocus("check");
        policy.setCronExpr("0 * * * * *"); policy.setCreatedBy("alice");
        var task = new com.aiops.schedule.ScheduledTask();
        task.setName("sample"); task.setCommand("uptime"); task.setHostId(hostA.getId());
        task.setCronExpr("0 * * * * *"); task.setCreatedBy("bob");
        var group = new com.aiops.group.HostGroup();
        group.setName("sample"); group.setCreatedBy("carol");
        var p = inspections.saveAndFlush(policy).getId();
        var s = schedules.saveAndFlush(task).getId();
        var g = groups.saveAndFlush(group).getId();
        org.junit.jupiter.api.Assertions.assertEquals(List.of(new com.aiops.repo.ResourceOwner(p,"alice")),
            inspections.findOwnersByIdIn(List.of(p, -1L)));
        org.junit.jupiter.api.Assertions.assertEquals(List.of(new com.aiops.repo.ResourceOwner(s,"bob")),
            schedules.findOwnersByIdIn(List.of(s, -1L)));
        org.junit.jupiter.api.Assertions.assertEquals(List.of(new com.aiops.repo.ResourceOwner(g,"carol")),
            groups.findOwnersByIdIn(List.of(g, -1L)));
    }

    @Test void groupDirectoryScalesWithOneMembershipRead(
            @Autowired com.aiops.group.HostGroupService directory,
            @Autowired HostRepositories.HostGroupRepo groups) {
        var data = new java.util.ArrayList<com.aiops.group.HostGroup>();
        for (int i = 0; i < 128; i++) {
            var g = new com.aiops.group.HostGroup();
            g.setName("group-" + i);
            g.setCreatedBy("team_admin");
            g.setHostIds(new java.util.LinkedHashSet<>(List.of(hostA.getId(), hostB.getId(), -1L)));
            data.add(g);
        }
        groups.saveAllAndFlush(data);
        try {
            checkReads("groups", 6, () -> {
                var rows = directory.list("team_admin");
                org.junit.jupiter.api.Assertions.assertEquals(128, rows.size());
                for (int i = 0; i < rows.size(); i++) {
                    org.junit.jupiter.api.Assertions.assertEquals("group-" + (127-i), rows.get(i).get("name"));
                    org.junit.jupiter.api.Assertions.assertEquals(List.of(hostA.getId()), rows.get(i).get("hostIds"));
                }
            });
            members.delete(manager);
            org.junit.jupiter.api.Assertions.assertTrue(directory.list("team_admin").stream()
                .allMatch(row -> List.of().equals(row.get("hostIds"))));
        } finally {
            groups.deleteAll(data);
        }
    }

    @Test void teamCountDoesNotMultiplySessionReads() {
        var viewer = users.findByUsername("team_admin").orElseThrow();
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(com.aiops.security.AuthInterceptor.ATTR_USER, viewer);
        for (int i = 0; i < 48; i++) {
            Team t = team("extra-" + i, viewer.getId());
            membership(t.getId(), viewer.getId(), i % 2 == 0 ? TeamRole.READONLY : TeamRole.ADMIN);
        }
        checkReads("sessions", 5, () -> {
            var rows = controller.terminalSessions(request).getData();
            org.junit.jupiter.api.Assertions.assertEquals(List.of("other-a", "own-a"),
                rows.stream().map(row -> row.get("id")).toList());
        });
        manager.setRole(TeamRole.READONLY);
        members.saveAndFlush(manager);
        var own = controller.terminalSessions(request).getData();
        org.junit.jupiter.api.Assertions.assertEquals(List.of("own-a"), own.stream().map(row -> row.get("id")).toList());
        members.delete(manager);
        org.junit.jupiter.api.Assertions.assertTrue(controller.terminalSessions(request).getData().isEmpty());
    }

    @Test void activeRestrictionsResolveNamesWithoutPerRowQueries() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(com.aiops.security.AuthInterceptor.ATTR_USER, users.findByUsername("platform_admin").orElseThrow());
        var target = user("limit-target","USER");
        target.setNickname("display");
        users.saveAndFlush(target);
        var data = new java.util.ArrayList<com.aiops.punish.UserPunishment>();
        for (int i = 0; i < 128; i++) {
            var row = new com.aiops.punish.UserPunishment();
            row.setUserId(i % 2 == 0 ? target.getId() : 123456789L);
            row.setOperator("test"); row.setKind("LIMIT");
            row.setStartAt(Instant.now()); row.setCreatedAt(Instant.EPOCH.plusSeconds(1000000 + i));
            data.add(row);
        }
        punishments.saveAllAndFlush(data);
        try {
            checkReads("restrictions", 3, () -> {
                var rows = restrictions.list(request).getData();
                org.junit.jupiter.api.Assertions.assertEquals(128, rows.size());
                for (int i = 0; i < rows.size(); i++) {
                    var row = rows.get(i);
                    org.junit.jupiter.api.Assertions.assertEquals(i % 2 == 0 ? "#123456789" : "limit-target", row.get("username"));
                    org.junit.jupiter.api.Assertions.assertEquals(i % 2 == 0 ? "" : "display", row.get("nickname"));
                }
            });
        } finally { punishments.deleteAllInBatch(data); }
    }

    private Host hostA;
    private Host hostB;
    private TeamMember manager;
    private TerminalRecording otherA, ownA, otherB, ownB;

    @BeforeEach void setup() {
        indexes.deleteAll(); members.deleteAll(); hosts.deleteAll(); teams.deleteAll(); users.deleteAll();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        config.set(SystemConfigService.KEY_FORTRESS_RECORDING, "true");
        config.set(SystemConfigService.KEY_FORTRESS_LIVE_SESSIONS, "true");
        SysUser admin = user("platform_admin", "ADMIN");
        SysUser lead = user("team_admin", "USER");
        SysUser member = user("plain_user", "USER");
        Team a = team("团队甲", admin.getId());
        Team b = team("团队乙", admin.getId());
        manager = membership(a.getId(), lead.getId(), TeamRole.ADMIN);
        membership(b.getId(), member.getId(), TeamRole.OPERATOR);
        hostA = host("甲主机", "10.1.0.1", a.getId());
        hostB = host("乙主机", "10.2.0.1", b.getId());
        otherA = recording("other-a", "someone_else", hostA);
        ownA = recording("own-a", "team_admin", hostA);
        otherB = recording("other-b", "someone_else", hostB);
        ownB = recording("own-b", "plain_user", hostB);
        when(sockets.activeSessions()).thenReturn(List.of(session(otherA), session(ownA), session(otherB), session(ownB)));
    }

    private SysUser user(String name, String role) {
        SysUser u = new SysUser(); u.setUsername(name); u.setPassword("synthetic"); u.setRole(role);
        return users.save(u);
    }
    private Team team(String name, Long creator) {
        Team t = new Team(); t.setName(name); t.setOwnerId(creator); return teams.save(t);
    }
    private TeamMember membership(Long team, Long user, TeamRole role) {
        TeamMember m = new TeamMember(); m.setTeamId(team); m.setUserId(user); m.setRole(role); return members.save(m);
    }
    private Host host(String name, String ip, Long team) {
        Host h = new Host(); h.setName(name); h.setHost(ip); h.setUsername("qa");
        h.setPasswordEnc("synthetic"); h.setCreatedBy("team_admin"); h.setTeamId(team); return hosts.save(h);
    }
    private TerminalRecording recording(String session, String user, Host host) {
        TerminalRecording r = new TerminalRecording(); r.setSessionId(session); r.setUsername(user);
        r.setHostId(host.getId()); r.setHostName(host.getName()); r.setFilePath("synthetic/" + session + ".jsonl");
        r.setStartedAt(Instant.now()); r.setEndedAt(Instant.now()); r.setStatus(TerminalRecording.STATUS_COMPLETED);
        r = indexes.save(r);
        when(recordings.detail(eq(r.getId()), anyInt())).thenReturn(Map.of(
            "recording", Map.of("id", r.getId(), "hostId", host.getId(), "username", user),
            "events", List.of(), "eventsTruncated", false));
        return r;
    }
    private Map<String, Object> session(TerminalRecording r) {
        return Map.of("id", r.getSessionId(), "hostId", r.getHostId(), "hostName", r.getHostName(), "username", r.getUsername());
    }
    private String token(String name) { return "Bearer " + jwt.issue(name); }

    @Test void teamManagerOnlySeesManagedTeamAssets() throws Exception {
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items[0].hostId").value(hostA.getId().intValue()))
            .andExpect(jsonPath("$.data.items[1].hostId").value(hostA.getId().intValue()));
    }
    @Test void platformManagerCanSeeGlobalIndexes() throws Exception {
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("platform_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(4));
    }
    @Test void normalMemberOnlySeesOwnAuthorizedRecording() throws Exception {
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("plain_user")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(ownB.getId().intValue()));
    }
    @Test void foreignRecordingCannotBeReadOrDownloadedEvenWhenIdIsKnown() throws Exception {
        mvc.perform(get("/api/admin/terminal/recordings/" + otherB.getId()).header("Authorization", token("team_admin")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/terminal/recordings/" + otherB.getId() + "/download").header("Authorization", token("team_admin")))
            .andExpect(status().isForbidden());
        verify(recordings, never()).detail(eq(otherB.getId()), anyInt());
        verify(recordings, never()).exportJsonl(eq(otherB.getId()), any());
    }
    @Test void roleDowngradeImmediatelyRemovesSupervisionButKeepsOwnReadableRecord() throws Exception {
        manager.setRole(TeamRole.READONLY); members.save(manager);
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value(ownA.getId().intValue()));
        mvc.perform(get("/api/admin/terminal/recordings/" + otherA.getId()).header("Authorization", token("team_admin")))
            .andExpect(status().isForbidden());
    }
    @Test void removedCreatorCannotUseOwnHistoricalLink() throws Exception {
        members.deleteById(manager.getId());
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/api/admin/terminal/recordings/" + ownA.getId()).header("Authorization", token("team_admin")))
            .andExpect(status().isForbidden());
    }
    @Test void liveSessionListAndForceCloseUseSameScope() throws Exception {
        mvc.perform(get("/api/admin/terminal/sessions").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(post("/api/admin/terminal/sessions/other-b/close").header("Authorization", token("team_admin")))
            .andExpect(status().isForbidden());
        verify(sockets, never()).forceClose(eq("other-b"), anyString());
        when(sockets.forceClose("other-a", "team_admin")).thenReturn(true);
        mvc.perform(post("/api/admin/terminal/sessions/other-a/close").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.closed").value(true));
        verify(sockets).forceClose("other-a", "team_admin");
    }
    @Test void stoppingRecordingDoesNotHideAuthorizedHistory() throws Exception {
        config.set(SystemConfigService.KEY_FORTRESS_RECORDING, "false");
        mvc.perform(get("/api/admin/terminal/recordings").header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
        mvc.perform(get("/api/admin/terminal/recordings/" + ownA.getId()).header("Authorization", token("team_admin")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.recording.filePath").doesNotExist());
    }

    @Test void damagedDownloadReturnsStructuredErrorInsteadOfAFile() throws Exception {
        doThrow(new com.aiops.common.BizException(500, "录像文件存在损坏内容"))
            .when(recordings).exportJsonl(eq(ownA.getId()), any());
        mvc.perform(get("/api/admin/terminal/recordings/" + ownA.getId() + "/download")
                .header("Authorization", token("team_admin")))
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(header().doesNotExist("Content-Disposition"))
            .andExpect(jsonPath("$.message").value("录像文件存在损坏内容"));
    }
}
