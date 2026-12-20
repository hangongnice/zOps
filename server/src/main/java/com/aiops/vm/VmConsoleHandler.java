package com.aiops.vm;

import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * VNC 控制台的 WebSocket 转发。
 *
 * <p>浏览器只连到本服务；本服务经 SSH 的 direct-tcpip 通道连目标主机的 127.0.0.1:590x，
 * 再把字节流原样转发。VNC 端口始终不暴露到公网，图形控制台的能力边界等于 SSH 权限。
 */
@Component
public class VmConsoleHandler extends BinaryWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(VmConsoleHandler.class);
    private static final int BUFFER = 8192;

    private final HostService hostService;
    private final SshExecutor ssh;
    private final VmService vmService;
    private final Clock clock;
    private final ConcurrentMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private static final String CHECKED_AT = "vmConsoleAuthorizationCheckedAt";
    private static final long RECHECK_MS = 1000;

    @org.springframework.beans.factory.annotation.Autowired
    public VmConsoleHandler(HostService hostService, SshExecutor ssh, VmService vmService) {
        this(hostService, ssh, vmService, Clock.systemUTC());
    }

    VmConsoleHandler(HostService hostService, SshExecutor ssh, VmService vmService, Clock clock) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.vmService = vmService;
        this.clock = clock;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        var attrs = session.getAttributes();
        Long hostId = (Long) attrs.get("hostId");
        String vmName = (String) attrs.get("vmName");
        String username = (String) attrs.get("username");
        Integer port = (Integer) attrs.get("vncPort");
        if (hostId == null || vmName == null || username == null || port == null) {
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        Host host;
        try {
            host = vmService.assertConsoleAccess(hostId, username);
        } catch (RuntimeException e) {
            close(session, CloseStatus.POLICY_VIOLATION);
            return;
        }
        String password = hostService.decryptPassword(host);
        if (password == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("主机没有可用的登录口令"));
            return;
        }

        SshExecutor.Tunnel tunnel;
        try {
            tunnel = ssh.openTunnel(host, password, "127.0.0.1", port);
        } catch (Exception e) {
            log.warn("虚拟机控制台隧道建立失败 {}:{} - {}", host.getHost(), port, e.getMessage());
            session.close(CloseStatus.SERVER_ERROR.withReason("无法连接 VNC"));
            return;
        }
        // 建立 SSH 可能耗时，不能沿用建连前的授权结果。
        try {
            vmService.assertConsoleAccess(hostId, username);
        } catch (RuntimeException e) {
            tunnel.close();
            close(session, CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (!session.isOpen()) {
            tunnel.close();
            return;
        }
        attrs.put("tunnel", tunnel);
        attrs.put(CHECKED_AT, clock.millis());
        sessions.put(session.getId(), session);

        Thread reader = new Thread(() -> pump(tunnel, session), "vm-console-" + vmName);
        reader.setDaemon(true);
        reader.start();
    }

    /** 远端 → 浏览器。读到 EOF 或会话关闭就收尾。 */
    private void pump(SshExecutor.Tunnel tunnel, WebSocketSession session) {
        byte[] buf = new byte[BUFFER];
        try (InputStream in = tunnel.in()) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (!session.isOpen()) {
                    break;
                }
                synchronized (session) {
                    session.sendMessage(new BinaryMessage(ByteBuffer.wrap(buf, 0, n)));
                }
            }
        } catch (Exception ignored) {
            // 用户关页面、远端断开都会走到这里
        } finally {
            tunnel.close();
            close(session, CloseStatus.NORMAL);
        }
    }

    /** 浏览器 → 远端。 */
    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        if (!authorized(session)) return;
        SshExecutor.Tunnel tunnel = (SshExecutor.Tunnel) session.getAttributes().get("tunnel");
        if (tunnel == null) {
            return;
        }
        ByteBuffer payload = message.getPayload();
        byte[] bytes = new byte[payload.remaining()];
        payload.get(bytes);
        try {
            OutputStream out = tunnel.out();
            out.write(bytes);
            out.flush();
        } catch (Exception e) {
            close(session, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        close(session, status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        close(session, CloseStatus.SESSION_NOT_RELIABLE);
    }

    /** 高频输入共享一秒检查窗口；闲置连接也会被定时摘除。 */
    private boolean authorized(WebSocketSession session) {
        if (!session.isOpen()) {
            close(session, CloseStatus.NORMAL);
            return false;
        }
        try {
            synchronized (session) {
                var attrs = session.getAttributes();
                long now = clock.millis();
                Object last = attrs.get(CHECKED_AT);
                if (last instanceof Long checked && now >= checked && now - checked < RECHECK_MS) return true;
                Long hostId = (Long) attrs.get("hostId");
                String username = (String) attrs.get("username");
                if (hostId == null || username == null) throw new IllegalStateException("控制台身份缺失");
                vmService.assertConsoleAccess(hostId, username);
                attrs.put(CHECKED_AT, now);
                return true;
            }
        } catch (RuntimeException e) {
            close(session, CloseStatus.POLICY_VIOLATION);
            return false;
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = RECHECK_MS)
    void recheckSessions() {
        sessions.values().forEach(this::authorized);
    }

    @jakarta.annotation.PreDestroy
    void shutdown() {
        sessions.values().forEach(session -> close(session, CloseStatus.GOING_AWAY));
    }

    private void close(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId(), session);
        Object t = session.getAttributes().remove("tunnel");
        if (t instanceof SshExecutor.Tunnel tunnel) {
            tunnel.close();
        }
        session.getAttributes().remove(CHECKED_AT);
        try {
            if (session.isOpen()) session.close(status);
        } catch (Exception ignored) {
            // 隧道和登记已清理，不依赖关闭回调完成释放。
        }
    }
}
