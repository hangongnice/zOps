package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.config.PlatformAccountService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:registration_invites;MODE=MySQL;DB_CLOSE_DELAY=-1", "AIOPS_INITIAL_SETUP_TOKEN=fixture-setup-token-0123456789abcdef"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RegistrationInvitationFlowTest {
    @Autowired AuthService auth;
    @Autowired PlatformAccountService accounts;
    @Autowired RegistrationInvitationService invitations;
    @Autowired RegistrationInvitationRepository inviteRepo;
    @Autowired SystemConfigService config;
    @Autowired UserRepositories.UserRepo users;
    @Autowired TeamRepository teams;
    @Autowired TeamMemberRepository members;
    @Autowired TeamJoinRequestRepository requests;
    @Autowired TeamService teamService;
    @Autowired RegistrationOnboardingService onboarding;
    @Autowired SecurityService security;
    @Autowired MockMvc mvc;
    @MockitoBean EmailCodeService emailCodes;
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private SysUser admin;

    @BeforeEach void setUp() {
        requests.deleteAll(); members.deleteAll(); teams.deleteAll(); inviteRepo.deleteAll(); users.deleteAll();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "");
        config.set(PlatformAccountService.INITIAL_SETUP_COMPLETED, "false");
        when(emailCodes.verify(anyString(), anyString())).thenReturn(true);
        var first = new AuthService.RegisterRequest("initial_admin", "Initial-password-2026.", "管理员");
        first.setEmail("initial@example.test"); first.setDeploymentMode("enterprise"); first.setSetupToken("fixture-setup-token-0123456789abcdef");
        auth.register(first, "initialize-" + SEQUENCE.incrementAndGet());
        admin = users.findByUsername("initial_admin").orElseThrow();
    }
    private AuthService.RegisterRequest request(String username, String code) {
        var r = new AuthService.RegisterRequest(username, "Member-password-2026.", username);
        r.setEmail(username + "@example.test"); r.setCode("123456"); r.setInviteCode(code); return r;
    }
    private SysUser register(String username, String code) {
        auth.register(request(username, code), "register-" + SEQUENCE.incrementAndGet());
        return users.findByUsername(username).orElseThrow();
    }
    private SysUser user(String name) {
        var user = new SysUser(); user.setUsername(name); user.setPassword("test-only-hash");
        return users.saveAndFlush(user);
    }
    private Cookie cookie(SysUser user) {
        return new Cookie(AuthInterceptor.TOKEN_COOKIE, security.issue(user.getUsername(), 0));
    }

    @Test void onlyPlatformAdminsCanIssueListAndRevokeCodes() throws Exception {
        SysUser ordinary = user("ordinary");
        mvc.perform(post("/api/registration/invitations").cookie(cookie(ordinary))).andExpect(status().isForbidden());
        mvc.perform(get("/api/registration/invitations").cookie(cookie(ordinary))).andExpect(status().isForbidden());
        mvc.perform(post("/api/registration/invitations").cookie(cookie(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.code").isString());
        var issued = invitations.issue(admin);
        mvc.perform(post("/api/registration/invitations/" + issued.invitation().id() + "/revoke").cookie(cookie(ordinary)))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/registration/invitations").cookie(cookie(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].codeHash").doesNotExist());
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        assertThrows(BizException.class, () -> invitations.issue(admin));
    }

    @Test void oneCodeRegistersOnlyOneUserAndOnlyItsDigestIsStored() {
        var issued = invitations.issue(admin);
        SysUser registered = register("first_member", issued.code());
        var persisted = inviteRepo.findById(issued.invitation().id()).orElseThrow();
        assertEquals(64, persisted.codeHash.length()); assertNotEquals(issued.code(), persisted.codeHash);
        assertEquals(registered.getId(), persisted.usedBy);
        assertTrue(registered.isTeamSelectionRequired());
        assertTrue(members.findByUserId(registered.getId()).isEmpty());
        assertThrows(BizException.class, () -> register("second_member", issued.code()));
        assertTrue(users.findByUsername("second_member").isEmpty());
    }

    @Test void failedRegistrationDoesNotConsumeInvitationAndInvalidCodesCannotSendVerificationMail() {
        var issued = invitations.issue(admin);
        var invalid = request("invalid_password", issued.code()); invalid.setPassword("short");
        assertThrows(BizException.class, () -> auth.register(invalid, "invalid-" + SEQUENCE.incrementAndGet()));
        assertDoesNotThrow(() -> invitations.validate(issued.code()));
        assertThrows(BizException.class, () -> auth.sendRegisterEmailCode("recipient@example.test", "bad-code"));
        verify(emailCodes, never()).send(anyString());
        register("valid_after_retry", issued.code());
    }

    @Test void revocationAndAccountCreationAreAtomic() {
        var issued = invitations.issue(admin); invitations.revoke(issued.invitation().id(), admin);
        SysUser candidate = new SysUser(); candidate.setUsername("rolled_back"); candidate.setPassword("test-hash");
        assertThrows(BizException.class, () -> accounts.createMember(candidate, issued.code()));
        assertTrue(users.findByUsername("rolled_back").isEmpty());
        assertNull(inviteRepo.findById(issued.invitation().id()).orElseThrow().usedBy);
    }

    @Test void concurrentRegistrationsCannotConsumeTheSameCodeTwice() throws Exception {
        var code = invitations.issue(admin).code(); var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = List.<Callable<Boolean>>of(() -> attemptRegister("race_one", code, barrier), () -> attemptRegister("race_two", code, barrier));
            int accepted = 0;
            for (var result : pool.invokeAll(tasks)) if (result.get(20, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted); assertEquals(2, users.count());
        }
    }
    private boolean attemptRegister(String username, String code, CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try { register(username, code); return true; } catch (BizException expected) { return false; }
    }

    @Test void selectingAGroupGrantsNoMembershipUntilItsLeaderApproves() throws Exception {
        SysUser leader = user("group_leader"); Team team = teamService.createTeam("选组测试", null, leader);
        SysUser stranger = user("other_leader"); teamService.createTeam("其他组", null, stranger);
        SysUser applicant = register("new_applicant", invitations.issue(admin).code());
        assertTrue(onboarding.state(applicant).required());
        assertThrows(BizException.class, () -> teamService.createTeam("绕过审核", null, applicant));
        onboarding.apply(team.getId(), applicant);
        assertFalse(onboarding.state(applicant).required());
        assertFalse(members.existsByTeamIdAndUserId(team.getId(), applicant.getId()));
        Long id = onboarding.pending(team.getId(), leader).getFirst().id();
        assertThrows(BizException.class, () -> onboarding.review(team.getId(), id, true, applicant));
        assertThrows(BizException.class, () -> onboarding.review(team.getId(), id, true, stranger));
        assertThrows(BizException.class, () -> onboarding.review(team.getId(), id, true, admin));
        mvc.perform(post("/api/teams/" + team.getId() + "/join-requests/" + id + "/review")
            .cookie(cookie(leader)).contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest());
        onboarding.review(team.getId(), id, true, leader);
        assertEquals(TeamRole.OPERATOR, members.findByTeamIdAndUserId(team.getId(), applicant.getId()).orElseThrow().getRole());
        SysUser fresh = users.findById(applicant.getId()).orElseThrow();
        assertFalse(fresh.isTeamSelectionRequired()); assertEquals(team.getId(), fresh.getDefaultTeamId());
        assertThrows(BizException.class, () -> onboarding.review(team.getId(), id, true, leader));
        assertEquals(2, members.countByTeamId(team.getId()));
    }

    @Test void rejectedApplicationsCanChooseAgainAndDissolvedGroupsCannotApprove() {
        SysUser leader = user("review_leader"); Team team = teamService.createTeam("审核组", null, leader);
        SysUser applicant = register("retry_applicant", invitations.issue(admin).code());
        onboarding.apply(team.getId(), applicant);
        onboarding.review(team.getId(), onboarding.pending(team.getId(), leader).getFirst().id(), false, leader);
        assertTrue(onboarding.state(applicant).required());
        onboarding.apply(team.getId(), applicant);
        Long pending = onboarding.pending(team.getId(), leader).getFirst().id();
        team.setDissolvedAt(java.time.Instant.now()); teams.saveAndFlush(team);
        assertTrue(onboarding.state(applicant).required());
        assertThrows(BizException.class, () -> onboarding.review(team.getId(), pending, true, leader));
        assertFalse(members.existsByTeamIdAndUserId(team.getId(), applicant.getId()));
    }

    @Test void concurrentGroupSelectionsCreateOnlyOnePendingApplication() throws Exception {
        Team one = teamService.createTeam("申请组一", null, user("leader_one"));
        Team two = teamService.createTeam("申请组二", null, user("leader_two"));
        SysUser applicant = register("concurrent_applicant", invitations.issue(admin).code());
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = List.<Callable<Boolean>>of(() -> apply(one.getId(), applicant, barrier), () -> apply(two.getId(), applicant, barrier));
            int accepted = 0;
            for (var result : pool.invokeAll(tasks)) if (result.get(20, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
            assertEquals(1, requests.findByUserIdAndStatusOrderByIdDesc(applicant.getId(), "PENDING").size());
        }
    }
    private boolean apply(Long teamId, SysUser applicant, CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try { onboarding.apply(teamId, applicant); return true; } catch (BizException expected) { return false; }
    }
}
