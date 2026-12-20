package com.aiops.audit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 每类脱敏模式至少 1 例，并验证正常输出不被误伤。 */
class AuditSanitizeTest {

    

    // ==================== 赋值形态 ====================

    @Test
    void passwordAssignment_masked() {
        String out = AuditQueryService.sanitize("DB_PASSWORD=abc12345\nconnection ok");
        assertFalse(out.contains("abc12345"));
        assertTrue(out.contains("DB_PASSWORD=***"));
    }

    @Test
    void colonFormAndApiKey_masked() {
        String out = AuditQueryService.sanitize("password: hunter2secret\ntoken = ghp_abcdefghijklmnop\napi_key: sk-1234567890abcdef");
        assertFalse(out.contains("hunter2secret"));
        assertFalse(out.contains("ghp_abcdefghijklmnop"));
        assertFalse(out.contains("sk-1234567890abcdef"));
    }

    @Test
    void bareWordTokenWithoutAssignment_notMasked() {
        // 含 "token" 一词但没有赋值 → 不打码（审计价值优先）
        String out = AuditQueryService.sanitize("token validation failed for request 42");
        assertTrue(out.contains("token validation failed for request 42"));
    }

    @Test
    void jsonQuotedValueAndLowercaseBearerAreMasked() {
        String input = "{\"password\":\"two words 123\",\"Authorization\":\"Bearer lowercasesecret\"}";
        String out = AuditQueryService.redactOnly(input);
        assertEquals("{\"password\":\"***\",\"Authorization\":\"Bearer ***\"}", out);
    }

    @Test
    void incompletePrivateKeyIsMaskedBeforeAnyTruncation() {
        String input = "prefix\n-----BEGIN OPENSSH PRIVATE KEY-----\npartialkeymaterial";
        String out = AuditQueryService.redactOnly(input);
        assertEquals("prefix\n***", out);
    }

    // ==================== PEM 私钥块 ====================

