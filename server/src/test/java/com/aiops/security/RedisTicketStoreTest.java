package com.aiops.security;

import com.aiops.security.AuthInterceptor.TicketEntry;
import com.aiops.security.AuthInterceptor.TicketPurpose;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisStringCommands;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.protocol.CommandArgs;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RedisTicketStoreTest {
    @SuppressWarnings("unchecked")
    private final RedisStringCommands<String, String> redis = mock(RedisStringCommands.class);
    private final JsonMapper json = new JsonMapper();
    private final RedisTicketStore store = new RedisTicketStore(redis, json, "test:");
    private final TicketEntry entry = new TicketEntry("alice", 12L, 1000L, TicketPurpose.SSH_TERMINAL);

    @Test
    void storesWithMillisecondsAndRejectsCollisions() {
        String payload = json.writeValueAsString(entry);
        when(redis.set(eq("test:ticket:unique"), eq(payload), any(SetArgs.class))).thenReturn("OK");
        assertThat(store.store("unique", entry, 600)).isTrue();
        assertThat(store.store("used", entry, 600)).isFalse();
        var args = ArgumentCaptor.forClass(SetArgs.class);
        verify(redis).set(eq("test:ticket:unique"), eq(payload), args.capture());
        var raw = new CommandArgs<>(StringCodec.UTF8);
        args.getValue().build(raw);
        assertThat(raw.toCommandString()).contains("PX", "600", "NX");
    }

    @Test
    void wrongPurposeAndExpiredTicketsAreConsumedByGetdel() {
        String payload = json.writeValueAsString(entry);
        when(redis.getdel("test:ticket:wrong")).thenReturn(payload, (String) null);
        when(redis.getdel("test:ticket:expired")).thenReturn(payload, (String) null);
        when(redis.getdel("test:ticket:valid")).thenReturn(payload, (String) null);
        assertThat(store.redeem("wrong", 10, TicketPurpose.SSE_SESSION)).isNull();
        assertThat(store.redeem("wrong", 10, entry.purpose())).isNull();
        assertThat(store.redeem("expired", 1001, entry.purpose())).isNull();
        assertThat(store.redeem("expired", 1000, entry.purpose())).isNull();
        assertThat(store.redeem("valid", 1000, entry.purpose())).isEqualTo(entry);
        assertThat(store.redeem("valid", 1000, entry.purpose())).isNull();
        assertThat(store.redeem(" ", 1000, entry.purpose())).isNull();
        verify(redis, org.mockito.Mockito.times(2)).getdel("test:ticket:wrong");
        verify(redis, org.mockito.Mockito.times(2)).getdel("test:ticket:expired");
        verify(redis, org.mockito.Mockito.times(2)).getdel("test:ticket:valid");
        verifyNoMoreInteractions(redis);
    }
}
