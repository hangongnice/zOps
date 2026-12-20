package com.aiops.security;

import com.aiops.config.AppProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import tools.jackson.databind.ObjectMapper;

/** 登录凭证的签发与校验（HMAC-SHA256），以及主机密码这类敏感信息的 AES-GCM 加解密。 */
@Component
public class SecurityService {
    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Claims(String sub, long iat, long exp, int pv, String jti) {}

    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /**
     * 公开的默认密钥 —— 随 jar 分发，任何人拿到就能伪造令牌 / 解开主机密码。
     *
     * <p>这两个值曾经只由 {@code SecurityStartupCheck} 在 prod profile 下告警，
     * 结果是「默认 profile 是 local、默认密钥又只告警」时，裸 {@code java -jar}
     * 起的实例照样能用公开密钥伪造管理员令牌。这里在构造器里直接拒绝：
     * 密钥是不是弱，不该取决于 profile 叫什么。
     */
    static final String PUBLIC_DEFAULT_JWT_SECRET =
        "dev-secret-do-not-use-in-prod-please-rotate";
    static final String PUBLIC_DEFAULT_CREDENTIAL_KEY =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String LEGACY_JWT_DEFAULT = "change-me";
    private static final String LEGACY_CREDENTIAL_DEFAULT = "dev-credential-key-32-bytes-long!!";

    private final byte[] secret;
    private final long ttlSeconds;
    private final SecretKeySpec keySpec;
    private final SecureRandom random = new SecureRandom();

    /** 令牌有效期（秒）：给 Cookie 设同样的 Max-Age 用。 */
    public long ttlSeconds() {
        return ttlSeconds;
    }

    public SecurityService(AppProperties.Jwt jwtProps, AppProperties.Credential credentialProps) {
        if (jwtProps.getSecret() == null || jwtProps.getSecret().length() < 32) {
            throw new IllegalStateException(
                "aiops.jwt.secret 必须至少 32 个字符，且不能用公开默认值");
        }
        if (PUBLIC_DEFAULT_JWT_SECRET.equals(jwtProps.getSecret())
            || LEGACY_JWT_DEFAULT.equals(jwtProps.getSecret())) {
            throw new IllegalStateException(
                "aiops.jwt.secret 是公开默认值，任何人都能用它伪造管理员登录凭证。"
                    + "请用环境变量 AIOPS_JWT_SECRET 覆盖后重启。");
        }
        String credentialKey = credentialProps.getKey();
        if (credentialKey == null || credentialKey.length() < 32) {
            throw new IllegalStateException(
                "aiops.credential.key 必须至少 32 个字符，且不能用公开默认值");
        }
        if (PUBLIC_DEFAULT_CREDENTIAL_KEY.equals(credentialKey)
            || LEGACY_CREDENTIAL_DEFAULT.equals(credentialKey)) {
            throw new IllegalStateException(
                "aiops.credential.key 是公开默认值，库里所有主机密码都可被解开。"
                    + "请用环境变量 AIOPS_CREDENTIAL_KEY 覆盖后重启"
                    + "（改后旧密文需重新录入，这是预期行为）。");
        }
        this.secret = jwtProps.getSecret().getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = jwtProps.getTtl().toSeconds();
        this.keySpec = new SecretKeySpec(resolveKey(credentialProps.getKey()), "AES");
    }

    public String issue(String username) {
        return issue(username, 0);
    }

    /**
     * 带密码版本号签发：payload 加 "pv":N；改密/重置密码时递增 pwd_version，
     * 旧 token 全部作废，被盗号的会话可通过改密夺回。
     */
    public String issue(String username, int pwdVersion) {
        long now = Instant.now().getEpochSecond();
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String payload = JSON.writeValueAsString(new Claims(username, now, now + ttlSeconds, pwdVersion,
            HexFormat.of().formatHex(nonce)));
        String h = B64.encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
        String p = B64.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String content = h + "." + p;
        return content + "." + B64.encodeToString(hmac(content));
    }

    /** 验签结果：用户名 + 该 token 签发时的密码版本号（无 pv 字段按 0）。 */
    public record VerifiedToken(String username, int pwdVersion, long expiresAt) {
    }

    /** 兼容旧调用：只取用户名。 */
    public String verify(String token) {
        VerifiedToken v = verifyFull(token);
        return v == null ? null : v.username();
    }

    /** 验签 + 提取 pv。任何一步不过返回 null。 */
    public VerifiedToken verifyFull(String token) {
        if (token == null) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }

        String content = parts[0] + "." + parts[1];
        byte[] expectedSig = hmac(content);
        byte[] givenSig;
        try {
            givenSig = B64D.decode(parts[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
        // Reject alternate encodings with non-zero unused base64 bits: otherwise the
        // same signature could have multiple textual forms and bypass token revocation.
        if (!parts[2].equals(B64.encodeToString(givenSig)) || !MessageDigest.isEqual(expectedSig, givenSig)) {
            return null;
        }

        try {
            var body = JSON.readTree(B64D.decode(parts[1]));
            var subject = body.path("sub");
            var expiry = body.path("exp");
            if (!subject.isString() || subject.stringValue().isBlank()
                    || !expiry.isIntegralNumber() || !expiry.canConvertToLong()
                    || expiry.longValue() <= Instant.now().getEpochSecond()) return null;
            var version = body.get("pv");
            // 旧会话未携带密码版本号，仍按零处理。
            if (version != null && (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 0)) return null;
            return new VerifiedToken(subject.stringValue(), version == null ? 0 : version.intValue(), expiry.longValue());
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException malformed) {
            return null;
        }
    }

    private byte[] hmac(String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    // ---------------- 凭据加解密 ----------------

    private static byte[] resolveKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("aiops.credential.key 未配置");
        }
        String v = raw.trim();

        if (v.length() == KEY_BYTES * 2 && isHex(v)) {
            return HexFormat.of().parseHex(v);
        }

        byte[] utf8 = v.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == KEY_BYTES) {
            return utf8;
        }
        throw new IllegalStateException(
            "aiops.credential.key 必须是 32 字节：要么 64 个十六进制字符，要么恰好 32 个字符，当前长度 "
                + utf8.length);
    }

    private static boolean isHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public String encrypt(String plainText) {
        if (plainText == null) {
            throw new IllegalArgumentException("待加密内容不能为 null");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(cipherText, 0, out, iv.length, cipherText.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("凭据加密失败", e);
        }
    }

    public String decrypt(String base64CipherText) {
        if (base64CipherText == null) {
            throw new IllegalArgumentException("待解密内容不能为 null");
        }
        try {
            byte[] raw = Base64.getDecoder().decode(base64CipherText);
            if (raw.length <= IV_BYTES) {
                throw new IllegalStateException("密文长度异常，可能被截断");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(raw, 0, iv, 0, IV_BYTES);
            byte[] cipherText = new byte[raw.length - IV_BYTES];
            System.arraycopy(raw, IV_BYTES, cipherText, 0, cipherText.length);

            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("凭据解密失败（密钥不对或密文被篡改）", e);
        }
    }
}