    @Test
    void pemPrivateKeyBlock_wholeBlockMasked() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA7x\nq9z+more==\n-----END RSA PRIVATE KEY-----";
        String out = AuditQueryService.sanitize("cat /etc/ssl/key.pem\n" + pem + "\ndone");
        assertFalse(out.contains("MIIEpAIBAAKCAQEA7x"));
        assertFalse(out.contains("BEGIN RSA PRIVATE KEY"));
        assertTrue(out.contains("***"));
        assertTrue(out.contains("done"));
    }

    // ==================== 连接串凭据 ====================

    @Test
    void jdbcUrlCredentials_masked() {
        String out = AuditQueryService.sanitize("jdbc:mysql://root:123456@10.0.0.5:3306/app?useSSL=false");
        assertFalse(out.contains("123456"));
        assertFalse(out.contains("root:123456"));
        assertTrue(out.contains("jdbc:mysql://***@10.0.0.5:3306/app"));
    }

    // ==================== 高熵密钥串 ====================

    @Test
    void highEntropyString_masked() {
        String out = AuditQueryService.sanitize("api key: AbCdEf123456GhIjKlMnOp7890");
        assertFalse(out.contains("AbCdEf123456GhIjKlMnOp7890"));
        assertTrue(out.contains("***"));
    }

    @Test
    void jwtToken_masked() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhbGljZSJ9.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";
        String out = AuditQueryService.sanitize("Authorization: Bearer " + jwt);
        assertFalse(out.contains(jwt));
        assertTrue(out.contains("***"));
    }

    @Test
    void plainLowercaseWords_notMasked() {
        // 纯小写单词/路径/不含数字的长串不是密钥形态，不能被打码
        String out = AuditQueryService.sanitize("total 48\ndrwxr-xr-x root root /var/log/nginx/error.log rotated");
        assertTrue(out.contains("/var/log/nginx/error.log"));
        assertEquals("total 48\ndrwxr-xr-x root root /var/log/nginx/error.log rotated", out);
    }

    // ==================== 短选项凭据 ====================

    /**
     * 回归背景：SECRET_OPTION 只认 {@code --password=} 这类长写法，
     * {@code mysql -uroot -pSecret123} 会原样落库 —— 审计表里躺明文口令，
     * 与「审计可追溯」的定位正好相反。
     */
    @Test
    void mysqlShortOptionPassword_masked() {
        String out = AuditQueryService.sanitize("mysql -uroot -pSecret123 -e 'show databases'");
        assertFalse(out.contains("Secret123"));
        assertTrue(out.contains("-p***"));
        // 用户名不脱敏：它本身不是口令，抹掉反而降低审计价值
        assertTrue(out.contains("-uroot"));
    }

    @Test
    void mysqldumpSeparatedPassword_masked() {
        String out = AuditQueryService.sanitize("mysqldump -h db -u root -p MyPass123 --all-databases");
        assertFalse(out.contains("MyPass123"));
        assertTrue(out.contains("-p ***"));
    }

    @Test
    void redisCliPassword_masked() {
        String out = AuditQueryService.sanitize("redis-cli -h 127.0.0.1 -a MyPass123 ping");
        assertFalse(out.contains("MyPass123"));
        assertTrue(out.contains("-a ***"));
    }

    @Test
    void curlUserCredentials_masked() {
        String out = AuditQueryService.sanitize("curl -u admin:Secret123 https://api.example.com/v1/data");
        assertFalse(out.contains("Secret123"));
        assertTrue(out.contains("-u ***"));
    }

    @Test
    void sshpassPassword_masked() {
        String out = AuditQueryService.sanitize("sshpass -p 'Pa ss 123' ssh root@10.0.0.9 uptime");
        assertFalse(out.contains("Pa ss 123"));
    }

    @Test
    void otherCommandsPortFlag_notMasked() {
        // -p 在 ssh/scp 上是端口：绑命令名判定，才不会把端口抹成 ***
        assertEquals("ssh -p 22 root@host uptime",
            AuditQueryService.sanitize("ssh -p 22 root@host uptime"));
        assertEquals("redis-cli -p 6379 ping",
            AuditQueryService.sanitize("redis-cli -p 6379 ping"));
    }

    @Test
    void bareMysqlDashP_interactive_notMasked() {
        // 裸 -p 表示交互输入口令，后面没有值可抹
        String out = AuditQueryService.sanitize("mysql -uroot -p");
        assertEquals("mysql -uroot -p", out);
    }

    // ==================== 正常输出不误伤 ====================

    @Test
    void normalDfOutput_untouched() {
        String df = "Filesystem      1K-blocks     Used Available Use% Mounted on\n"
            + "/dev/sda1        41152812 12345678  26672764  32% /";
        assertEquals(df, AuditQueryService.sanitize(df));
    }

    @Test
    void normalPsOutput_untouched() {
        String ps = "  PID TTY          TIME CMD\n"
            + " 1234 pts/0    00:00:01 java\n"
            + " 5678 pts/0    00:00:00 ps";
        assertEquals(ps, AuditQueryService.sanitize(ps));
    }

    // ==================== 截断 ====================

    @Test
    void outputOver200Lines_truncatedWithMarker() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            sb.append("line-").append(i).append(i < 250 ? "\n" : "");
        }
        String out = AuditQueryService.sanitize(sb.toString());
        assertTrue(out.startsWith("line-1\n"));
        assertTrue(out.contains("line-200"));
        assertFalse(out.contains("line-201"));
        assertTrue(out.contains("...[截断，共 250 行]"));
    }

    @Test
    void shortOutput_noMarker() {
        assertEquals("a\nb", AuditQueryService.sanitize("a\nb"));
    }

    @Test
    void nullAndEmpty_passthrough() {
        assertEquals(null, AuditQueryService.sanitize(null));
        assertEquals("", AuditQueryService.sanitize(""));
    }
}
