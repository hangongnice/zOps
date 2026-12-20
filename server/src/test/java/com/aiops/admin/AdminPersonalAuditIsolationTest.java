package com.aiops.admin;

import com.aiops.agent.AgentSession;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 个人版多账号的审计隔离。
 *
 * <p>旧模型假设「个人版只有一个账号」，于是个人版的审计接口要么全拒、要么全放。
 * 现在个人版可以有多个正常账号：每个人只看自己的会话与主机，不能互相看到。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:personal_audit;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class AdminPersonalAuditIsolationTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired SessionRepositories.SessionRepo sessionRepo;
    @Autowired SecurityService jwt;
    @Autowired com.aiops.config.SystemConfigService systemConfig;

    private Long aliceSessionId;
    private Long bobSessionId;

    @BeforeEach
    void setup() {
        sessionRepo.deleteAll();
        hostRepo.deleteAll();
        userRepo.deleteAll();
        systemConfig.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");

        userRepo.save(user("alice", SysUser.ROLE_USER));
        userRepo.save(user("bob", SysUser.ROLE_USER));
        // 遗留 ADMIN 数据：个人版也不能因此获得别人的审计视野
        userRepo.save(user("legacy_admin", SysUser.ROLE_ADMIN));

        Long aliceHost = hostRepo.save(host("爱丽丝的机器", "10.0.0.1", "alice")).getId();
        Long bobHost = hostRepo.save(host("鲍勃的机器", "10.0.0.2", "bob")).getId();

        aliceSessionId = sessionRepo.save(session("磁盘满", "alice", aliceHost)).getId();
        bobSessionId = sessionRepo.save(session("CPU 高", "bob", bobHost)).getId();
    }

    private static SysUser user(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setNickname(username);
        u.setRole(role);
        u.setStatus(1);
        u.setPassword("synthetic-hash");
        return u;
    }

    private static Host host(String name, String address, String owner) {
        Host h = new Host();
        h.setName(name);
        h.setHost(address);
        h.setUsername("root");
        h.setPasswordEnc("synthetic");
        h.setCreatedBy(owner);
        return h;
    }

    private static AgentSession session(String title, String owner, Long hostId) {
        AgentSession s = new AgentSession();
        s.setTitle(title);
        s.setCreatedBy(owner);
        s.setHostId(hostId);
        s.setTranscript("[]");
        s.setRoundCount(1);
        return s;
    }

    private String bearer(String username) {
        return "Bearer " + jwt.issue(username, 0);
    }

    @Test
    void aliceSeesOnlyHerOwnSessions() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions").header("Authorization", bearer("alice")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].createdBy").value("alice"));
    }

    @Test
    void aliceCannotOpenBobSession() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions/" + bobSessionId)
                .header("Authorization", bearer("alice")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId)
                .header("Authorization", bearer("alice")))
            .andExpect(status().isOk());
        mvc.perform(get("/api/admin/audit/sessions/" + bobSessionId + "/paged")
                .header("Authorization", bearer("alice"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit/sessions/" + bobSessionId + "/messages").param("before", "1")
                .header("Authorization", bearer("alice"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId + "/paged")
                .header("Authorization", bearer("alice"))).andExpect(status().isOk());
    }

    @Test
    void legacyAdminInPersonalModeSeesOnlyOwnSessions() throws Exception {
        // 遗留 ADMIN 数据在个人版不产生特权：只能看到自己名下的（这里为 0 条）
        mvc.perform(get("/api/admin/audit/sessions").header("Authorization", bearer("legacy_admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void hostListIsLimitedToOwnHostsInPersonalMode() throws Exception {
        mvc.perform(get("/api/admin/audit/hosts").header("Authorization", bearer("alice")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].name").value("爱丽丝的机器"));
    }
}
