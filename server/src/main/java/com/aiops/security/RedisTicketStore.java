package com.aiops.security;

import com.aiops.security.AuthInterceptor.TicketEntry;
import com.aiops.security.AuthInterceptor.TicketPurpose;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisStringCommands;
import tools.jackson.databind.ObjectMapper;

public final class RedisTicketStore implements TicketStore {
    private final RedisStringCommands<String, String> redis;
    private final ObjectMapper json;
    private final String prefix;

    public RedisTicketStore(RedisStringCommands<String, String> redis, ObjectMapper json, String keyPrefix) {
        this.redis = redis;
        this.json = json;
        this.prefix = keyPrefix + "ticket:";
    }

    @Override
    public boolean store(String ticket, TicketEntry entry, long ttlMs) {
        return "OK".equals(redis.set(prefix + ticket, json.writeValueAsString(entry), SetArgs.Builder.px(ttlMs).nx()));
    }

    @Override
    public TicketEntry redeem(String ticket, long nowMillis, TicketPurpose expectedPurpose) {
        if (ticket == null || ticket.isBlank()) return null;
        // As with local tickets, using one for the wrong purpose also consumes it.
        String payload = redis.getdel(prefix + ticket);
        if (payload == null) return null;
        TicketEntry entry = json.readValue(payload, TicketEntry.class);
        return nowMillis <= entry.expiresAtMs() && entry.purpose() == expectedPurpose ? entry : null;
    }
}
