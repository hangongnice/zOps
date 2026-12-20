package com.aiops.gateway;

public record GatewayAccount(String id, Long ownerId, String provider, String appId, String secret,
                             String verification, String encryptKey, String allowedSender, boolean enabled, String cursor,
                             long generation, String transportMode, String notifyEvents) {
    public GatewayAccount(String id, Long ownerId, String provider, String appId, String secret,
                          String verification, String encryptKey, String allowedSender, boolean enabled, String cursor,
                          long generation) {
        this(id, ownerId, provider, appId, secret, verification, encryptKey, allowedSender, enabled, cursor, generation,
            "webhook", "alert");
    }
    public GatewayAccount(String id, Long ownerId, String provider, String appId, String secret, String verification,
                          String encryptKey, String allowedSender, boolean enabled, String cursor) {
        this(id, ownerId, provider, appId, secret, verification, encryptKey, allowedSender, enabled, cursor, 0,
            "webhook", "alert");
    }
    public boolean usesWebsocket() {
        return "websocket".equalsIgnoreCase(transportMode);
    }
    public boolean subscribes(String event) {
        if (notifyEvents == null || notifyEvents.isBlank() || event == null || event.isBlank()) return false;
        for (String part : notifyEvents.split(",")) {
            if (event.equalsIgnoreCase(part.trim())) return true;
        }
        return false;
    }
    @Override public String toString() { return "GatewayAccount[" + provider + ", id=" + id + "]"; }
}
