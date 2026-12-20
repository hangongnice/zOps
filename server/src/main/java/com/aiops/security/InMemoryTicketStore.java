package com.aiops.security;

import com.aiops.security.AuthInterceptor.TicketEntry;
import com.aiops.security.AuthInterceptor.TicketPurpose;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryTicketStore implements TicketStore {
    private final ConcurrentHashMap<String, TicketEntry> tickets = new ConcurrentHashMap<>();

    @Override
    public boolean store(String ticket, TicketEntry entry, long ttlMs) {
        return tickets.putIfAbsent(ticket, entry) == null;
    }

    @Override
    public TicketEntry redeem(String ticket, long nowMillis, TicketPurpose expectedPurpose) {
        if (ticket == null || ticket.isBlank()) return null;
        TicketEntry entry = tickets.remove(ticket);
        return entry != null && nowMillis <= entry.expiresAtMs() && entry.purpose() == expectedPurpose
            ? entry : null;
    }

    @Override
    public void purgeExpired(long nowMillis) {
        tickets.entrySet().removeIf(entry -> nowMillis > entry.getValue().expiresAtMs());
    }

    int size() {
        return tickets.size();
    }
}
