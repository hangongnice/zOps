package com.aiops.config;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class DesktopTeamPortalTest {
    @Test void checksOnlyPairedLocalInstanceAndNeverAcceptsResponseAsDestination() throws Exception {
        var req = new MockHttpServletRequest();
        req.setServerName("127.0.0.1");
        req.setRemoteAddr("127.0.0.1");
        assertNull(new DesktopTeamPortal(0, new ObjectMapper()).inspect(req));
        var data = new AtomicReference<String>();
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        endpoint.createContext("/api/settings/public", exchange -> {
            byte[] payload = data.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,payload.length);
            try (var out = exchange.getResponseBody()) { out.write(payload); }
        });
        int port = endpoint.getAddress().getPort();
        var portal = new DesktopTeamPortal(port, new ObjectMapper());
        String site = "http://localhost:" + port;
        endpoint.start();
        try {
            data.set("""
                {"code":0,"data":{"initialSetupRequired":true,"setupMode":"enterprise"}}
                """);
            assertEquals(new DesktopTeamPortal.Status("setup",site+"/register?edition=enterprise",false),portal.inspect(req));
            data.set("""
                {"code":0,"data":{"deploymentMode":"enterprise","registrationEnabled":false,"teamLoginUrl":"https://example.invalid"}}
                """);
            assertEquals(new DesktopTeamPortal.Status("ready",site+"/login",false),portal.inspect(req));
            data.set("""
                {"code":0,"data":{"deploymentMode":"personal"}}
                """);
            assertEquals("offline",portal.inspect(req).phase());
            data.set("unexpected content");
            assertTrue(portal.inspect(req).url().isBlank());
            req.setServerName("localhost");
            assertNull(portal.inspect(req));
            req.setServerName("127.0.0.1");
            req.setRemoteAddr("192.0.2.1");
            assertNull(portal.inspect(req));
        } finally {
            endpoint.stop(0);
        }
        req.setRemoteAddr("127.0.0.1");
        assertEquals("offline",portal.inspect(req).phase());
    }
}
