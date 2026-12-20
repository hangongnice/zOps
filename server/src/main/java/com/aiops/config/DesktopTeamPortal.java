package com.aiops.config;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 桌面版的个人和团队实例使用不同的站点与会话。只探测启动器指定的本机端口。 */
@Component
@ConditionalOnProperty(name = "zops.desktop.lifecycle", havingValue = "true")
public final class DesktopTeamPortal {
    public record Status(String phase, String url, boolean registrationEnabled) {}

    private final int port;
    private final ObjectMapper json;

    public DesktopTeamPortal(@Value("${zops.desktop.team-port:0}") int port, ObjectMapper json) {
        this.port = port;
        this.json = json;
    }

    public Status inspect(HttpServletRequest request) {
        if (port < 1 || port > 65535 || request == null
                || !"127.0.0.1".equals(request.getServerName())
                || !"127.0.0.1".equals(request.getRemoteAddr())
                || port == request.getLocalPort()) return null;
        Status unavailable = new Status("offline", "", false);
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/api/settings/public")
                .toURL().openConnection(Proxy.NO_PROXY);
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(350);
            http.setReadTimeout(700);
            try (var stream = http.getInputStream()) {
                if (http.getResponseCode() != 200) return unavailable;
                var body = json.readTree(stream.readNBytes(16384));
                if (body.path("code").asInt(-1) != 0) return unavailable;
                var data = body.path("data");
                boolean initial = data.path("initialSetupRequired").asBoolean(false);
                if (!"enterprise".equals(data.path(initial ? "setupMode" : "deploymentMode").asString("")))
                    return unavailable;
                String base = "http://localhost:" + port;
                if (initial) return new Status("setup", base + "/register?edition=enterprise", false);
                return new Status("ready", base + "/login", data.path("registrationEnabled").asBoolean(false));
            }
        } catch (IOException | RuntimeException ignored) {
            // 团队版单独停止、正在启动或返回非预期内容时，个人版仍可登录。
            return unavailable;
        } finally {
            if (http != null) http.disconnect();
        }
    }
}
