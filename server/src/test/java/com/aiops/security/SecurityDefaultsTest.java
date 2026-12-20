package com.aiops.security;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.config.AppProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 公开默认密钥必须在构造时就拒绝 —— 不看 profile、不看绑定地址。
 *
 * <p>真 bug 回归：默认密钥曾经只由 {@code SecurityStartupCheck} 在 prod 下告警，
 * 而交付 jar 的默认 profile 是 local，于是「默认密钥 + 默认 profile」的组合
 * 能正常对外服务，任何人拿到 jar 就能签出管理员令牌。
 */
class SecurityDefaultsTest {

    private static final String PUBLIC_JWT =
        "dev-secret-do-not-use-in-prod-please-rotate";
    private static final String PUBLIC_CRED =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String STRONG_JWT = "Zx9Qm2Wp7Lk4Rt8Yv3Nb6Cs1Dh5Fg0Jd";
    private static final String STRONG_CRED =
        "ab12cd34ef56ab78cd90ef12ab34cd56ef78ab90cd12ef34ab56cd78ef90ab12";

    private static AppProperties.Jwt jwt(String secret) {
        AppProperties.Jwt j = new AppProperties.Jwt();
        j.setSecret(secret);
        return j;
    }

    private static AppProperties.Credential cred(String key) {
        AppProperties.Credential c = new AppProperties.Credential();
        c.setKey(key);
        return c;
    }

    @Test
    void publicDefaultJwtSecret_isRejected() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt(PUBLIC_JWT), cred(STRONG_CRED)));
        assertTrue(e.getMessage().contains("公开默认值"), e.getMessage());
    }

    @Test
    void publicDefaultCredentialKey_isRejected() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt(STRONG_JWT), cred(PUBLIC_CRED)));
        assertTrue(e.getMessage().contains("公开默认值"), e.getMessage());
    }

    @Test
    void legacyDefaults_areAlsoRejected() {
        assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt("change-me"), cred(STRONG_CRED)));
        assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt(STRONG_JWT), cred("dev-credential-key-32-bytes-long!!")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "tooshort", "a", "123456789012345"})
    void tooShortSecret_isRejected(String shortKey) {
        // 下限从 16 提到 32：16 位密钥在离线爆破面前太薄
        assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt(shortKey), cred(STRONG_CRED)));
        assertThrows(IllegalStateException.class,
            () -> new SecurityService(jwt(STRONG_JWT), cred(shortKey)));
    }

    @Test
    void strongSecrets_areAccepted() {
        new SecurityService(jwt(STRONG_JWT), cred(STRONG_CRED));
    }
}
