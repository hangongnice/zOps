package com.aiops.security;

import com.aiops.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    private static final String SECRET = "test-secret-at-least-32-chars-long-ok";

    private SecurityService newService(String secret, long ttlSeconds) {
        AppProperties.Jwt p = new AppProperties.Jwt();
        p.setSecret(secret);
        p.setTtl(Duration.ofSeconds(ttlSeconds));
        AppProperties.Credential c = new AppProperties.Credential();
        c.setKey("0123456789abcdef0123456789abcdef");
        return new SecurityService(p, c);
    }

    @Test
    void issueAndVerify_roundTrip_returnsSameUsername() {
        SecurityService j = newService(SECRET, 3600);
        String token = j.issue("alice");

        assertNotNull(j.verify(token));
        assertEquals("alice", j.verify(token));
    }

    @Test
    void tokenHasThreeSegments_andHeaderIsHs256() {
        SecurityService j = newService(SECRET, 3600);
        String token = j.issue("alice");

        assertEquals(3, token.split("\\.").length);
        String header = new String(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[0]));
        assertTrue(header.contains("HS256"));
    }

    @Test
    void tamperedSignature_rejected() {
        SecurityService j = newService(SECRET, 3600);
        String token = j.issue("alice");

        // 只改最后 1 个字符是不可靠的：
        // HS256 签名是 32 字节，base64url 编码后最后 1 个字符只承载 2 个有效位，
        // 其余位被丢弃。把 'A' 改成 'B' 时，解码后的字节完全可能一模一样 ——
        // 那样"被篡改"的 token 与原 token 等价，验签当然还是会通过。
        // 这会让本测试约有 1/2 的概率假失败（本质上是个概率性测试）。
        //
        // 正确做法：翻转签名中段的一个字符。中段每个字符承载完整 6 位，
        // 改动必然改变解码结果。排除 '-'、'_' 是为了避免跨 base64 字符类。
        String[] parts = token.split("\\.");
        String sig = parts[2];
        int mid = sig.length() / 2;
        char c = sig.charAt(mid);
        char replacement = (c == 'X') ? 'Y' : 'X';
        String tamperedSig = sig.substring(0, mid) + replacement + sig.substring(mid + 1);
        String tampered = parts[0] + "." + parts[1] + "." + tamperedSig;

        assertNull(j.verify(tampered),
            "签名被改动后必须验不过；若这里失败说明验签实现有漏洞");
    }

    @Test
    void nonCanonicalSignatureEncodingIsRejected() {
        SecurityService j = newService(SECRET, 3600);
        String token = j.issue("alice");
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int index = alphabet.indexOf(token.charAt(token.length() - 1));
        String alternate = token.substring(0, token.length() - 1) + alphabet.charAt(index ^ 1);
        assertNull(j.verify(alternate));
    }

    @Test
    void tamperedPayload_rejected() {
        SecurityService j = newService(SECRET, 3600);
        String[] parts = j.issue("alice").split("\\.");
        // 把载荷里的 alice 换成 bob，签名不变 —— 必须验不过
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            "{\"sub\":\"bob\",\"iat\":1,\"exp\":99999999999}".getBytes());
        String forged = parts[0] + "." + forgedPayload + "." + parts[2];

        assertNull(j.verify(forged));
    }

    @Test
    void differentSecret_rejectsToken() {
        SecurityService a = newService("secret-a-aaaaaaaaaaaaaaaaaaaaaaaaaaa", 3600);
        SecurityService b = newService("secret-b-bbbbbbbbbbbbbbbbbbbbbbbbbbb", 3600);

        assertNull(b.verify(a.issue("alice")));
    }

    @Test
    void expiredToken_rejected() throws Exception {
        SecurityService j = newService(SECRET, 1);
        String token = j.issue("alice");

        // 必须睡够 2 秒以上：JWT 的 exp 只精确到「秒」，
        // 如果只睡 1.1 秒，当签发时刻的小数部分接近 0 时，验证时 floor(now) 可能正好等于 exp，
        // 判定就不成立 —— 那样这个测试会有概率翻车。睡 2.1 秒可保证 exp 一定落在过去。
        Thread.sleep(2100);

        assertNull(j.verify(token));
    }

    @Test
    void malformedToken_rejected() {
        SecurityService j = newService(SECRET, 3600);

        assertNull(j.verify(null));
        assertNull(j.verify(""));
        assertNull(j.verify("a.b"));
        assertNull(j.verify("not-a-jwt"));
        assertNull(j.verify("a.b.c.d.e"));
    }

    @Test
    void signatureNotValidBase64_rejected() {
        SecurityService j = newService(SECRET, 3600);

        // 第三段不是合法的 base64url
        assertNull(j.verify("aGVhZGVy.cGF5bG9hZA.!!!not-base64!!!"));
    }

    @Test
    void shortSecret_throwsAtConstruction() {
        assertThrows(IllegalStateException.class, () -> newService("short", 3600));
        assertThrows(IllegalStateException.class, () -> newService(null, 3600));
    }

    @Test
    void unicodeUsername_notAcceptedByDesign() {
        // 登录接口的 @Pattern 已限制 username 为 [A-Za-z0-9_]，
        // 这个测试只是把"设计前提"钉住：SecurityService 自身不做用户名合法性校验。
        SecurityService j = newService(SECRET, 3600);
        assertNotNull(j.verify(j.issue("alice")));
    }

    // ============ 密码版本号（pv）============

    @Test
    void issueWithPwdVersion_verifyFull_returnsPv() {
        SecurityService j = newService(SECRET, 3600);
        SecurityService.VerifiedToken v = j.verifyFull(j.issue("alice", 3));

        assertNotNull(v);
        assertEquals("alice", v.username());
        assertEquals(3, v.pwdVersion());
    }

    @Test
    void legacyIssue_noPvField_treatedAsZero() {
        // 兼容：不带 pv 的旧 token（或旧格式）按 pv=0 处理，与 pwd_version 默认值一致
        SecurityService j = newService(SECRET, 3600);
        SecurityService.VerifiedToken v = j.verifyFull(j.issue("alice"));

        assertNotNull(v);
        assertEquals(0, v.pwdVersion());
    }

    @Test
    void verify_compatOverload_returnsUsernameOnly() {
        SecurityService j = newService(SECRET, 3600);
        assertEquals("alice", j.verify(j.issue("alice", 7)));
    }

    @Test void serializesSubjectAndAcceptsPriorSessions() throws Exception {
        var service = newService(SECRET, 3600);
        String subject = "tester\"example";
        assertEquals(subject, service.verify(service.issue(subject, 3)));
        String header = service.issue("alice").split("\\.")[0];
        var base64 = java.util.Base64.getUrlEncoder().withoutPadding();
        String body = "{\"sub\":\"alice\",\"exp\":" + (java.time.Instant.now().getEpochSecond()+60) + "}";
        String content = header + "." + base64.encodeToString(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        String legacy = content + "." + base64.encodeToString(mac.doFinal(content.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertEquals(0, service.verifyFull(legacy).pwdVersion());
    }

}
