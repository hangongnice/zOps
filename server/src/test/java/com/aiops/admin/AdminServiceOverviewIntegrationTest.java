package com.aiops.admin;

import com.aiops.agent.AgentSession;
import com.aiops.audit.CommandAudit;
import com.aiops.host.Host;
import com.aiops.llm.UserLlmUsage;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 管理员总览统计口径的集成测试。
 *
 * <p>聚合查询（JPQL 里的 case / like / group by）只有真接数据库才能验证：
 * mock 仓储只能验证服务层的拼装，验证不了 SQL 本身是否把审批前占位记录、
 * SYSTEM 账号操作或孤儿主机算进了总数。
 */
@SpringBootTest
@ActiveProfiles("test")
class AdminServiceOverviewIntegrationTest {

    @Autowired AdminService service;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired HostRepositories.HostRepo hostRepo;
    @Autowired SessionRepositories.SessionRepo sessionRepo;
    @Autowired AuditRepositories.AuditRepo auditRepo;
    @Autowired UserRepositories.UsageRepo usageRepo;

    @BeforeEach
    void clean() {
        usageRepo.deleteAll();
        auditRepo.deleteAll();
        sessionRepo.deleteAll();
        hostRepo.deleteAll();
        userRepo.deleteAll();
    }

    @Test
    void overview_countsOnlyRealCommandsAndExistingUsersHosts() {
        userRepo.save(user("alice"));

        hostRepo.save(host("alice-host", "alice"));
        // 已删除用户的残留主机：不能把总数抬高
        hostRepo.save(host("ghost-host", "ghost"));

        AgentSession session = new AgentSession();
        session.setTitle("磁盘排查");
        session.setCreatedBy("alice");
        session.setRoundCount(3);
        sessionRepo.save(session);

        // 真正执行的命令：计入命令数
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 1, null));
        // 审批前占位：不是最终拒绝，两条都不计
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 0,
            "护栏不允许自动执行，已请求人工审批：需要确认"));
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 0,
            "危险操作，任何模式下都需确认：rm -rf /tmp/x"));
        // 模式拦截：真实拒绝，计入拒绝数
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 0,
            "模式拦截（default）：危险操作"));
        // SYSTEM 账号操作与命令执行无关，不计入命令数
        auditRepo.save(audit("SYSTEM", 1, null));

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) result.get("totals");
        assertEquals(1L, totals.get("userCount"));
        assertEquals(1L, totals.get("hostCount"), "不含 ghost 的孤儿主机");
        assertEquals(1L, totals.get("sessionCount"));
        assertEquals(3L, totals.get("roundCount"));
        assertEquals(1L, totals.get("commandCount"), "只算成功执行、来源为 AGENT/MANUAL 的命令");
        assertEquals(1L, totals.get("deniedCommandCount"), "只算模式拦截这类真实拒绝");
        assertEquals(1L, totals.get("activeToday"), "会话/命令发生在今天即算活跃");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("users");
        assertEquals(1, rows.size());
        Map<String, Object> alice = rows.get(0);
        assertEquals("alice", alice.get("username"));
        assertEquals(1L, alice.get("hostCount"));
        assertEquals(1L, alice.get("sessionCount"));
        assertEquals(3L, alice.get("roundCount"));
        assertEquals(1L, alice.get("commandCount"));
        assertEquals(1L, alice.get("deniedCount"));
    }

    @Test
    void overview_separatesOperatorRejectionAndBuildsDailyTrend() {
        userRepo.save(user("alice"));

        AgentSession session = new AgentSession();
        session.setTitle("磁盘排查");
        session.setCreatedBy("alice");
        session.setRoundCount(2);
        sessionRepo.save(session);

        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 1, null));
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 1, null));
        auditRepo.save(audit(CommandAudit.SOURCE_AGENT, 0,
            CommandAudit.REASON_OPERATOR_REJECTED_PREFIX + "用户取消"));

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) result.get("totals");
        assertEquals(2L, totals.get("commandCount"));
        assertEquals(1L, totals.get("operatorRejectedCommandCount"));
        // 操作者拒绝也计入拦截口径（拦截 = 除审批前占位外的所有未执行）
        assertEquals(1L, totals.get("deniedCommandCount"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> daily = (List<Map<String, Object>>) result.get("daily");
        assertEquals(30, daily.size());
        Map<String, Object> today = daily.get(29);
        assertEquals(LocalDate.now().toString(), today.get("date"));
        assertEquals(1L, today.get("sessions"));
        assertEquals(2L, today.get("commands"), "只算成功执行的命令");
        assertEquals(1, today.get("activeUsers"), "同一天同一用户只算一次");
    }

    @Test
    void overview_sumsPlatformFreeModelUsage() {
        userRepo.save(user("alice"));

        UserLlmUsage usage = new UserLlmUsage();
        usage.setUserId(1L);
        usage.setUsageDate(LocalDate.now());
        usage.setRequests(3);
        usage.setTokens(600L);
        usageRepo.save(usage);

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> freeUsage = (Map<String, Object>) result.get("freeUsage");
        assertEquals(3L, freeUsage.get("todayRequests"));
        assertEquals(600L, freeUsage.get("todayTokens"));
        assertEquals(1L, freeUsage.get("todayUsers"));
        assertEquals(3L, freeUsage.get("totalRequests"));
        assertEquals(600L, freeUsage.get("totalTokens"));
    }

    @Test
    void overview_buildsQualityBlockedAndRecentActivity() {
        userRepo.save(user("alice"));
        Host web = host("web-01", "alice");
        hostRepo.save(web);

        CommandAudit ok = audit(CommandAudit.SOURCE_AGENT, 1, null);
        ok.setHostId(web.getId());
        ok.setCommand("df -h");
        ok.setExitCode(0);
        ok.setDurationMs(100);
        auditRepo.save(ok);

        CommandAudit failed = audit(CommandAudit.SOURCE_AGENT, 1, null);
        failed.setCommand("systemctl restart nginx");
        failed.setExitCode(1);
        failed.setDurationMs(300);
        auditRepo.save(failed);

        CommandAudit blocked = audit(CommandAudit.SOURCE_AGENT, 0, "模式拦截（default）：危险操作");
        blocked.setCommand("rm -rf /tmp/x");
        auditRepo.save(blocked);

        CommandAudit placeholder = audit(CommandAudit.SOURCE_AGENT, 0,
            "护栏不允许自动执行，已请求人工审批：需要确认");
        placeholder.setCommand("rm -rf /tmp/y");
        auditRepo.save(placeholder);

        UserLlmUsage usage = new UserLlmUsage();
        usage.setUserId(1L);
        usage.setUsageDate(LocalDate.now());
        usage.setTokens(800L);
        usageRepo.save(usage);

        Map<String, Object> result = service.overview();

        @SuppressWarnings("unchecked")
        Map<String, Object> quality = (Map<String, Object>) result.get("commandQuality");
        @SuppressWarnings("unchecked")
        Map<String, Object> today = (Map<String, Object>) quality.get("today");
        assertEquals(2L, today.get("executed"), "只算实际执行且有退出码的命令");
        assertEquals(1L, today.get("succeeded"));
        assertEquals(50.0, today.get("successRate"));
        assertEquals(200L, today.get("avgDurationMs"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> failedTop =
            (List<Map<String, Object>>) quality.get("failedTop");
        assertEquals(1, failedTop.size());
        assertEquals("systemctl restart nginx", failedTop.get(0).get("command"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blockedTop =
            (List<Map<String, Object>>) result.get("blockedTop");
        assertEquals(1, blockedTop.size(), "审批前占位不计入被拦截排行");
        assertEquals("rm -rf /tmp/x", blockedTop.get(0).get("command"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recent =
            (List<Map<String, Object>>) result.get("recentActivity");
        assertEquals(4, recent.size());
        assertEquals(1, recent.stream()
            .filter(r -> "web-01".equals(r.get("hostName")))
            .count(), "只有设置了 hostId 的那条记录能解析出主机名");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> daily = (List<Map<String, Object>>) result.get("daily");
        Map<String, Object> todayRow = daily.get(29);
        assertEquals(800L, todayRow.get("tokens"), "每日 Token 从用量表聚合");
    }

    private static SysUser user(String name) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setPassword("not-a-real-hash");
        u.setNickname(name);
        u.setStatus(1);
        return u;
    }

    private static Host host(String name, String createdBy) {
        Host h = new Host();
        h.setName(name);
        h.setHost("10.0.0.1");
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("encrypted");
        h.setCreatedBy(createdBy);
        return h;
    }

    private static CommandAudit audit(String source, int allowed, String rejectReason) {
        CommandAudit a = new CommandAudit();
        a.setOperator("alice");
        a.setCommand("df -h");
        a.setSource(source);
        a.setAllowed(allowed);
        a.setRejectReason(rejectReason);
        return a;
    }
}
