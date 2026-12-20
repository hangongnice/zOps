package com.aiops.gateway;

public interface GatewaySender {
    String provider();
    void send(GatewayAccount account, String inboundId, String sender, String thread, String replyContext, String text) throws Exception;
}
