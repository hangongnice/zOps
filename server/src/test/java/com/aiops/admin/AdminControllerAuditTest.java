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
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.util.List;
import java.time.ZoneId;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 管理员会话审计接口：跨用户列表、筛选、对话详情，以及普通用户与匿名访问的边界。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminControllerAuditTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired SessionRepositories.SessionRepo sessionRepo;
    @Autowired SecurityService jwt;
    @Autowired ObjectMapper mapper;
    @Autowired com.aiops.config.SystemConfigService systemConfig;

    private String adminToken;
    private String aliceToken;

    private Long aliceSessionId;
    private Long bobSessionId;
    private Long hostAId;
    private Long hostBId;

    @BeforeEach
    void setup() {
        sessionRepo.deleteAll();
        hostRepo.deleteAll();
        userRepo.deleteAll();

        userRepo.save(user("admin", "管理员", SysUser.ROLE_ADMIN));
        userRepo.save(user("alice", "爱丽丝", SysUser.ROLE_USER));
        userRepo.save(user("bob", "鲍勃", SysUser.ROLE_USER));

        hostAId = hostRepo.save(host("云靶机A", "10.0.0.1")).getId();
        hostBId = hostRepo.save(host("云靶机B", "10.0.0.2")).getId();

        aliceSessionId = sessionRepo.save(
            session("磁盘满了", "alice", hostAId, transcript())).getId();
        bobSessionId = sessionRepo.save(session("CPU 飙高", "bob", hostBId, "[]")).getId();

        adminToken = jwt.issue("admin");
        aliceToken = jwt.issue("alice");
    }

    private static SysUser user(String username, String nickname, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setPassword("not-a-real-hash");
        u.setNickname(nickname);
        u.setStatus(1);
        u.setRole(role);
        return u;
    }

    private static Host host(String name, String address) {
        Host h = new Host();
        h.setName(name);
        h.setHost(address);
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("encrypted");
        return h;
    }

    private static AgentSession session(String title, String owner, Long hostId,
                                        String transcript) {
        AgentSession s = new AgentSession();
        s.setTitle(title);
        s.setCreatedBy(owner);
        s.setHostId(hostId);
        s.setModelUsed("deepseek-chat");
        s.setStatus(AgentSession.STATUS_ACTIVE);
        s.setRoundCount(1);
        s.setTranscript(transcript);
        return s;
    }

    /** user → assistant（含思考与工具调用）→ tool，覆盖审计时间线要展示的三类消息。 */
    private String transcript() {
        ArrayNode arr = mapper.createArrayNode();

        ObjectNode user = arr.addObject();
        user.put("role", "user");
        user.put("content", "磁盘满了怎么办");

        ObjectNode assistant = arr.addObject();
        assistant.put("role", "assistant");
        assistant.put("content", "我先看一下磁盘使用情况");
        assistant.put("reasoningContent", "需要先执行 df -h");
        assistant.put("toolCallsJson",
            "[{\"id\":\"call_1\",\"type\":\"function\",\"function\":"
                + "{\"name\":\"exec_command\",\"arguments\":\"{\\\"command\\\":\\\"df -h\\\"}\"}}]");

        ObjectNode tool = arr.addObject();
        tool.put("role", "tool");
        tool.put("toolCallId", "call_1");
        tool.put("content", "/dev/sda1 98% /");
        return arr.toString();
    }

    // ==================== 列表与筛选 ====================

    @Test
    void admin_listsAllSessions() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items").isArray())
            .andExpect(jsonPath("$.data.items[0].id").isNumber())
            .andExpect(jsonPath("$.data.items[0].createdBy").exists())
            .andExpect(jsonPath("$.data.items[0].nickname").exists())
            .andExpect(jsonPath("$.data.items[0].hostName").exists());
    }

    @Test
    void auditListAndReplayReportTheSelectedGroupAndActualRunState() throws Exception {
        AgentSession s=sessionRepo.findById(aliceSessionId).orElseThrow();
        s.setGroupId(703L);
        s.setHostId(null);
        s.setTaskMode("DIAGNOSE");
        s.setRoundCount(0);
        sessionRepo.saveAndFlush(s);
        for (String suffix : List.of("?operator=alice", "/" + s.getId(), "/" + s.getId() + "/paged")) {
            String prefix=suffix.startsWith("?") ? "$.data.items[0]." : "$.data.";
            mvc.perform(get("/api/admin/audit/sessions" + suffix).header("Authorization","Bearer " + adminToken))
                .andExpect(jsonPath(prefix + "groupId").value(703))
                .andExpect(jsonPath(prefix + "running").value(false))
                .andExpect(jsonPath(prefix + "status").value("ACTIVE"))
                .andExpect(jsonPath(prefix + "taskMode").value("DIAGNOSE"));
        }
    }

    @Test
    void filterByOperator_returnsOnlyThatUser() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions?operator=alice")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].createdBy").value("alice"))
            .andExpect(jsonPath("$.data.items[0].nickname").value("爱丽丝"));
    }

    @Test
    void filterByHost_returnsOnlyThatHost() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions?hostId=" + hostBId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].createdBy").value("bob"))
            .andExpect(jsonPath("$.data.items[0].hostName").value("云靶机B"));
    }

    @Test
    void filterByKeyword_matchesTitle() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions?keyword=磁盘")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].title").value("磁盘满了"));
    }

    @Test
    void filterByDateRange_todayIncludesSessions() throws Exception {
        String today = LocalDate.now(ZoneId.systemDefault()).toString();

        mvc.perform(get("/api/admin/audit/sessions?from=" + today + "&to=" + today)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    void badDateFormat_returnsBusiness400() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions?from=昨天")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    // ==================== 详情 ====================

    @Test
    void admin_getsSessionDetailWithTimeline() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.title").value("磁盘满了"))
            .andExpect(jsonPath("$.data.nickname").value("爱丽丝"))
            .andExpect(jsonPath("$.data.hostName").value("云靶机A"))
            .andExpect(jsonPath("$.data.messages.length()").value(3))
            .andExpect(jsonPath("$.data.messages[0].role").value("user"))
            .andExpect(jsonPath("$.data.messages[1].role").value("assistant"))
            .andExpect(jsonPath("$.data.messages[1].reasoningContent").exists())
            .andExpect(jsonPath("$.data.messages[1].toolCallsJson").exists())
            .andExpect(jsonPath("$.data.messages[2].role").value("tool"))
            .andExpect(jsonPath("$.data.messages[2].toolCallId").value("call_1"));
    }

    @Test
    void missingSession_returns404() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions/999999")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value(404));
    }

    // ==================== 主机下拉 ====================

    @Test
    void admin_getsHostOptions() throws Exception {
        mvc.perform(get("/api/admin/audit/hosts")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].id").isNumber())
            .andExpect(jsonPath("$.data[0].name").exists())
            .andExpect(jsonPath("$.data[0].host").exists())
            .andExpect(jsonPath("$.data[0].port").isNumber());
    }

    // ==================== 权限边界 ====================

    @Test
    void personalMode_allowsOwnAuditButNotOthers() throws Exception {
        // 个人版没有角色：任何正常账号都能查审计，但只能查自己的
        systemConfig.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        try {
            // 本人的会话看得见
            mvc.perform(get("/api/admin/audit/sessions")
                    .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
            mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId)
                    .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk());
            // 别人的会话看不到
            mvc.perform(get("/api/admin/audit/sessions/" + bobSessionId)
                    .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isForbidden());
        } finally {
            systemConfig.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, "");
        }
    }

    @Test
    void normalUser_forbiddenOnAllEndpoints() throws Exception {
        String auth = "Bearer " + aliceToken;

        mvc.perform(get("/api/admin/audit/sessions").header("Authorization", auth))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403))
            .andExpect(jsonPath("$.message").value("只有管理员可以查看审计"));

        mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId)
                .header("Authorization", auth))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(get("/api/admin/audit/hosts").header("Authorization", auth))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void withoutToken_returnsHttp401() throws Exception {
        mvc.perform(get("/api/admin/audit/sessions"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401));

        mvc.perform(get("/api/admin/audit/hosts"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401));

        mvc.perform(get("/api/admin/audit/sessions/" + aliceSessionId))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401));
    }
}
