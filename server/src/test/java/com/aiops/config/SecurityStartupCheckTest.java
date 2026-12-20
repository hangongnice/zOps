package com.aiops.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 启动安全自检的回归测试。
 *
 * <p>JWT 签名密钥与主机密码加密密钥都存在写死的默认值；默认值未替换时，
 * 任何人都能伪造管理员凭证。
 *
 * <p>测试直接调用真正的 {@link SecurityStartupCheck#inspect()}，不复制判定逻辑。
 *
 * <p>自检只告警、不阻断（本机开发允许使用默认值），因此断言告警是否出现，
 * 而不是启动是否失败。
 */
class SecurityStartupCheckTest {

    private static final String DEFAULT_JWT = "dev-secret-do-not-use-in-prod-please-rotate";
    private static final String DEFAULT_KEY =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String STRONG_JWT = "Zx9Qm2Wp7Lk4Rt8Yv3Nb6Cs1Dh5Fg0Jd";
    private static final String STRONG_KEY = "ab12cd34ef56ab78cd90ef12ab34cd56ef78ab90cd12ef34ab56cd78ef90ab12";

    private SecurityStartupCheck make(String jwtSecret, String credKey, String adminPassword) {
        return make(jwtSecret, credKey, adminPassword, List.of());
    }

    private SecurityStartupCheck make(String jwtSecret, String credKey, String adminPassword,
                                      List<com.aiops.user.SysUser> users) {
        AppProperties.Jwt jwt = new AppProperties.Jwt();
        jwt.setSecret(jwtSecret);
        AppProperties.Credential cred = new AppProperties.Credential();
        cred.setKey(credKey);
        MockEnvironment env = new MockEnvironment();
        if (adminPassword != null) {
            env.setProperty("AIOPS_ADMIN_PASSWORD", adminPassword);
        }
        com.aiops.repo.UserRepositories.UserRepo userRepo =
            org.mockito.Mockito.mock(com.aiops.repo.UserRepositories.UserRepo.class);
        org.mockito.Mockito.when(userRepo.findAll()).thenReturn(users);
        return new SecurityStartupCheck(jwt, cred, env, userRepo);
    }

    private SecurityStartupCheck allStrong() {
        return make(STRONG_JWT, STRONG_KEY, "a-strong-password");
    }

    private SecurityStartupCheck withProfile(String profile, String jwtSecret,
                                             String credKey, String adminPassword) {
        return withProfile(profile, jwtSecret, credKey, adminPassword, "127.0.0.1");
    }

    private SecurityStartupCheck withProfile(String profile, String jwtSecret,
                                             String credKey, String adminPassword,
                                             String bindAddress) {
        AppProperties.Jwt jwt = new AppProperties.Jwt();
        jwt.setSecret(jwtSecret);
        AppProperties.Credential cred = new AppProperties.Credential();
        cred.setKey(credKey);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);
        if (bindAddress != null) {
            env.setProperty("server.address", bindAddress);
        }
        if (adminPassword != null) {
            env.setProperty("AIOPS_ADMIN_PASSWORD", adminPassword);
        }
        com.aiops.repo.UserRepositories.UserRepo userRepo =
            org.mockito.Mockito.mock(com.aiops.repo.UserRepositories.UserRepo.class);
        org.mockito.Mockito.when(userRepo.findAll()).thenReturn(List.of());
        return new SecurityStartupCheck(jwt, cred, env, userRepo);
    }

    // ============ prod 下必须拒绝启动 ============

    @Test
    void prodWithDefaultSecrets_refusesToStart() {
        // prod 不接受「先起来再改」：默认密钥是公开值，服务一旦对外可用就已经晚了
        SecurityStartupCheck check =
            withProfile("prod", DEFAULT_JWT, DEFAULT_KEY, "strong-pass");

        IllegalStateException e = assertThrows(IllegalStateException.class, check::check);
        assertTrue(e.getMessage().contains("安全自检未通过"), e.getMessage());
    }

    @Test
    void prodWithStrongSecrets_startsNormally() {
        SecurityStartupCheck check =
            withProfile("prod", STRONG_JWT, STRONG_KEY, "a-strong-password");

        assertDoesNotThrow(check::check);
    }

    @Test
    void localWithDefaultSecrets_onlyWarns() {
        // 本机开发用默认值属正常，不能因此拒绝启动 —— 前提是只绑回环
        SecurityStartupCheck check =
            withProfile("local", DEFAULT_JWT, DEFAULT_KEY, "strong-pass", "127.0.0.1");

        assertDoesNotThrow(check::check);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "::", "192.0.2.11"})
    void localBoundToAllInterfaces_refusesToStart(String address) {
        // 关键回归：判定看的是「实际暴露面」，不是 profile 叫什么。
        // 就算写着 local，只要服务绑在 0.0.0.0（局域网/公网都能连），
        // 带着公开默认密钥就必须拒绝启动。
        SecurityStartupCheck check =
            withProfile("local", DEFAULT_JWT, DEFAULT_KEY, "strong-pass", address);

        IllegalStateException e = assertThrows(IllegalStateException.class, check::check);
        assertTrue(e.getMessage().contains("安全自检未通过"), e.getMessage());
    }

    @Test
    void noProfileWithDefaultSecrets_refusesToStart() {
        // 没指定 profile = 交付口径（application.yaml 默认 prod）。
        // 这种情况下绝不能"先起来再改"：服务一旦对外可用就已经晚了。
        AppProperties.Jwt jwt = new AppProperties.Jwt();
        jwt.setSecret(DEFAULT_JWT);
        AppProperties.Credential cred = new AppProperties.Credential();
        cred.setKey(DEFAULT_KEY);
        MockEnvironment env = new MockEnvironment();
        env.setProperty("AIOPS_ADMIN_PASSWORD", "strong-pass");
        com.aiops.repo.UserRepositories.UserRepo userRepo =
            org.mockito.Mockito.mock(com.aiops.repo.UserRepositories.UserRepo.class);
        org.mockito.Mockito.when(userRepo.findAll()).thenReturn(List.of());
        SecurityStartupCheck check = new SecurityStartupCheck(jwt, cred, env, userRepo);

        IllegalStateException e = assertThrows(IllegalStateException.class, check::check);
        assertTrue(e.getMessage().contains("安全自检未通过"), e.getMessage());
    }

    // ============ 该报的必须报 ============

    @Test
    void defaultJwtSecret_isReported() {
        List<String> problems = make(DEFAULT_JWT, STRONG_KEY, "strong-pass").inspect();
        assertTrue(problems.stream().anyMatch(p -> p.contains("JWT")),
            "默认 JWT 密钥必须被报出来；实际：" + problems);
    }

    @Test
    void legacyJwtDefault_isAlsoReported() {
        // AppProperties.Jwt 字段上的历史默认值 change-me，同样是可伪造的
        List<String> problems = make("change-me", STRONG_KEY, "strong-pass").inspect();
        assertTrue(problems.stream().anyMatch(p -> p.contains("JWT")),
            "配置类里的历史默认值 change-me 也必须被报出来；实际：" + problems);
    }

    @Test
    void defaultCredentialKey_isReported() {
        List<String> problems = make(STRONG_JWT, DEFAULT_KEY, "strong-pass").inspect();
        assertTrue(problems.stream().anyMatch(p -> p.contains("加密密钥")),
            "默认加密密钥必须被报出来；实际：" + problems);
    }

    @Test
    void legacyCredentialDefault_isAlsoReported() {
        List<String> problems = make(STRONG_JWT, "dev-credential-key-32-bytes-long!!", "strong-pass")
            .inspect();
        assertTrue(problems.stream().anyMatch(p -> p.contains("加密密钥")),
            "配置类里的历史默认密钥也必须被报出来；实际：" + problems);
    }

    @Test
    void shortJwtSecret_isReportedAsWeak() {
        List<String> problems = make("short", STRONG_KEY, "strong-pass").inspect();
        assertTrue(problems.stream().anyMatch(p -> p.contains("长度不足")),
            "过短的 JWT 密钥应被提示强度不足；实际：" + problems);
    }

    @Test
    void unusedLegacyAdminPasswordIsNotRequired() {
        List<String> problems = make(STRONG_JWT, STRONG_KEY, null).inspect();
        assertEquals(List.of(), problems, "不再自动创建管理员，不应要求无效的旧密码配置");
    }

    @Test
    void unusedLegacyAdminPasswordDoesNotBlockStartup() {
        List<String> problems = make(STRONG_JWT, STRONG_KEY, "admin123").inspect();
        assertEquals(List.of(), problems, "旧变量不参与账号创建，安全检查只检查实际使用的密钥");
    }

    // ============ 全强配置：一条都不该报 ============

    @Test
    void allStrong_reportsNothing() {
        assertEquals(List.of(), allStrong().inspect(),
            "全部换成强配置后不应再有任何告警");
    }

    @Test
    void strongJwt_aloneDoesNotTriggerJwtWarning() {
        List<String> problems = make(STRONG_JWT, STRONG_KEY, "strong-pass").inspect();
        assertFalse(problems.stream().anyMatch(p -> p.contains("JWT")),
            "强密钥不该报 JWT 相关告警");
    }

    // ============ 只告警不阻断 ============

    @Test
    void check_neverThrows_evenWithAllDefaults() {
        // 本机开发就该跑默认值，启动不能被自检打断
        // （前提是只绑回环 —— 见 localBoundToAllInterfaces_refusesToStart）
        withProfile("local", DEFAULT_JWT, DEFAULT_KEY, null, "127.0.0.1").check();
    }

    // ============ 保留名账号 ============

    @Test
    void accountNamedSystem_isReported() {
        // 「system」是平台内部特权身份，库里若存在同名账号，它能越过归属校验
        // 读写所有人的主机与资源对象。注册入口已拦，但历史数据/导入路径拦不住。
        List<String> problems =
            make(STRONG_JWT, STRONG_KEY, "strong-pass", List.of(user("system"))).inspect();

        assertTrue(problems.stream().anyMatch(p -> p.contains("保留名")),
            "库里存在 system 账号必须被报出来；实际：" + problems);
    }

    @Test
    void builtinAdminAccount_isNotReported() {
        // admin 是系统自带的管理员账号名，它在代码里并不是特权身份。
        // 把它当成保留名会让每次启动都误报一条不实告警。
        List<String> problems =
            make(STRONG_JWT, STRONG_KEY, "strong-pass", List.of(user("admin"), user("alice")))
                .inspect();

        assertEquals(List.of(), problems, "普通账号名与内置 admin 都不该触发保留名告警");
    }

    private static com.aiops.user.SysUser user(String username) {
        com.aiops.user.SysUser u = new com.aiops.user.SysUser();
        u.setUsername(username);
        return u;
    }
}
