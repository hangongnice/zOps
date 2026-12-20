package com.aiops.config;

import com.aiops.auth.AuthService;
import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 账号与版本契约：没有「所有者」，个人版人人都是普通用户。
 *
 * <p>真 H2 事务，不触碰真实主机或模型。
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:owner_contract;MODE=MySQL;DB_CLOSE_DELAY=-1", "AIOPS_INITIAL_SETUP_TOKEN=fixture-setup-token-0123456789abcdef"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PlatformAccountServiceTest {
    @Autowired PlatformAccountService accounts;
    @Autowired SystemConfigService config;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.SysConfigRepo settings;
    @Autowired AuthService auth;
    @Autowired AuthInterceptor interceptor;
    @Autowired SecurityService security;
    @Autowired ExecutionActivity activity;
    @Autowired IdentityPolicy identity;
    @Autowired UserService userService;
    @Autowired com.aiops.team.TeamService teams;
    @Autowired com.aiops.deploy.DeployGrantService grants;
    @Autowired com.aiops.repo.HostRepositories.HostRepo hostRepo;
    private static final String PASSWORD = "Owner-test-2026.";
    private static final String SETUP_TOKEN = "fixture-setup-token-0123456789abcdef";

    @BeforeEach void clean() {
        users.deleteAll();
        config.set(PlatformAccountService.OWNER_KEY, "");
        config.set(PlatformAccountService.INITIAL_SETUP_COMPLETED, "false");
        settings.deleteById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY);
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "");
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");
        accounts.migrateLegacyOwner();
    }

    private SysUser prepared(String name, String role) {
        SysUser u = new SysUser();
        u.setUsername(name); u.setNickname(name); u.setRole(role); u.setStatus(1);
        u.setPassword(new BCryptPasswordEncoder().encode(PASSWORD));
        return u;
    }

    private SysUser firstAccount() {
        return accounts.createInitialAccount(prepared("first_user", SysUser.ROLE_USER), "personal", SETUP_TOKEN);
    }

    @Test void 初始化必须明确选择版本并填写邮箱() {
        var request = new AuthService.RegisterRequest("setup_user", PASSWORD, "初始账号");
        assertThrows(BizException.class, () -> auth.register(request, "setup-missing-mode"));
        request.setDeploymentMode("personal");
        request.setSetupToken(SETUP_TOKEN);
        assertThrows(BizException.class, () -> auth.register(request, "setup-missing-email"));
        request.setEmail("invalid-address");
        assertThrows(BizException.class, () -> auth.register(request, "setup-invalid-email"));
        assertEquals(0, users.count());
    }

    @Test void 初始化团队版创建平台管理员并开放验证注册() {
        var request = new AuthService.RegisterRequest("setup_admin", PASSWORD, "初始管理员");
        request.setDeploymentMode("enterprise"); request.setEmail("team-admin@example.test"); request.setSetupToken(SETUP_TOKEN);
        var result = auth.register(request, "setup-team");
        assertTrue(result.isAdmin());
        assertEquals("enterprise", config.deploymentMode());
        assertTrue(accounts.registrationAllowed());
        assertTrue(config.registrationEmailVerify());
        assertEquals(SysUser.ROLE_ADMIN, users.findByUsername("setup_admin").orElseThrow().getRole());
        assertFalse(settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).isPresent());
    }

    @Test void 首个账号选择个人版后是普通用户并保存邮箱() {
        assertTrue(accounts.registrationAllowed());
        var request = new AuthService.RegisterRequest();
        request.setUsername("new_user"); request.setPassword(PASSWORD);
        request.setDeploymentMode("personal"); request.setEmail("first@example.test"); request.setSetupToken(SETUP_TOKEN);
        var result = auth.register(request, "127.0.0.1");

        SysUser saved = users.findByUsername("new_user").orElseThrow();
        assertEquals(SysUser.ROLE_USER, saved.getRole(), "首个账号必须是普通用户，不是所有者");
        assertFalse(result.isOwner());
        assertTrue(config.personalMode());
        assertEquals("first@example.test", saved.getEmail());
        assertEquals(saved.getId().toString(), settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).orElseThrow().getValue());
        assertEquals("", config.get(PlatformAccountService.OWNER_KEY), "不再有独占绑定");
        // 个人版里登录返回的 admin 必须为 false
        assertFalse(auth.login(new AuthService.LoginRequest("new_user", PASSWORD)).isAdmin());
    }

    @Test void 个人版任何正常账号都能登录且不被旧Owner门禁挡住() {
        firstAccount();
        users.save(prepared("second_user", SysUser.ROLE_USER));
        users.save(prepared("legacy_admin", SysUser.ROLE_ADMIN));
        assertTrue(config.personalMode());

        assertEquals("second_user",
            auth.login(new AuthService.LoginRequest("second_user", PASSWORD)).getUsername());
        // 遗留 ADMIN 在个人版也按普通用户：能登录，但返回的 admin=false
        assertFalse(auth.login(new AuthService.LoginRequest("legacy_admin", PASSWORD)).isAdmin());
    }

    @Test void 并发初始化只有一个账号成功其余409() throws Exception {
        SysUser first = prepared("first_candidate", SysUser.ROLE_USER);
        SysUser second = prepared("second_candidate", SysUser.ROLE_USER);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> attempts = pool.invokeAll(List.of(
                () -> claim(first, barrier), () -> claim(second, barrier)));
            int accepted = 0;
            for (var attempt : attempts) if (attempt.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted, "初始化锁仍然保证只有一个账号能初始化");
        }
        assertEquals(1, users.count());
    }

    private boolean claim(SysUser user, CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try { accounts.createInitialAccount(user, "personal", SETUP_TOKEN); return true; }
        catch (BizException expected) { assertEquals(409, expected.getCode()); return false; }
    }

    @Test void 无配置或错误凭据不能初始化() {
        org.springframework.test.util.ReflectionTestUtils.setField(accounts, "initialSetupToken", "");
        try {
            assertEquals(503, assertThrows(BizException.class, () -> accounts.createInitialAccount(prepared("candidate", "USER"), "personal", SETUP_TOKEN)).getCode());
            assertEquals(0, users.count());
        } finally { org.springframework.test.util.ReflectionTestUtils.setField(accounts, "initialSetupToken", SETUP_TOKEN); }
        assertEquals(403, assertThrows(BizException.class, () -> accounts.createInitialAccount(prepared("candidate", "USER"), "personal", "wrong")).getCode());
        assertFalse("true".equals(config.get(PlatformAccountService.INITIAL_SETUP_COMPLETED)));
    }

    @Test void 创建失败不消费凭据且可以重试() {
        SysUser invalid = prepared("candidate", "USER"); invalid.setUsername(null);
        assertThrows(RuntimeException.class, () -> accounts.createInitialAccount(invalid, "personal", SETUP_TOKEN));
        assertEquals(0, users.count());
        assertFalse("true".equals(config.get(PlatformAccountService.INITIAL_SETUP_COMPLETED)));
        assertFalse(settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).isPresent());
        firstAccount();
        assertEquals(1, users.count());
    }

    @Test void 已初始化后清空账号也不能复用凭据() {
        SysUser first = firstAccount();
        first.setStatus(0); users.saveAndFlush(first);
        accounts.migrateLegacyOwner();
        assertEquals(first.getId().toString(), settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).orElseThrow().getValue());
        users.deleteAll();
        accounts.migrateLegacyOwner();
        assertEquals(first.getId().toString(), settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).orElseThrow().getValue());
        assertFalse(accounts.initialSetupRequired());
        assertEquals(409, assertThrows(BizException.class, () -> accounts.createInitialAccount(prepared("replacement", "USER"), "personal", SETUP_TOKEN)).getCode());
    }

    @Test void 既有账号启动时补完成标记且保留登录() {
        users.save(prepared("legacy_user", SysUser.ROLE_USER));
        settings.deleteById(PlatformAccountService.INITIAL_SETUP_COMPLETED);
        accounts.migrateLegacyOwner();
        assertEquals("true", config.get(PlatformAccountService.INITIAL_SETUP_COMPLETED));
        assertEquals("legacy_user", auth.login(new AuthService.LoginRequest("legacy_user", PASSWORD)).getUsername());
        users.deleteAll();
        assertFalse(accounts.initialSetupRequired());
    }

    @Test void 旧OWNER启动迁移成ADMIN且不删任何账号() {
        users.save(prepared("legacy_owner", SysUser.ROLE_OWNER));
        users.save(prepared("legacy_user", SysUser.ROLE_USER));
        config.set(PlatformAccountService.OWNER_KEY, "42");

        accounts.migrateLegacyOwner();
        accounts.migrateLegacyOwner(); // 幂等

        assertEquals(SysUser.ROLE_ADMIN, users.findByUsername("legacy_owner").orElseThrow().getRole());
        assertEquals(SysUser.ROLE_USER, users.findByUsername("legacy_user").orElseThrow().getRole());
        assertEquals(2, users.count(), "迁移不删除账号");
        assertEquals("", config.get(PlatformAccountService.OWNER_KEY));
    }

    @Test void 旧库没有Owner记录也能启动并完成首次选版() {
        users.save(prepared("plain_user", SysUser.ROLE_USER));
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "");
        // 旧库残留下不该有人能用的绑定值
        config.set(PlatformAccountService.OWNER_KEY, "");
        accounts.migrateLegacyOwner();

        SysUser user = users.findByUsername("plain_user").orElseThrow();
        // 未设置模式时普通账号也能完成首次选版，不会被 403 锁死
        assertEquals("enterprise", accounts.changeMode(user, "enterprise"));
        // 首次进入团队版后，执行切换的账号成为平台管理员
        assertEquals(SysUser.ROLE_ADMIN, users.findByUsername("plain_user").orElseThrow().getRole());
    }

    @Test void 团队版已有管理员时不给普通账号提权() {
        accounts.createInitialAccount(prepared("first_user", SysUser.ROLE_USER), "enterprise", SETUP_TOKEN);
        users.save(prepared("real_admin", SysUser.ROLE_ADMIN));
        SysUser plain = users.save(prepared("plain_member", SysUser.ROLE_USER));

        assertThrows(BizException.class, () -> accounts.changeMode(plain, "personal"),
            "团队版只有平台管理员能切换模式");
        assertEquals(SysUser.ROLE_USER, users.findByUsername("plain_member").orElseThrow().getRole());
    }

    @Test void 已选个人版不能在原库切到团队版() {
        SysUser first = firstAccount();
        SysUser other = users.save(prepared("other_user", SysUser.ROLE_USER));

        assertEquals(409, assertThrows(BizException.class, () -> accounts.changeMode(first, "enterprise")).getCode());
        assertEquals("personal", config.deploymentMode());
        assertEquals(2, users.count());
        assertEquals(SysUser.ROLE_USER, users.findById(first.getId()).orElseThrow().getRole());
        assertEquals(other.getUsername(), auth.login(new AuthService.LoginRequest(other.getUsername(), PASSWORD)).getUsername());
    }

    @Test void 个人版里遗留ADMIN与普通账号是同一有效身份() {
        SysUser manager = firstAccount();
        SysUser legacyAdmin = users.save(prepared("legacy_admin", SysUser.ROLE_ADMIN));
        SysUser plain = users.save(prepared("plain_user", SysUser.ROLE_USER));
        assertTrue(config.personalMode());

        assertFalse(identity.isPlatformAdmin(legacyAdmin));
        assertFalse(identity.isPlatformAdmin(plain));
        assertEquals(SysUser.ROLE_USER, identity.effectiveRole(legacyAdmin));
        assertTrue(identity.canManagePanelSettings(manager));
        assertFalse(identity.canManagePanelSettings(legacyAdmin));
        assertFalse(identity.canManagePanelSettings(plain));
        // 平台治理/账号管理这类分区个人版一律拒绝，不管是 ADMIN 还是 USER
        assertFalse(identity.canGovernPlatform(legacyAdmin));
        assertFalse(identity.canGovernPlatform(plain));
    }

    @Test void 个人版遗留ADMIN与普通账号在他人资产上同样被拒() {
        firstAccount();
        SysUser legacyAdmin = users.save(prepared("legacy_admin", SysUser.ROLE_ADMIN));
        SysUser plain = users.save(prepared("plain_user", SysUser.ROLE_USER));
        assertTrue(config.personalMode());

        // 别人的主机（挂在一个团队下）：个人版忽略团队关系，只认创建人
        com.aiops.host.Host othersHost = new com.aiops.host.Host();
        othersHost.setName("别人的主机");
        othersHost.setHost("10.9.9.9");
        othersHost.setUsername("qa");
        othersHost.setPasswordEnc("synthetic");
        othersHost.setCreatedBy("someone_else");
        othersHost.setTeamId(777L);
        othersHost = hostRepo.save(othersHost);

        // 两个账号都不可写这台主机，报错也一致 —— 遗留 ADMIN 不是特权
        assertFalse(grants.canWriteHost(legacyAdmin, othersHost.getId()));
        assertFalse(grants.canWriteHost(plain, othersHost.getId()));
        hostRepo.deleteById(othersHost.getId());
    }

    @Test void 停用的平台管理员不再被当作管理员() {
        SysUser first = accounts.createInitialAccount(prepared("first_user", SysUser.ROLE_USER), "enterprise", SETUP_TOKEN);
        first.setStatus(0);
        users.save(first);
        SysUser other = users.save(prepared("other_admin", SysUser.ROLE_ADMIN));

        assertFalse(identity.isPlatformAdmin(first), "停用账号不算管理员");
        assertTrue(identity.isPlatformAdmin(other));
    }

    @Test void 团队管理员不得绕过主机归属() {
        SysUser admin = accounts.createInitialAccount(prepared("ops_admin", SysUser.ROLE_USER), "enterprise", SETUP_TOKEN);

        // 没有该主机的归属/团队授权时，平台管理员也不是通行证
        assertFalse(grants.canWriteHost(admin, 999_999L));
    }

    @Test void 初始化账号名可以是管理员字样() {
        var request = new AuthService.RegisterRequest("admin", PASSWORD, "管理员");
        request.setDeploymentMode("personal"); request.setEmail("admin@example.test"); request.setSetupToken(SETUP_TOKEN);
        var result = auth.register(request, "127.0.0.2");
        assertFalse(result.isOwner(), "首个账号仍然是普通用户");
        assertEquals(SysUser.ROLE_USER, users.findByUsername("admin").orElseThrow().getRole());
    }

    @Test void 模式切换与新任务互斥且异常后可以继续操作() {
        assertThrows(IllegalStateException.class, () -> activity.changeWhenIdle(() -> {
            assertThrows(BizException.class, activity::begin);
            throw new IllegalStateException("模拟保存失败");
        }));
        try (var ignored = activity.begin()) {
            assertThrows(BizException.class, () -> activity.changeWhenIdle(() -> "不应执行"));
        }
        assertEquals("正常", activity.changeWhenIdle(() -> "正常"));
    }

    @Test void 团队管理员不再自动拥有其他团队的管理权() {
        SysUser platformAdmin = users.save(prepared("platform_admin", SysUser.ROLE_ADMIN));
        accounts.changeMode(platformAdmin, "enterprise");
        SysUser first = users.save(prepared("first_leader", SysUser.ROLE_USER));
        SysUser second = users.save(prepared("second_leader", SysUser.ROLE_USER));
        var b = teams.createTeam("second_team", "", second);

        // 平台管理员不是「所有团队的组长」：团队角色只认成员关系
        assertFalse(teams.isTeamAdmin(b.getId(), platformAdmin.getId()));
        assertTrue(teams.isTeamAdmin(b.getId(), second.getId()));
        assertFalse(teams.isTeamAdmin(b.getId(), first.getId()));
    }
}
