package com.aiops.host;

import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.security.SecurityService;
import com.aiops.team.Team;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import jakarta.persistence.EntityManager;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false, properties =
    "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.aiops.host.HostServiceVisibilityTest$SqlCapture")
@ActiveProfiles("test")
@Import({HostService.class, TeamService.class, com.aiops.team.work.WorkLedger.class, HostAddressGuard.class, AppProperties.class})
class HostServiceVisibilityTest {
    @Autowired EntityManager em;
    @Autowired HostService service;
    @MockitoBean SecurityService crypto;
    @MockitoBean SystemConfigService config;
    private SysUser viewer;

    @BeforeEach
    void prepareViewer() {
        viewer = new SysUser();
        viewer.setUsername("viewer");
        viewer.setRole(SysUser.ROLE_ADMIN);
        viewer.setPassword("synthetic");
        em.persist(viewer);
    }

    @Test
    void allProjectionsUseCurrentMembershipEvenForCreatorAndPlatformAdmin() {
        Team team = team("active");
        TeamMember member = join(team, TeamRole.ADMIN);
        Team dissolved = team("old");
        join(dissolved, TeamRole.ADMIN);
        dissolved.setDissolvedAt(Instant.now());
        host("archived", "viewer", dissolved);
        host("other-team", "viewer", team("unrelated"));
        host("not-mine", "other", null);
        host("legacy", null, null);
        Host own = host("own", "viewer", null);
        Host shared = host("shared", "other", team);
        Host created = host("created", "viewer", team);
        List<Long> ids = List.of(created.getId(), shared.getId(), own.getId());

        assertVisible("viewer", ids, List.of(true, true, true));
        member.setRole(TeamRole.OPERATOR);
        assertVisible("viewer", ids, List.of(false, false, true));
        assertTrue(service.listVisibleViews("viewer").stream().allMatch(HostService.HostView::canWriteManaged));
        member.setRole(TeamRole.READONLY);
        assertVisible("viewer", ids, List.of(false, false, true));
        assertEquals(List.of(false, false, true), service.listVisibleViews("viewer").stream()
                .map(HostService.HostView::canWriteManaged).toList());
        em.remove(member);
        assertVisible("viewer", List.of(own.getId()), List.of(true));
        assertVisible("missing", List.of(), List.of());
        assertVisible(null, List.of(), List.of());
        assertVisible("  ", List.of(), List.of());
    }

    @Test
    void personalIgnoresTeamMembershipAndSystemRetainsItsOwnScope() {
        Team team = team("team");
        join(team, TeamRole.ADMIN);
        Host own = host("own", "viewer", team("former"));
        Host shared = host("shared", "other", team);
        Host legacy = host("legacy", null, null);
        when(config.personalMode()).thenReturn(true);
        assertVisible("viewer", List.of(own.getId()), List.of(true));
        assertVisible("system", List.of(legacy.getId(), shared.getId(), own.getId()), List.of(true, true, true));
    }

    @Test
    void listMatchesDetailIncludingCredentialFlagsAndInvalidatedVerification() {
        Host key = host("key", "viewer", null);
        key.setAuthType(Host.AUTH_PRIVATE_KEY);
        key.setPasswordEnc("");
        key.setPrivateKeyEnc("synthetic-key");
        key.setPassphraseEnc("synthetic-phrase");
        key.setStatus(Host.STATUS_OFFLINE);
        key.setLastCheckAt(Instant.parse("2026-01-01T12:00:00Z"));
        key.setLastCheckError("fixture");
        key.setHostKeyType("key-type");
        key.setHostKeyFp("fingerprint");
        key.setOsDesc("os");
        key.setEnv("env");
        key.setRoom("room");
        key.setOwner("owner");
        key.setTags("tags");
        key.setNote("note");
        key.setSpecCpu(4);
        key.setSpecMemMb(8192);
        key.setSpecDiskGb(256);
        key.setExpireAt(LocalDate.of(2030, 1, 1));
        Host password = host("password", "viewer", null);
        password.setStatus(Host.STATUS_ONLINE);
        HostService.HostView unverified = service.listVisibleViews("viewer").getLast();
        assertTrue(unverified.hasPrivateKey());
        assertTrue(unverified.hasPassphrase());
        assertNull(unverified.sshVerifiedAt());
        service.recordSshVerification(key, true);
        service.recordSshVerification(password, true);
        em.flush();
        em.clear();
        var rows = service.listVisibleViews("viewer");
        assertEquals(List.of(service.getForViewer(password.getId(), "viewer"),
            service.getForViewer(key.getId(), "viewer")), rows);
        assertTrue(rows.stream().allMatch(h -> h.sshVerifiedAt() != null));
        assertFalse(rows.toString().contains("synthetic"));
        em.find(Host.class, key.getId()).setPassphraseEnc("changed");
        em.find(Host.class, password.getId()).setPasswordEnc("changed");
        assertTrue(service.listVisibleViews("viewer").stream().allMatch(h -> h.sshVerifiedAt() == null));
    }

