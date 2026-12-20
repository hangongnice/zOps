package com.aiops.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/** 可选的只读采集凭据；不能访问业务接口，也不接受 URL 参数。 */
@Component
public class MonitoringAccess {
    private final byte[] expected;
    public MonitoringAccess(@Value("${AIOPS_MONITOR_TOKEN:}") String token) {
        if (!token.isEmpty() && token.length() < 32) throw new IllegalArgumentException("AIOPS_MONITOR_TOKEN 至少需要32字符");
        expected = token.isEmpty() ? null : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }
    public boolean authorized(HttpServletRequest req) {
        if (expected == null || !"GET".equals(req.getMethod()) || !Set.of("/api/admin/observability", "/api/admin/observability/prometheus").contains(req.getRequestURI())) return false;
        String header = req.getHeader("Authorization");
        return header != null && MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8));
    }
}
