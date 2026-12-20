package com.aiops.security;

import com.aiops.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CryptoServiceTest {

    private static final String KEY_32_CHARS = "0123456789abcdef0123456789abcdef";
    private static final String KEY_HEX = "3f2a8c1d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f9";

    private SecurityService serviceWith(String key) {
        AppProperties.Jwt jwt = new AppProperties.Jwt();
        jwt.setSecret("test-secret-at-least-32-chars-long-ok");
        AppProperties.Credential p = new AppProperties.Credential();
        p.setKey(key);
        return new SecurityService(jwt, p);
    }

    @Test
    void roundTrip_32CharKey() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        String enc = c.encrypt("example-pass-123.");
        assertEquals("example-pass-123.", c.decrypt(enc));
    }

    @Test
    void roundTrip_hexKey() {
        SecurityService c = serviceWith(KEY_HEX);
        String enc = c.encrypt("hunter2");
        assertEquals("hunter2", c.decrypt(enc));
    }

    @Test
    void roundTrip_chineseAndSpecialChars() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        String plain = "密码 abc!@#$%^&*()_+ 中文测试";
        assertEquals(plain, c.decrypt(c.encrypt(plain)));
    }

    @Test
    void roundTrip_emptyString() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        assertEquals("", c.decrypt(c.encrypt("")));
    }

    @Test
    void samePlaintext_encryptsDifferently_eachTime() {
        // IV 必须每次随机：复用 IV 会让 GCM 的认证机制彻底失效
        SecurityService c = serviceWith(KEY_32_CHARS);
        String a = c.encrypt("same-password");
        String b = c.encrypt("same-password");

        assertNotEquals(a, b, "两次加密结果不应相同（IV 复用是严重安全缺陷）");
        assertEquals(c.decrypt(a), c.decrypt(b));
    }

    @Test
    void ciphertextDoesNotContainPlaintext() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        String enc = c.encrypt("SuperSecret123");
        assertTrue(!enc.contains("SuperSecret123"));
    }

    @Test
    void wrongKey_cannotDecrypt() {
        String enc = serviceWith(KEY_32_CHARS).encrypt("secret");
        SecurityService other = serviceWith("ffffffffffffffffffffffffffffffff");

        assertThrows(IllegalStateException.class, () -> other.decrypt(enc));
    }

    @Test
    void tamperedCiphertext_rejected() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        byte[] raw = Base64.getDecoder().decode(c.encrypt("secret-value"));
        // 翻转密文中间的一个字节（GCM tag 校验会失败）
        raw[raw.length - 5] ^= 0x01;

        assertThrows(IllegalStateException.class,
            () -> c.decrypt(Base64.getEncoder().encodeToString(raw)));
    }

    @Test
    void tamperedIv_rejected() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        byte[] raw = Base64.getDecoder().decode(c.encrypt("secret-value"));
        raw[0] ^= 0x01;

        assertThrows(IllegalStateException.class,
            () -> c.decrypt(Base64.getEncoder().encodeToString(raw)));
    }

    @Test
    void truncatedCiphertext_rejected() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        byte[] raw = Base64.getDecoder().decode(c.encrypt("secret-value"));
        byte[] cut = new byte[10];   // 比 IV(12) 还短
        System.arraycopy(raw, 0, cut, 0, 10);

        assertThrows(IllegalStateException.class,
            () -> c.decrypt(Base64.getEncoder().encodeToString(cut)));
    }

    @Test
    void notBase64_rejected() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        assertThrows(IllegalStateException.class, () -> c.decrypt("这不是base64!!!"));
    }

    @Test
    void badKeyLength_throwsAtStartup() {
        assertThrows(IllegalStateException.class, () -> serviceWith("too-short"));
        assertThrows(IllegalStateException.class, () -> serviceWith(""));
        assertThrows(IllegalStateException.class, () -> serviceWith(null));
        // 32 个字符但不是 hex —— 应按普通字符串处理，这一条是合法的
        serviceWith("0123456789abcdef0123456789abcdef");
    }

    @Test
    void nullInput_rejected() {
        SecurityService c = serviceWith(KEY_32_CHARS);
        assertThrows(IllegalArgumentException.class, () -> c.encrypt(null));
        assertThrows(IllegalArgumentException.class, () -> c.decrypt(null));
    }
}
