package com.aiops.auth;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;

public final class RedisAuthStateStore implements AuthStateStore {
    private static final String REPLACE = """
        local current = redis.call('GET', KEYS[1])
        if ARGV[1] == 'missing' then
            if current then return 0 end
        elseif current ~= ARGV[2] then
            return 0
        end
        if tonumber(ARGV[3]) <= 0 then
            redis.call('DEL', KEYS[1])
            if KEYS[2] then redis.call('ZREM', KEYS[2], KEYS[1]) end
        else
            redis.call('SET', KEYS[1], ARGV[4], 'PX', ARGV[3])
        end
        return 1
        """;
    private static final String CREATE_CHALLENGE = """
        if redis.replicate_commands then redis.replicate_commands() end
        local time = redis.call('TIME')
        local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
        redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now)
        if redis.call('ZCARD', KEYS[2]) >= tonumber(ARGV[1]) then return 0 end
        if not redis.call('SET', KEYS[1], ARGV[3], 'PX', ARGV[2], 'NX') then return 0 end
        redis.call('ZADD', KEYS[2], now + tonumber(ARGV[2]), KEYS[1])
        redis.call('PEXPIRE', KEYS[2], ARGV[2])
        return 1
        """;

    private final RedisCommands<String, String> redis;
    private final String prefix;
    private final String challengeIndex;

    public RedisAuthStateStore(RedisCommands<String, String> redis, String prefix) {
        this.redis = redis;
        this.prefix = prefix + "auth-state:";
        this.challengeIndex = this.prefix + "captcha:active";
    }

    @Override
    public String get(String key, long now) {
        return redis.get(prefix + key);
    }

    @Override
    public boolean replace(String key, String expected, String value, long ttlMs, long now) {
        String[] keys = key.startsWith(CHALLENGE_PREFIX) && (value == null || ttlMs <= 0)
            ? new String[]{prefix + key, challengeIndex} : new String[]{prefix + key};
        Long changed = redis.eval(REPLACE, ScriptOutputType.INTEGER, keys,
            expected == null ? "missing" : "present", expected == null ? "" : expected,
            Long.toString(value == null ? 0 : ttlMs), value == null ? "" : value);
        return Long.valueOf(1).equals(changed);
    }

    @Override
    public void remove(String key) {
        redis.del(prefix + key);
    }

    @Override
    public boolean createChallenge(String id, String value, int maxEntries, long ttlMs, long now) {
        Long created = redis.eval(CREATE_CHALLENGE, ScriptOutputType.INTEGER,
            new String[]{prefix + CHALLENGE_PREFIX + id, challengeIndex},
            Integer.toString(maxEntries), Long.toString(ttlMs), value);
        return Long.valueOf(1).equals(created);
    }
}
