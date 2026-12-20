package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.audit.CommandAudit;
import com.aiops.database.DbInstance;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.DbRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The unique username remains reserved after deletion and after an account rename. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserLifecycleIntegrationTest {

    @Autowired UserRepositories.UserRepo users;
    @Autowired AuditRepositories.AuditRepo audits;
    @Autowired DbRepositories.DbInstanceRepo dbInstances;
    @Autowired com.aiops.repo.AlertRepositories.AlertRuleRepo rules;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    @Autowired UserService service;
    @Autowired SecurityService jwt;
    @Autowired AuthInterceptor auth;

    private SysUser create(String name) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setNickname(name);
        u.setPassword("not-a-real-password-hash");
        return users.saveAndFlush(u);
    }

    private void legacyAudit(String command) {
        CommandAudit a = new CommandAudit();
        a.setOperator("admin");
        a.setCommand(command);
        a.setSource(CommandAudit.SOURCE_SYSTEM);
        a.setAllowed(1);
        audits.saveAndFlush(a);
    }

    @Test
    void deletionReservesNameAndRevokesToken() throws Exception {
        SysUser original = create("retirement_probe");
        String oldToken = jwt.issue(original.getUsername(), 0);

        service.delete(original.getId(), "admin");
        users.flush();

        assertEquals(SysUser.STATUS_RETIRED,
            users.findByUsername("retirement_probe").orElseThrow().getStatus());
        assertThrows(BizException.class, () -> service.create(
            new UserService.CreateUserRequest("retirement_probe", "new person", "Password-2026", "USER"),
            "admin"));
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/hosts");
        req.addHeader("Authorization", "Bearer " + oldToken);
        MockHttpServletResponse res = new MockHttpServletResponse();
        auth.preHandle(req, res, new Object());
        assertEquals(401, res.getStatus());
    }

    @Test
    void renameReservesFormerUsernameInSameTransaction() {
        SysUser original = create("rename_probe_old");
        String oldToken = jwt.issue(original.getUsername(), 0);

        service.update(original.getId(),
            new UserService.UpdateUserRequest("rename_probe_new", null, null, null), "admin");
        users.flush();

        assertEquals(SysUser.STATUS_RETIRED,
            users.findByUsername("rename_probe_old").orElseThrow().getStatus());
        assertEquals(original.getId(),
            users.findByUsername("rename_probe_new").orElseThrow().getId());
        assertThrows(BizException.class, () -> service.create(
            new UserService.CreateUserRequest("rename_probe_old", "new person", "Password-2026", "USER"),
            "admin"));
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/hosts");
        req.addHeader("Authorization", "Bearer " + oldToken);
        MockHttpServletResponse res = new MockHttpServletResponse();
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> auth.preHandle(req, res, new Object()));
        assertEquals(401, res.getStatus());
    }

    @Test
    void historicalPhysicalDeletionStillReservesName() {
        legacyAudit("[账号操作] 删除账号 legacy_deleted_probe");
        assertThrows(BizException.class, () -> service.create(
            new UserService.CreateUserRequest("legacy_deleted_probe", "new person", "Password-2026", "USER"),
            "admin"));
    }

    @Test
    void historicalRenameStillReservesOldName() {
        legacyAudit("[账号操作] 修改账号 current_probe：账号名 legacy_renamed_probe→current_probe");
        assertThrows(BizException.class, () -> service.create(
            new UserService.CreateUserRequest("legacy_renamed_probe", "new person", "Password-2026", "USER"),
            "admin"));
    }

    @Test
    void renameMigratesDbInstanceOwnershipInSameTransaction() {
        SysUser original = create("rename_db_old");
        DbInstance instance = new DbInstance();
        instance.setName("rename-db");
        instance.setHostId(1L);
        instance.setEngine(DbInstance.ENGINE_MYSQL);
        instance.setPort(3306);
        instance.setDbUser("reader");
        instance.setPasswordEnc("test-enc");
        instance.setCreatedBy("rename_db_old");
        Long instanceId = dbInstances.saveAndFlush(instance).getId();

        service.update(original.getId(),
            new UserService.UpdateUserRequest("rename_db_new", null, null, null), "admin");
        dbInstances.flush();

        assertTrue(dbInstances.findByCreatedByOrderByIdDesc("rename_db_new").stream()
            .anyMatch(d -> instanceId.equals(d.getId())), "改名后数据库登记仍应归同一账号");
        assertTrue(dbInstances.findByCreatedByOrderByIdDesc("rename_db_old").isEmpty());
    }
    @Test
    void renameMigratesPersonalRuleOwnership() {
        SysUser original = create("rule_rename_old");
        var rule = new com.aiops.alert.AlertRule();
        rule.setName("CPU"); rule.setMetric("cpu"); rule.setThreshold(80.0);
        rule.setScope("owned"); rule.setCreatedBy("rule_rename_old");
        Long id = rules.saveAndFlush(rule).getId();
        service.update(original.getId(), new UserService.UpdateUserRequest("rule_rename_new", null, null, null), "admin");
        // 批量更新后清掉测试事务的一级缓存，核对实际落库值。
        entityManager.flush();
        entityManager.clear();
        assertEquals("rule_rename_new", rules.findById(id).orElseThrow().getCreatedBy());
    }

}
