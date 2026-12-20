package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.alert.OpsAlert;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.metric.HostMetric;
import com.aiops.release.ReleaseService;
import com.aiops.release.WebsiteClusterDirectory;
import com.aiops.release.WebsiteClusterService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalService;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamMemberRepository;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlatformReadOnlyToolsTest {
    private SysUser user;
    private Host host1;
    private HostService hostService;
    private UserRepositories.UserRepo userRepo;

    @BeforeEach
    void setUp() {
        user = new SysUser();
        user.setId(7L);
        user.setUsername("alice");
        user.setRole(SysUser.ROLE_USER);
        user.setStatus(1);

        host1 = new Host();
        host1.setId(101L);
        host1.setName("prod-web-01");
        host1.setHost("10.0.0.10");
        host1.setPort(22);
        host1.setCreatedBy("alice");

        hostService = mock(HostService.class);
        userRepo = mock(UserRepositories.UserRepo.class);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user));
        when(hostService.listVisible("alice")).thenReturn(List.of(host1));
        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(host1).stream()
            .map(row -> new com.aiops.host.HostSummaryRow(row.getId(), row.getName(), row.getHost(), row.getPort(), row.getStatus(), row.getOsDesc(), row.getLastCheckAt())).toList());
        when(hostService.listVisibleIds("alice")).thenReturn(List.of(101L));
        when(hostService.require(101L)).thenReturn(host1);
    }

    @Test
    void listActiveAlertsEnforcesScopeAndRendersAlerts() {
        var alertRepo = mock(AlertRepositories.OpsAlertRepo.class);
        var diagRepo = mock(AlertRepositories.AlertDiagnosisRepo.class);
        var config = mock(SystemConfigService.class);
        when(config.personalMode()).thenReturn(true);

        OpsAlert alert = new OpsAlert();
        alert.setHostId(101L);
        alert.setHostName("prod-web-01");
        alert.setRuleName("CPU 过高");
        alert.setMetric("cpu_pct");
        alert.setValue(93.5);
        alert.setThreshold(85.0);
        alert.setLevel("critical");
        alert.setPriority("P1");
        alert.setStatus(OpsAlert.STATUS_OPEN);
        alert.setFirstAt(Instant.now());
        alert.setLastAt(Instant.now());

        when(alertRepo.findScopedVisible(eq(List.of(101L)), eq("alice"), eq(7L), eq(false), isNull(),
            eq("open"), isNull(), any(Pageable.class))).thenReturn(List.of(alert));
        when(diagRepo.findByUserIdAndAlertIdIn(eq(7L), anyList())).thenReturn(List.of());

        var tool = new ListActiveAlertsTool(alertRepo, diagRepo, hostService, userRepo, config);
        assertTrue(tool.readOnly());

        String out = tool.execute(Map.of(), new ToolContext("alice", null, Set.of(101L)));
        assertTrue(out.contains("prod-web-01"));
        assertTrue(out.contains("CPU 过高"));
        assertTrue(out.contains("93.5%"));

        String denied = tool.execute(Map.of("hostId", 999L), new ToolContext("alice", null, Set.of(101L)));
        assertTrue(denied.contains("不在当前排查允许的范围内"));
    }

    @Test
    void getHostMetricsReturnsSnapshotAndBlocksOutOfScopeHost() {
        var metricRepo = mock(MetricRepositories.HostMetricRepo.class);
        HostMetric m = new HostMetric();
        m.setHostId(101L);
        m.setCollectedAt(Instant.now());
        m.setCpuPct(42.3);
        m.setMemPct(61.0);
        m.setDiskPct(55.5);
        m.setLoad1(1.25);
        m.setLoad5(1.10);
        m.setLoad15(0.95);
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(101L)).thenReturn(Optional.of(m));

        var tool = new GetHostMetricsTool(hostService, metricRepo);
        assertTrue(tool.readOnly());

        String single = tool.execute(Map.of("hostId", 101L), new ToolContext("alice", 101L));
        assertTrue(single.contains("prod-web-01"));
        assertTrue(single.contains("42.3%"));
        assertTrue(single.contains("61.0%"));

        String blocked = tool.execute(Map.of("hostId", 202L), new ToolContext("alice", 101L, Set.of(101L)));
        assertTrue(blocked.contains("不在当前排查允许的范围内"));
    }

    @Test
    void listReleasesFormatsProjectsAndRuns() {
        var releaseService = mock(ReleaseService.class);
        var proj = new ReleaseService.Project("p1", "user:alice", "portal-web", "ZIP");
        var target = new ReleaseService.Target("t1", "p1", "prod", 101L, "bind", 80, 0, "/health", "pkg1");
        var pkg = new ReleaseService.Artifact("pkg1", "p1", "v1.2.0", "portal.zip", "sha", 1024, "alice", 1000L, true);
        var run = new ReleaseService.Run("r1", "t1", "pkg1", 7L, "alice", 1000L, 1000L, 2000L, "SUCCESS", "VERIFY", "验收通过", false);
        when(releaseService.overview(101L, user)).thenReturn(
            new ReleaseService.Overview(List.of(proj), List.of(target), List.of(pkg), List.of(run), List.of(), true, true));

        var tool = new ListReleasesTool(releaseService, hostService, userRepo);
        assertTrue(tool.readOnly());

        String out = tool.execute(Map.of("hostId", 101L), new ToolContext("alice", 101L));
        assertTrue(out.contains("portal-web"));
        assertTrue(out.contains("v1.2.0"));
        assertTrue(out.contains("SUCCESS"));
    }

    @Test
    void getWebsiteClusterStatusRendersClusterAndNodes() {
        var dir = mock(WebsiteClusterDirectory.class);
        var node = new WebsiteClusterService.Node("t1", 101L, "prod-web-01", 18089, "r1", "RUNNING", "已验收");
        var site = new WebsiteClusterService.Site("c1", "p1", 10L, "web-cluster", 101L, "prod-web-01",
            "10.0.0.10", 8080, 18089, "demo.local", "req1", "pkg1", "pkg1", "DEPLOY", "ACTIVE",
            "alice", "已切换生效", 2000L, List.of(node), 0);
        var listing = new WebsiteClusterDirectory.Listing(site, "portal-web", "user:alice", 101L, true,
            "v1.2.0", "v1.2.0", Map.of("t1", "prod"));
        when(dir.list(user)).thenReturn(new WebsiteClusterDirectory.Directory(List.of(), List.of(), List.of(listing), List.of()));

        var tool = new GetWebsiteClusterStatusTool(dir, userRepo);
        assertTrue(tool.readOnly());

        String out = tool.execute(Map.of(), new ToolContext("alice", 101L));
        assertTrue(out.contains("web-cluster"));
        assertTrue(out.contains("demo.local:8080"));
        assertTrue(out.contains("v1.2.0"));
        assertTrue(out.contains("prod-web-01"));
    }

    @Test
    void listPendingApprovalsRendersPendingTeamRequests() {
        var memberRepo = mock(TeamMemberRepository.class);
        var approvalService = mock(TeamApprovalService.class);
        TeamMember tm = new TeamMember();
        tm.setTeamId(3L);
        tm.setUserId(7L);
        when(memberRepo.findByUserId(7L)).thenReturn(List.of(tm));

        TeamApproval a = new TeamApproval();
        a.setTeamId(3L);
        a.setHostId(101L);
        a.setHostName("prod-web-01");
        a.setApplicantName("bob");
        a.setCommand("systemctl restart nginx");
        a.setReason("配置更新");
        a.setRisk(TeamApproval.RISK_MEDIUM);
        a.setStatus(TeamApproval.STATUS_PENDING);
        when(approvalService.list(3L, user)).thenReturn(List.of(a));

        var tool = new ListPendingApprovalsTool(memberRepo, approvalService, userRepo);
        assertTrue(tool.readOnly());

        String out = tool.execute(Map.of(), new ToolContext("alice", 101L));
        assertTrue(out.contains("systemctl restart nginx"));
        assertTrue(out.contains("bob"));
    }
}
