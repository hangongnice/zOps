package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class AuthServiceTest {

    @Autowired AuthService authService;
    @Autowired UserRepositories.UserRepo repo;

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    private SysUser saveUser(String username, String rawPassword, int status, String nickname) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setPassword(new BCryptPasswordEncoder().encode(rawPassword));
        u.setStatus(status);
        u.setNickname(nickname);
        return repo.save(u);
    }

    @Test
    void login_correctCredentials_returnsTokenAndUserInfo() {
        saveUser("alice", "secret123", 1, "爱丽丝");

        AuthService.LoginResult r = authService.login(new AuthService.LoginRequest("alice", "secret123"));

        assertNotNull(r.getToken());
        assertTrue(r.getToken().split("\\.").length == 3);
        assertEquals("alice", r.getUsername());
        assertEquals("爱丽丝", r.getNickname());
    }

    @Test
    void login_nullNickname_fallsBackToUsername() {
        saveUser("bob", "secret123", 1, null);

        AuthService.LoginResult r = authService.login(new AuthService.LoginRequest("bob", "secret123"));

        assertEquals("bob", r.getNickname());
    }

    @Test
    void login_success_updatesLastLoginAt() {
        saveUser("alice", "secret123", 1, null);
        assertNull(repo.findByUsername("alice").orElseThrow().getLastLoginAt());

        authService.login(new AuthService.LoginRequest("alice", "secret123"));

        assertNotNull(repo.findByUsername("alice").orElseThrow().getLastLoginAt());
    }

    /**
     * 记录登录时间只能动 last_login_at 这一列，不能把整个实体写回去。
     *
     * <p>登录流程取到的是**游离态**实体，用 save() 会把它的全部字段一起 merge 回库；
     * 管理员若在这期间刚重置过密码（或改过角色 / 停用过账号），登录就会把旧值写回去，
     * 那次重置等于白做。
     *
     * <p>并发竞态本身没法在测试里稳定复现，所以这里钉住的是**机制**：这条写入路径
     * 不许碰除 last_login_at 以外的任何列。
     */
    @Test
    void touchLastLogin_onlyTouchesLastLoginColumn() {
        SysUser created = saveUser("alice", "oldPassword", 1, "爱丽丝");
        String oldHash = created.getPassword();

        // 模拟管理员在这期间重置了密码
        SysUser reset = repo.findByUsername("alice").orElseThrow();
        reset.setPassword(new BCryptPasswordEncoder().encode("brandNewPassword"));
        repo.saveAndFlush(reset);

        // 登录流程随后记录最后登录时间
        repo.touchLastLogin(created.getId(), Instant.now());

        SysUser after = repo.findByUsername("alice").orElseThrow();
        assertNotNull(after.getLastLoginAt(), "最后登录时间应当被写入");
        assertNotEquals(oldHash, after.getPassword(), "旧密码哈希被写回，管理员的改密被撤销了");
        assertTrue(new BCryptPasswordEncoder().matches("brandNewPassword", after.getPassword()),
            "改密后的新密码必须仍然有效");
    }

    @Test
    void login_wrongPassword_throws401() {
        saveUser("alice", "secret123", 1, null);

        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("alice", "wrong-password")));

        assertEquals(401, e.getCode());
        assertEquals("用户名或密码错误", e.getMessage());
    }

    @Test
    void login_unknownUser_throws401() {
        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("nobody", "secret123")));

        assertEquals(401, e.getCode());
    }

    @Test
    void login_disabledUser_looksIdenticalToWrongPassword() {
        // 账号存在但被禁用，必须与「账号不存在 / 密码错误」返回完全一样的码与文案。
        // 否则攻击者能用「403 账号已禁用」探测出哪些账号真实存在 —— 账号枚举。
        saveUser("alice", "secret123", 0, null);

        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("alice", "secret123")));

        assertEquals(401, e.getCode());
        assertEquals("用户名或密码错误", e.getMessage());
    }

    @Test
    void login_disabledUser_wrongPassword_stillLooksTheSame() {
        // 禁用状态优先于密码校验：禁用账号不该泄露"密码对不对"的信息
        saveUser("alice", "secret123", 0, null);

        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("alice", "totally-wrong")));

        assertEquals(401, e.getCode());
        assertEquals("用户名或密码错误", e.getMessage());
    }

    @Test
    void resetPassword_doesNotRevealWhetherAccountExistsOrHasEmail() {
        saveUser("alice", "secret123", 1, null);

        BizException unbound = assertThrows(BizException.class,
            () -> authService.resetPassword("alice", "000000", "newpass123", null));
        BizException unknown = assertThrows(BizException.class,
            () -> authService.resetPassword("nobody", "000000", "newpass123", null));

        assertEquals(unknown.getMessage(), unbound.getMessage(),
            "账号不存在与未绑定邮箱必须返回同一条文案，否则公开接口会变成账号枚举器");
    }

    @Test
    void login_passwordIsStoredAsBcryptHash_notPlainText() {
        SysUser saved = saveUser("alice", "secret123", 1, null);

        assertNotEquals("secret123", saved.getPassword());
        assertTrue(saved.getPassword().startsWith("$2"));
        assertTrue(new BCryptPasswordEncoder().matches("secret123", saved.getPassword()));
    }

    // ============ 登录防爆破（与 LoginRateLimiterTest 互补）============

    @Test
    void login_afterFiveFails_lockedEvenWithCorrectPassword() {
        saveUser("carl", "secret123", 1, null);

        for (int i = 0; i < 5; i++) {
            assertThrows(BizException.class,
                () -> authService.login(new AuthService.LoginRequest("carl", "wrong-pw")));
        }

        // 第 6 次即使密码正确也拒，文案统一、不泄露锁定细节
        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("carl", "secret123")));
        assertEquals(429, e.getCode());
        assertEquals("失败次数过多，请稍后再试", e.getMessage());
    }

    @Test
    void login_success_resetsFailureCount() {
        saveUser("dave", "secret123", 1, null);

        for (int i = 0; i < 4; i++) {
            assertThrows(BizException.class,
                () -> authService.login(new AuthService.LoginRequest("dave", "wrong-pw")));
        }
        authService.login(new AuthService.LoginRequest("dave", "secret123"));

        // 成功清零：再错 4 次也不应触发锁定（不到 5 次）
        for (int i = 0; i < 4; i++) {
            assertThrows(BizException.class,
                () -> authService.login(new AuthService.LoginRequest("dave", "wrong-pw")));
        }
        assertNotNull(authService.login(new AuthService.LoginRequest("dave", "secret123")).getToken());
    }

    @Test
    void login_lockout_isPerUser() {
        saveUser("erin", "secret123", 1, null);
        saveUser("frank", "secret123", 1, null);

        for (int i = 0; i < 5; i++) {
            assertThrows(BizException.class,
                () -> authService.login(new AuthService.LoginRequest("erin", "wrong-pw")));
        }

        // erin 已锁定，frank 完全不受影响
        BizException e = assertThrows(BizException.class,
            () -> authService.login(new AuthService.LoginRequest("erin", "secret123")));
        assertEquals(429, e.getCode());
        assertNotNull(authService.login(new AuthService.LoginRequest("frank", "secret123")).getToken());
    }
}
