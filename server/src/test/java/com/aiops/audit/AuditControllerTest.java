package com.aiops.audit;

import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.UserRepositories;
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
 * 审计 REST 接口测试。
 *
 * <p>重点是两件事：① 路由优先级（{@code /stats} 不能被 {@code /{id}} 抢走）；
 * ② 作用域经 HTTP 层依然成立（不只在 service 层成立）。
 *
 * <p>业务错误一律 HTTP 200 + 业务 code（见 GlobalExceptionHandler），
 * 所以断言用 {@code status().isOk()} 配 {@code jsonPath("$.code")}。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuditControllerTest {

    @Autowired MockMvc mvc;
    @Autowired AuditRepositories.AuditRepo auditRepo;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired SecurityService jwt;

    private String aliceToken;
    private String adminToken;

    @BeforeEach
    void setup() {
        auditRepo.deleteAll();
        userRepo.deleteAll();

        userRepo.save(user("alice", "USER"));
        userRepo.save(user("root", "ADMIN"));

        aliceToken = jwt.issue("alice");
        adminToken = jwt.issue("root");

        seed("alice", "df -h", CommandAudit.SOURCE_MANUAL, true, null);
        seed("bob", "rm -rf /tmp/x", CommandAudit.SOURCE_AGENT, false, "危险命令");
    }

    private SysUser user(String name, String role) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setPassword("not-a-real-hash");
        u.setNickname(name);
        u.setStatus(1);
        u.setRole(role);
        return u;
    }

    private void seed(String operator, String command, String source,
                      boolean allowed, String rejectReason) {
        CommandAudit a = new CommandAudit();
        a.setHostId(1L);
        a.setOperator(operator);
        a.setCommand(command);
        a.setSource(source);
        a.setAllowed(allowed ? 1 : 0);
        a.setRejectReason(rejectReason);
        a.setDurationMs(5);
        auditRepo.save(a);
    }

    /** 列表：普通用户看不到别人的记录，即便显式传了 operator */
    @Test
    void list_normalUser_cannotSeeOthers() throws Exception {
        mvc.perform(get("/api/audits?operator=bob").header("Authorization", "Bearer " + aliceToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].operator").value("alice"));
    }

    /** 列表：管理员能看全部 */
    @Test
    void list_admin_seesEverything() throws Exception {
        mvc.perform(get("/api/audits").header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2));
    }

    /**
     * 路由优先级：{@code /stats} 是字面量路径，不能被 {@code /{id}} 抢走。
     * 若被抢走，{@code {id}} 转 Long 会失败 → 500。
     */
    @Test
    void stats_routeWinsOverIdRoute() throws Exception {
        mvc.perform(get("/api/audits/stats").header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.blocked").value(1))
            .andExpect(jsonPath("$.data.agent").value(1))
            .andExpect(jsonPath("$.data.manual").value(1));
    }

    /** 详情：别人的记录返回 403 业务码 */
    private Long firstAuditIdOf(String operator) {
        java.util.List<CommandAudit> all = auditRepo.findAll();
        for (int i = 0; i < all.size(); i++) {
            if (operator.equals(all.get(i).getOperator())) {
                return all.get(i).getId();
            }
        }
        throw new IllegalStateException("找不到操作者 " + operator + " 的审计记录");
    }

    @Test
    void detail_othersRecord_is403() throws Exception {
        Long bobId = firstAuditIdOf("bob");

        mvc.perform(get("/api/audits/" + bobId).header("Authorization", "Bearer " + aliceToken))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    /** 详情：本人的记录能拿到，且带 stdout/stderr 两个字段 */
    @Test
    void detail_ownRecord_ok() throws Exception {
        Long aliceId = firstAuditIdOf("alice");

        mvc.perform(get("/api/audits/" + aliceId).header("Authorization", "Bearer " + aliceToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.command").value("df -h"))
            .andExpect(jsonPath("$.data.stdout").exists())
            .andExpect(jsonPath("$.data.stderr").exists());
    }

    /** 时间参数格式不对 → 400 业务码，而不是 500 */
    @Test
    void badTimeFormat_is400() throws Exception {
        mvc.perform(get("/api/audits?from=昨天").header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }
}