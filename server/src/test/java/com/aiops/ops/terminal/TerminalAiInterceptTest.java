package com.aiops.ops.terminal;

import com.aiops.audit.AuditQueryService;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 终端里「@ai …」+ 回车必须被服务端截走：不回传给远端 shell，
 * 而是生成命令后用 Ctrl+U 清行再回填，绝不自动执行。
 */
class TerminalAiInterceptTest {

    private static final String PROMPT_LINE = "root@debian:~# @ai 看看磁盘还剩多少";

    HostService hosts = mock(HostService.class);
    SshExecutor ssh = mock(SshExecutor.class);
    AuditQueryService audit = mock(AuditQueryService.class);
    DeployGrantService grants = mock(DeployGrantService.class);
    SystemConfigService config = mock(SystemConfigService.class);
    UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    LlmClient llm = mock(LlmClient.class);
    WebSocketSession ws = mock(WebSocketSession.class);
    SshExecutor.Shell shell = mock(SshExecutor.Shell.class);
    ByteArrayOutputStream remoteIn = new ByteArrayOutputStream();

    TerminalWebSocketHandler handler;
    TerminalWebSocketHandler.ShellSession session;

    @BeforeEach
    void setUp() throws Exception {
        SysUser user = new SysUser();
        user.setId(10L);
        user.setUsername("alice");
        user.setRole(SysUser.ROLE_USER);
        user.setStatus(1);
        when(users.findById(10L)).thenReturn(Optional.of(user));
        when(ws.getId()).thenReturn("ai-session");
        when(ws.isOpen()).thenReturn(true);
        when(shell.out()).thenReturn((OutputStream) remoteIn);
        when(config.get(TerminalAiService.KEY_ENABLED)).thenReturn("true");
        when(config.get(TerminalAiService.KEY_PREFIX)).thenReturn("@ai");
        when(config.get(TerminalAiService.KEY_RISK)).thenReturn(null);

        handler = new TerminalWebSocketHandler(hosts, ssh, audit, new CommandGuard(), grants,
            config, users, new TerminalAiService(config, llm), new TerminalBlocklistService(config));
        session = new TerminalWebSocketHandler.ShellSession(1L, 10L, "alice", ws, "web", "127.0.0.1",
            80, 24, "interactive");
        session.shell = shell;
        // 跳过权限复检的节流，直接进 AI 分支
        session.lastAccessCheck = System.currentTimeMillis();
    }

    private String remoteInText() {
        return remoteIn.toString(StandardCharsets.UTF_8);
    }

    private void awaitRemoteIn() throws Exception {
        for (int i = 0; i < 100 && !remoteInText().contains("du -ah"); i++) {
            Thread.sleep(20);
        }
    }

    @Test
    void generatedCommandIsFilledInButNeverExecuted() throws Exception {
        when(llm.chat(any())).thenReturn("du -ah / | sort -rh | head -n 10");

        handler.handleRawInput(session, "\r", PROMPT_LINE);
        awaitRemoteIn();

        String written = remoteInText();
        // 先 Ctrl+U 清掉用户敲的那行，再把命令填进去；绝不能带回车
        assertEquals("\u0015du -ah / | sort -rh | head -n 10", written);
    }

    @Test
    void riskyGeneratedCommandIsBlockedAndNothingIsFilled() throws Exception {
        when(llm.chat(any())).thenReturn("rm -rf /var/log");

        handler.handleRawInput(session, "\r", PROMPT_LINE);

        for (int i = 0; i < 100 && !remoteInText().contains("\u0015"); i++) {
            Thread.sleep(20);
        }
        Thread.sleep(200);
        assertEquals("\u0015", remoteInText());
    }

    @Test
    void enterIsSwallowedSoRemoteShellNeverRunsThePromptLine() throws Exception {
        when(llm.chat(any())).thenReturn("df -h");

        handler.handleRawInput(session, "\r", PROMPT_LINE);

        assertFalse(remoteInText().contains("\r"), "回车不能被转给远端");
        assertFalse(remoteInText().contains("@ai"), "用户敲的整行也不该以原文发出去");
    }

    @Test
    void interactivePtyIsNotClaimedAsLineFiltered() throws Exception {
        when(config.get("terminal.blocked_commands")).thenReturn("sensitive-delete");
        handler.handleRawInput(session, "sensitive-delete\r", "root@debian:~# sensitive-delete");
        assertEquals("sensitive-delete\r", remoteInText());
    }

    @Test
    void ordinaryCommandStillGoesThroughUntouched() throws Exception {
        handler.handleRawInput(session, "l", "root@debian:~# l");
        handler.handleRawInput(session, "s", "root@debian:~# ls");
        handler.handleRawInput(session, "\r", "root@debian:~# ls");

        assertEquals("ls\r", remoteInText());
        verifyNoInteractions(llm);
    }
}
