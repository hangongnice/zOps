package com.aiops.punish;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import com.aiops.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PunishmentLifecycleIntegrationTest {
    @Autowired UserRepositories.UserRepo users;
    @Autowired UserRepositories.UserPunishmentRepo punishments;
    @Autowired PunishmentService service;
    @Autowired UserService userService;
    @Autowired SecurityService jwt;
    @Autowired AuthInterceptor auth;

    private SysUser create(String name, int status) {
        SysUser user = new SysUser();
        user.setUsername(name);
        user.setNickname(name);
        user.setPassword("test-password-placeholder");
        user.setStatus(status);
        return users.saveAndFlush(user);
    }

    @Test
    void manualUnbanNeverRestoresDeletedAccountOrItsOldToken() throws Exception {
        SysUser user = create("deleted_ban_probe", 1);
        String token = jwt.issue(user.getUsername(), 0);
        UserPunishment ban = service.punish(user.getId(), "BAN", 1L, "test", "admin");
        userService.delete(user.getId(), "admin");
        users.flush();

        service.revoke(ban.getId(), "admin");
        users.flush();

        assertEquals(SysUser.STATUS_RETIRED, users.findById(user.getId()).orElseThrow().getStatus());
        assertEquals(1, user.getPwdVersion());
        assertEquals(0, punishments.findById(ban.getId()).orElseThrow().getActive());
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/hosts");
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(auth.preHandle(req, response, new Object()));
        assertEquals(401, response.getStatus());
    }

    @Test
    void expiryNeverRestoresDeletedAccount() {
        SysUser user = create("expired_ban_probe", 1);
        UserPunishment ban = service.punish(user.getId(), "BAN", 1L, "test", "admin");
        ban.setExpireAt(Instant.now().minusSeconds(1));
        punishments.saveAndFlush(ban);
        userService.delete(user.getId(), "admin");
        users.flush();

        service.tick();

        assertEquals(SysUser.STATUS_RETIRED, users.findById(user.getId()).orElseThrow().getStatus());
        assertEquals(0, punishments.findById(ban.getId()).orElseThrow().getActive());
    }

    @Test
    void temporaryBanRestoresThePreviousStatusAndDoesNotChangePasswordVersion() {
        SysUser user = create("temporary_ban_probe", 1);
        UserPunishment ban = service.punish(user.getId(), "BAN", 1L, "test", "admin");
        assertEquals(0, user.getStatus());
        service.revoke(ban.getId(), "admin");
        assertEquals(1, user.getStatus());
        assertEquals(0, user.getPwdVersion(), "临时封禁解除保持原有凭证版本，删除则永久吊销");
        service.revoke(ban.getId(), "admin");
        assertEquals(1, user.getStatus(), "重复解除应保持幂等");
    }

    @Test
    void unbanDoesNotEnableAnAccountWhichWasAlreadyDisabled() {
        SysUser user = create("disabled_ban_probe", 0);
        UserPunishment ban = service.punish(user.getId(), "BAN", 1L, "test", "admin");
        service.revoke(ban.getId(), "admin");
        assertEquals(0, user.getStatus());
    }

    @Test
    void liftingLimitPreservesLaterAdministratorPermissionChanges() {
        SysUser user = create("changed_limit_probe", 1);
        UserPunishment limit = service.punish(user.getId(), "LIMIT", 1L, "test", "admin");
        user.setMaxPermissionMode("dontAsk");
        users.saveAndFlush(user);
        service.revoke(limit.getId(), "admin");
        assertEquals("dontAsk", user.getMaxPermissionMode());
    }

    @Test
    void deletedAccountsCannotReceiveNewPunishments() {
        SysUser user = create("retired_punish_probe", SysUser.STATUS_RETIRED);
        BizException error = assertThrows(BizException.class,
            () -> service.punish(user.getId(), "BAN", 1L, "test", "admin"));
        assertEquals(404, error.getCode());
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test void rejectsMissingInvalidOrConflictingDurationBeforeChangingAccount() {
        var user = create("invalid_duration", 1);
        long before = punishments.count();
        for (Long hours : new Long[]{null, -1L, 0L, Long.MAX_VALUE}) {
            var ex = assertThrows(BizException.class, () ->
                    service.punish(user.getId(), "BAN", hours, "test", "admin"));
            assertEquals(400, ex.getCode());
        }
        assertThrows(BizException.class, () ->
                service.punish(user.getId(), "BAN", 1L, true, "test", "admin"));
        assertEquals(1, user.getStatus());
        assertEquals(before, punishments.count());
    }

    @Test void fractionalHoursAndNonBooleanPermanenceAreNotCoerced() {
        var json = new tools.jackson.databind.ObjectMapper();
        var decimal = json.readValue("{\"hours\":1.5}", PunishmentController.PunishRequest.class);
        var text = json.readValue("{\"permanent\":\"true\"}", PunishmentController.PunishRequest.class);
        assertThrows(BizException.class, decimal::durationHours);
        assertThrows(BizException.class, text::forever);
        var valid = json.readValue("{\"hours\":24}", PunishmentController.PunishRequest.class);
        assertEquals(24L, valid.durationHours());
        assertFalse(valid.forever());
    }

    @Test void activeBanCannotBeOverriddenAndAuditFollowsOperator() {
        SysUser u = create("manual_ban_guard", 1);
        var p = service.punish(u.getId(), "BAN", null, true, "test", "reviewerA");
        assertNull(p.getExpireAt());
        users.flush();
        assertTrue(userService.list().stream().anyMatch(row -> row.id().equals(u.getId()) && row.activeBan()));
        var req = new UserService.UpdateUserRequest(null, null, null, 1);
        var conflict = assertThrows(BizException.class, () -> userService.update(u.getId(), req, "admin"));
        assertEquals(409, conflict.getCode());
        assertEquals(0, u.getStatus());
        assertThrows(BizException.class, () -> service.punish(u.getId(), "BAN", 1L, "test", "admin"));
        assertEquals(1, punishments.findByUserIdAndActive(u.getId(), 1).size());
        service.revoke(p.getId(), "reviewerB");
        users.flush();
        assertEquals(1, u.getStatus());
        assertTrue(punishments.findByUserIdAndActive(u.getId(), 1).isEmpty());
        assertEquals(java.util.List.of("reviewerA", "reviewerB"), jdbc.queryForList(
            "select operator from command_audit where command like ? order by id", String.class,
            "%目标账号 #" + u.getId() + " %"));
    }

    @Test void expiresAtExactHourAndRestoresCanonicalDefault() {
        var user = create("expiry_at_boundary", 1);
        var limit = service.punish(user.getId(), "LIMIT", 24L, "test", "admin");
        assertEquals(limit.getStartAt().plusSeconds(86400), limit.getExpireAt());
        // 模拟历史处罚未记录原档位，时间对齐到数据库的整秒精度。
        limit.setPrevValue(null);
        var until = Instant.now().plusSeconds(86400).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        limit.setExpireAt(until);
        punishments.saveAndFlush(limit);
        service.expireDue(until.minusSeconds(1));
        assertEquals("plan", user.getMaxPermissionMode());
        service.expireDue(until);
        users.flush();
        assertEquals("default", user.getMaxPermissionMode());
        assertEquals(0, limit.getActive());
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from command_audit where operator='system' and command like ?",
                Integer.class, "%目标账号 #" + user.getId() + " %"));
    }
}
