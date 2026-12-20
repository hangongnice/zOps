package com.aiops.auth;

import io.lettuce.core.RedisClient;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "opsmind.coordination.redis.uri", matches = ".+")
class RedisAuthStateStoreTest {
    @Test
    void independentConnectionsShareCaptchaEmailAndLoginState() throws Exception {
        var client = RedisClient.create(System.getProperty("opsmind.coordination.redis.uri"));
        try (var a = client.connect(); var b = client.connect()) {
            String prefix = "auth-test:" + UUID.randomUUID() + ":";
            var first = new RedisAuthStateStore(a.sync(), prefix);
            var second = new RedisAuthStateStore(b.sync(), prefix);
            CaptchaServiceTest.verifyCrossNodeConsume(first, second);
            EmailCodeServiceTest.checkSharedEmailCodes(first, second);
            AuthServiceRateLimitTest.checkSharedLockout(first, second);
        } finally {
            client.shutdown();
        }
    }
}