    @Test
    void oneOrManySharedHostsCostTwoSelectsAndMonitorReadsNoCredentials() {
        Team first = team("first");
        join(first, TeamRole.ADMIN);
        host("single", "viewer", first);
        assertEquals(1, twoQueries(() -> service.listVisibleViews("viewer"), false).size());
        Team second = team("second");
        join(second, TeamRole.READONLY);
        for (int i = 1; i < 128; i++) host("node-" + i, "other", i % 2 == 0 ? first : second);
        var views = twoQueries(() -> service.listVisibleViews("viewer"), false);
        assertEquals(128, views.size());
        assertEquals(64, views.stream().filter(HostService.HostView::canManage).count());
        assertEquals(128, twoQueries(() -> service.listVisibleSummaries("viewer"), true).size());
        var visible = twoQueries(() -> service.listVisibleIds("viewer"), true);
        assertEquals(128, visible.size());
        for (int n : List.of(1, 7, 50, 125)) {
            var wanted = visible.subList(0,n);
            var requested = new ArrayList<>(wanted);
            requested.add(wanted.getFirst());
            requested.add(-1L);
            var allowed = twoQueries(() -> service.listVisibleIdsIn("viewer", requested), true);
            assertEquals(new java.util.HashSet<>(wanted), new java.util.HashSet<>(allowed));
            assertEquals(n, allowed.size());
        }
    }

    private <T> T twoQueries(Supplier<T> read, boolean monitor) {
        em.flush();
        em.clear();
        List<String> sql = new ArrayList<>();
        SqlCapture.current.set(sql);
        try {
            T result = read.get();
            assertEquals(2, sql.size(), sql::toString);
            assertTrue(sql.getFirst().contains("team_member"));
            assertFalse(sql.getFirst().contains("password"));
            assertTrue(sql.getLast().contains(" from host "));
            if (monitor) assertFalse(sql.getLast().contains("_enc"));
            return result;
        } finally {
            SqlCapture.current.remove();
        }
    }

    public static class SqlCapture implements StatementInspector {
        static final ThreadLocal<List<String>> current = new ThreadLocal<>();
        @Override public String inspect(String sql) {
            if (current.get() != null) current.get().add(sql);
            return sql;
        }
    }

    private void assertVisible(String operator, List<Long> ids, List<Boolean> canManage) {
        assertTrue(service.listVisibleIdsIn(operator, List.of()).isEmpty());
        var requested = new ArrayList<>(ids);
        requested.addAll(em.createQuery("select h.id from Host h", Long.class).getResultList());
        assertEquals(new java.util.HashSet<>(ids), new java.util.HashSet<>(service.listVisibleIdsIn(operator, requested)));
        em.flush();
        var views = service.listVisibleViews(operator);
        assertEquals(ids, views.stream().map(HostService.HostView::id).toList());
        assertEquals(canManage, views.stream().map(HostService.HostView::canManage).toList());
        assertEquals(ids, service.listVisible(operator).stream().map(Host::getId).toList());
        assertEquals(ids, service.listVisibleSummaries(operator).stream().map(HostSummaryRow::id).toList());
        assertEquals(ids, service.listVisibleIds(operator));
    }

    private Team team(String name) {
        Team t = new Team();
        t.setName(name);
        t.setOwnerId(99L);
        em.persist(t);
        return t;
    }

    private TeamMember join(Team team, TeamRole role) {
        TeamMember member = new TeamMember();
        member.setUserId(viewer.getId());
        member.setTeamId(team.getId());
        member.setRole(role);
        em.persist(member);
        return member;
    }

    private Host host(String name, String creator, Team team) {
        Host host = new Host();
        host.setHost(name + ".invalid");
        host.setName(name);
        host.setUsername("fixture");
        host.setPasswordEnc("synthetic-password");
        host.setCreatedBy(creator);
        if (team != null) host.setTeamId(team.getId());
        em.persist(host);
        return host;
    }
}
