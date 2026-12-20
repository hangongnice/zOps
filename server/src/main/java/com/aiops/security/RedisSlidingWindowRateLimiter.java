package com.aiops.security;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisScriptingCommands;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class RedisSlidingWindowRateLimiter implements DistributedRateLimiter {
    static final String SCRIPT = """
        if redis.replicate_commands then redis.replicate_commands() end
        local key = KEYS[1]
        local time = redis.call('TIME')
        local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
        local retention = tonumber(ARGV[2])
        redis.call('ZREMRANGEBYSCORE', key, '-inf', now - retention)
        for i = 3, #ARGV, 2 do
            local window = tonumber(ARGV[i])
            local count
            if window == retention then
                count = redis.call('ZCARD', key)
            else
                count = redis.call('ZCOUNT', key, '(' .. string.format('%.0f', now - window), '+inf')
            end
            if count >= tonumber(ARGV[i + 1]) then return 0 end
        end
        redis.call('ZADD', key, now, ARGV[1])
        redis.call('PEXPIRE', key, retention)
        return 1
        """;

    private final RedisScriptingCommands<String, String> redis;
    private final String prefix;

    public RedisSlidingWindowRateLimiter(RedisScriptingCommands<String, String> redis, String keyPrefix) {
        this.redis = redis;
        this.prefix = keyPrefix + "rate:";
    }

    @Override
    public boolean tryAcquire(String key, long nowMillis, Window... windows) {
        if (windows.length == 0) return true;
        long retention = 0;
        List<String> args = new ArrayList<>(2 + 2 * windows.length);
        args.add(UUID.randomUUID().toString());
        args.add("");
        for (Window window : windows) {
            retention = Math.max(retention, window.millis());
            args.add(Long.toString(window.millis()));
            args.add(Integer.toString(window.limit()));
        }
        args.set(1, Long.toString(retention));
        // Use Redis time so independently clocked replicas agree on the window.
        Long result = redis.eval(SCRIPT, ScriptOutputType.INTEGER, new String[]{prefix + key}, args.toArray(String[]::new));
        return Long.valueOf(1).equals(result);
    }
}
