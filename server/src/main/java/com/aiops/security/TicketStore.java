package com.aiops.security;

import com.aiops.security.AuthInterceptor.TicketEntry;
import com.aiops.security.AuthInterceptor.TicketPurpose;

public interface TicketStore {
    boolean store(String ticket, TicketEntry entry, long ttlMs);

    TicketEntry redeem(String ticket, long nowMillis, TicketPurpose expectedPurpose);

    default void purgeExpired(long nowMillis) { }
}
