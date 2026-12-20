package com.aiops.security;

import com.aiops.security.DistributedRateLimiter.Window;
import io.lettuce.core.RedisClient;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisScriptingCommands;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisSlidingWindowRateLimiterTest {
    @Test
    void passesAllWindowsAndOneUniqueMemberPerCall() {
        @SuppressWarnings("unchecked")
        RedisScriptingCommands<String, String> redis = mock(RedisScriptingCommands.class);
        var limiter = new RedisSlidingWindowRateLimiter(redis, "test:");
        String[] keys = {"test:rate:upload:1"};
        String script = RedisSlidingWindowRateLimiter.SCRIPT;
        when(redis.eval(eq(script), eq(ScriptOutputType.INTEGER), aryEq(keys), any(String[].class)))
            .thenReturn(1L, 0L);
        Window minute = new Window(60_000, 2);
        Window hour = new Window(3_600_000, 4);
        assertThat(limiter.tryAcquire("upload:1", 10, minute, hour)).isTrue();
        assertThat(limiter.tryAcquire("upload:1", 10, minute, hour)).isFalse();

        var args = ArgumentCaptor.forClass(String[].class);
        verify(redis, times(2)).eval(eq(script), eq(ScriptOutputType.INTEGER), aryEq(keys), args.capture());
        assertThat(args.getAllValues()).allSatisfy(entry -> {
            assertThat(UUID.fromString(entry[0])).isNotNull();
            assertThat(entry).endsWith("3600000", "60000", "2", "3600000", "4");
        });
        assertThat(args.getAllValues().get(0)[0]).isNotEqualTo(args.getAllValues().get(1)[0]);
    }

    @Test
    @EnabledIfSystemProperty(named = "opsmind.coordination.redis.uri", matches = ".+")
    void sharedRedisEnforcesBothWindowsWithoutChargingRejectedCalls() throws InterruptedException {
        var client = RedisClient.create(System.getProperty("opsmind.coordination.redis.uri"));
        try (var a = client.connect(); var b = client.connect()) {
            String prefix = "p2-test:" + UUID.randomUUID() + ":";
            var first = new RedisSlidingWindowRateLimiter(a.sync(), prefix);
            var second = new RedisSlidingWindowRateLimiter(b.sync(), prefix);
            Window shortWindow = new Window(1000, 1);
            Window longWindow = new Window(10_000, 2);
            assertThat(first.tryAcquire("same", 0, shortWindow, longWindow)).isTrue();
            assertThat(second.tryAcquire("same", Long.MAX_VALUE, shortWindow, longWindow)).isFalse();
            Thread.sleep(1050);
            assertThat(second.tryAcquire("same", 0, shortWindow, longWindow)).isTrue();
            Thread.sleep(1050);
            assertThat(first.tryAcquire("same", 0, shortWindow, longWindow)).isFalse();
            assertThat(a.sync().zcard(prefix + "rate:same")).isEqualTo(2);
        } finally {
            client.shutdown();
        }
    }
}
