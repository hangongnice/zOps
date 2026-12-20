package com.aiops.gateway;

import java.util.regex.Pattern;

public final class GatewayCallbackPath {
    private static final Pattern PATH = Pattern.compile("/api/gateway-events/(?:feishu|qq)/[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    private GatewayCallbackPath() {}
    public static boolean matches(String method,String path) { return "POST".equals(method) && PATH.matcher(path).matches(); }
}
