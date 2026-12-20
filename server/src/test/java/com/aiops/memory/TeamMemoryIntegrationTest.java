package com.aiops.memory;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.SaveMemoryTool;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.team.Team;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class TeamMemoryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired SystemConfigService config;
    @Autowired UserRepositories.UserRepo users;
    @Autowired TeamService teams;
    @Autowired TeamMemberRepository members;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired MemoryRepositories.FaultMemoryRepo faultRepo;
    @Autowired MemoryRepositories.UserMemoryRepo normRepo;
    @Autowired FaultMemoryService faults;
    @Autowired UserMemoryService norms;
    @Autowired MemoryScopeService scopes;
    @Autowired SaveMemoryTool saveTool;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    private String previousMode;
    private SysUser lead, colleague, operator, readonly, outsider, platform;
    private Team alpha, beta;
    private Host alphaHost, betaHost;
    private static final String PASSWORD = new BCryptPasswordEncoder().encode("memory-test-123");

    @org.springframework.test.context.transaction.BeforeTransaction
    void enterTeamMode() {
        previousMode = config.deploymentMode();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
    }

    @org.springframework.test.context.transaction.AfterTransaction
    void restoreMode() {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, previousMode);
    }

    @BeforeEach
    void setup() {
        lead = user("memory_lead", false);
        colleague = user("memory_colead", false);
        operator = user("memory_operator", false);
        readonly = user("memory_readonly", false);
        outsider = user("memory_outsider", false);
        platform = user("memory_platform", true);
        alpha = teams.createTeam("记忆测试甲组", "", lead);
        beta = teams.createTeam("记忆测试乙组", "", outsider);
        member(alpha, colleague, TeamRole.ADMIN);
        member(alpha, operator, TeamRole.OPERATOR);
        member(alpha, readonly, TeamRole.READONLY);
        alphaHost = host(alpha, lead, "甲组主机");
        betaHost = host(beta, outsider, "乙组主机");
    }

    @Test
    void onlyCurrentTeamLeadersCanBrowseAndManageEvenIfPlatformAdmin() throws Exception {
        for (SysUser denied : List.of(operator, readonly, outsider, platform)) {
            Cookie cookie = login(denied);
            mvc.perform(get("/api/memory/access").param("teamId", alpha.getId().toString()).cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.canManage").value(false));
            for (String path : List.of("faults", "my")) {
                mvc.perform(get("/api/memory/" + path).param("teamId", alpha.getId().toString()).cookie(cookie))
                    .andExpect(status().isForbidden());
                mvc.perform(post("/api/memory/" + path).param("teamId", alpha.getId().toString()).cookie(cookie)
                    .contentType("application/json").content("{\"symptom\":\"磁盘满\",\"rootCause\":\"日志过大\",\"content\":\"先检查日志\"}"))
                    .andExpect(status().isForbidden());
            }
        }
    }

    @Test
    void hostPreferenceCannotPointIntoAnotherTeamAndNullRestoresGeneralScope() throws Exception {
        String team = alpha.getId().toString();
        Cookie who = login(lead);
        String endpoint = "/api/memory/my";
        mvc.perform(post(endpoint).param("teamId",team).cookie(who).contentType("application/json")
            .content("{\"content\":\"只查本机\",\"hostId\":" + betaHost.getId() + "}")).andExpect(status().isForbidden());
        mvc.perform(post(endpoint).param("teamId",team).cookie(who).contentType("application/json")
            .content("{\"content\":\"只查本机\",\"hostId\":" + alphaHost.getId() + "}")).andExpect(status().isOk());
        UserMemory row = normRepo.findByTeamIdOrderByUpdatedAtDesc(alpha.getId()).getFirst();
        assertTrue(norms.renderForSession(lead.getUsername(), null, alphaHost.getId()).contains("只查本机"));
        org.junit.jupiter.api.Assertions.assertFalse(norms.renderForSession(lead.getUsername(),null,betaHost.getId()).contains("只查本机"));
        mvc.perform(put(endpoint + "/" + row.getId()).param("teamId",team).cookie(who).contentType("application/json")
            .content("{\"hostId\":null}")).andExpect(status().isOk()).andExpect(jsonPath("$.data.hostId").isEmpty());
    }

    @Test
    void leadersShareOneLibraryAndCannotManageAnotherTeamsRows() throws Exception {
        long id = createFault(lead, alpha);
        mvc.perform(get("/api/memory/faults").param("teamId", alpha.getId().toString()).cookie(login(colleague)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(id));
        mvc.perform(put("/api/memory/faults/" + id).param("teamId", alpha.getId().toString()).cookie(login(colleague))
            .contentType("application/json").content("{\"symptom\":\"磁盘满\",\"rootCause\":\"日志未轮转\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(0));
        Cookie outside = login(outsider);
        mvc.perform(get("/api/memory/faults").param("teamId", beta.getId().toString()).cookie(outside))
            .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(delete("/api/memory/faults/" + id).param("teamId", beta.getId().toString()).cookie(outside))
            .andExpect(status().isForbidden());
    }

    @Test
    void recallPreviewUsesManagementAndHostScopeWithoutRecordingAReference() throws Exception {
        long id = createFault(lead, alpha);
        createFault(outsider, beta);
        String path = "/api/memory/recall-preview";
        String request = "{\"question\":\"检查磁盘\",\"hostId\":" + alphaHost.getId() + "}";
        mvc.perform(post(path).param("teamId", alpha.getId().toString()).cookie(login(operator))
                .contentType("application/json").content(request))
            .andExpect(status().isForbidden());
        var leaderCookie = login(lead);
        mvc.perform(post(path).param("teamId", alpha.getId().toString()).cookie(leaderCookie)
                .contentType("application/json").content("{\"question\":\"磁盘\",\"hostId\":" + betaHost.getId() + "}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(path).param("teamId", alpha.getId().toString()).cookie(leaderCookie)
                .contentType("application/json").content(request))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].id").value(id))
            .andExpect(jsonPath("$.data[0].matchSource").value("KEYWORD"))
            .andExpect(jsonPath("$.data[0].matchedTerms[0]").value("磁盘"));
        assertEquals(0, faultRepo.findById(id).orElseThrow().getHitCount());
        mvc.perform(get("/api/memory/faults/" + id + "/history").param("teamId", alpha.getId().toString()).cookie(leaderCookie))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void ordinaryMembersDiagnosesContributePendingExperienceWhichLeadersVerify() throws Exception {
        FaultMemory pending = faults.rememberForAgent(null, alphaHost.getId(), "甲组故障", "日志过大", "", "df -h", operator.getUsername()).orElseThrow();
        assertEquals(alpha.getId(), pending.getTeamId());
        assertEquals(0, pending.getVerified());
        assertEquals(0, pending.getEnabled());
        mvc.perform(post("/api/memory/faults/" + pending.getId() + "/verify").param("teamId", alpha.getId().toString())
            .cookie(login(lead)).contentType("application/json").content("{\"note\":\"已检查磁盘容量和日志轮转，故障原因核验通过\"}"))
            .andExpect(status().isOk());
        assertEquals(1, faultRepo.findById(pending.getId()).orElseThrow().getVerified());
        assertEquals(1, faultRepo.findById(pending.getId()).orElseThrow().getEnabled());
        assertTrue(faults.listOwned(operator.getId()).isEmpty());
    }

    @Test
    void normsAreSharedWithMembersDuringDiagnosisButNotWithOtherTeamsOrFormerMembers() throws Exception {
        long id = createNorm(lead, alpha, "发布前先检查日志与可用磁盘");
        mvc.perform(get("/api/memory/my").param("teamId", alpha.getId().toString()).cookie(login(colleague)))
            .andExpect(jsonPath("$.data.items[0].id").value(id));
        assertTrue(norms.renderForSession(operator.getUsername(), null, alphaHost.getId()).contains("发布前先检查"));
        assertEquals("", norms.renderForSession(outsider.getUsername(), null, alphaHost.getId()));
        assertEquals("", norms.renderForSession(operator.getUsername(), null, betaHost.getId()));
        assertTrue(scopes.forAgent(operator.getUsername(), null, Set.of(alphaHost.getId(), betaHost.getId()), null).isEmpty());
        members.deleteByTeamIdAndUserId(alpha.getId(), operator.getId());
        assertEquals("", norms.renderForSession(operator.getUsername(), null, alphaHost.getId()));
    }

    @Test
    void teamNormsCannotBeChangedThroughMemberMemoryToolOrAutomaticProfileExtraction() {
        String result = saveTool.execute(Map.of("content", "回答先给结论"), new ToolContext(operator.getUsername(), alphaHost.getId()));
        assertTrue(result.contains("只有本运维组的组长"), result);
        assertEquals(0, norms.mergeExtracted(operator.getId(), null, List.of("回答先给结论")));
        assertTrue(normRepo.findByTeamIdOrderByUpdatedAtDesc(alpha.getId()).isEmpty());
        String saved = saveTool.execute(Map.of("content", "先检查服务健康状态"), new ToolContext(lead.getUsername(), alphaHost.getId()));
        assertTrue(saved.contains("已记住"), saved);
        assertEquals(1, normRepo.findByTeamIdOrderByUpdatedAtDesc(alpha.getId()).size());
    }

    @Test
    void privateHistoryAndTeamMemoriesRemainSeparateAcrossEditionSwitch() throws Exception {
        norms.add(lead.getId(), "个人画像标记", "HABIT", null);
        faults.addManual(lead.getId(), "个人历史经验", "私有根因", "", "");
        createFault(lead, alpha);
        createNorm(lead, alpha, "团队规范标记");
        Cookie cookie = login(lead);
        mvc.perform(get("/api/memory/faults").param("teamId", alpha.getId().toString()).cookie(cookie))
            .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].symptom").value("磁盘满"));
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(status -> config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal"));
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/api/memory/faults").cookie(cookie))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].symptom").value("个人历史经验"));
        mvc.perform(get("/api/memory/my").cookie(cookie))
            .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].content").value("个人画像标记"));
    }

    @Test
    void demotedLeaderImmediatelyLosesAccess() throws Exception {
        Cookie cookie = login(colleague);
        TeamMember member = members.findByTeamIdAndUserId(alpha.getId(), colleague.getId()).orElseThrow();
        member.setRole(TeamRole.OPERATOR);
        members.saveAndFlush(member);
        mvc.perform(get("/api/memory/faults").param("teamId", alpha.getId().toString()).cookie(cookie))
            .andExpect(status().isForbidden());
    }

    private long createFault(SysUser user, Team team) throws Exception {
        String body = mvc.perform(post("/api/memory/faults").param("teamId", team.getId().toString()).cookie(login(user))
            .contentType("application/json").content("{\"symptom\":\"磁盘满\",\"rootCause\":\"日志过大\",\"verifyCommand\":\"df -h\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0)).andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(body).path("data").path("id").asLong();
    }

    private long createNorm(SysUser user, Team team, String content) throws Exception {
        String body = mvc.perform(post("/api/memory/my").param("teamId", team.getId().toString()).cookie(login(user))
            .contentType("application/json").content(new ObjectMapper().writeValueAsString(Map.of("content", content))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(body).path("data").path("id").asLong();
    }

    private Cookie login(SysUser user) throws Exception {
        String header = mvc.perform(post("/api/auth/login").contentType("application/json")
            .content(new ObjectMapper().writeValueAsString(Map.of("username", user.getUsername(), "password", "memory-test-123"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0)).andReturn().getResponse().getHeader("Set-Cookie");
        assertNotNull(header);
        return new Cookie(AuthInterceptor.TOKEN_COOKIE, header.substring(header.indexOf('=') + 1, header.indexOf(';')));
    }

    private SysUser user(String name, boolean admin) {
        SysUser u = new SysUser(); u.setUsername(name); u.setNickname(name); u.setPassword(PASSWORD);
        u.setRole(admin ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER); u.setStatus(1);
        return users.save(u);
    }

    private void member(Team team, SysUser user, TeamRole role) {
        TeamMember m = new TeamMember(); m.setTeamId(team.getId()); m.setUserId(user.getId()); m.setRole(role); members.save(m);
    }

    private Host host(Team team, SysUser creator, String name) {
        Host h = new Host(); h.setName(name); h.setHost("192.0.2.10"); h.setPort(22); h.setUsername("root");
        h.setPasswordEnc("隔离测试夹具，不连接 SSH");
        h.setCreatedBy(creator.getUsername()); h.setTeamId(team.getId()); return hosts.save(h);
    }
}
