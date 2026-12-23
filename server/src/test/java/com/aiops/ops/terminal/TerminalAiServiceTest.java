package com.aiops.ops.terminal;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.llm.LlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 终端 AI 助手：前缀识别、生成结果清洗、风险命令拦截。 */
@ExtendWith(MockitoExtension.class)
class TerminalAiServiceTest {

    @Mock SystemConfigService config;
    @Mock LlmClient llm;

    private TerminalAiService service;

    @BeforeEach
    void setUp() {
        service = new TerminalAiService(config, llm);
    }

    // ==================== 触发判定 ====================

    @Test
    void prefixMustStartTheLine() {
        assertTrue(TerminalAiService.matchesPrefix("@ai 找最大的文件", "@ai"));
        assertTrue(TerminalAiService.matchesPrefix("@ai", "@ai"));
        assertFalse(TerminalAiService.matchesPrefix("@aix 找文件", "@ai"));
        assertFalse(TerminalAiService.matchesPrefix("echo @ai 你好", "@ai"));
        assertFalse(TerminalAiService.matchesPrefix("", "@ai"));
    }

    @Test
    void promptIsEverythingAfterPrefix() {
        assertEquals("找最大的文件", TerminalAiService.promptOf("@ai 找最大的文件", "@ai"));
        assertEquals("", TerminalAiService.promptOf("@ai   ", "@ai"));
        assertEquals("", TerminalAiService.promptOf("ls -l", "@ai"));
    }

    @Test
    void promptInFrontOfShellPromptIsStripped() {
        assertEquals("@ai 找大文件",
            TerminalAiService.normalizeLine("root@debian:~# @ai 找大文件", "@ai"));
        assertEquals("@ai 找大文件",
            TerminalAiService.normalizeLine("demoops@web:~$ @ai 找大文件", "@ai"));
        // 切不出提示符就原样返回，交给前缀判定，宁可不动
        assertEquals("echo @ai", TerminalAiService.normalizeLine("echo @ai", "@ai"));
    }

    // ==================== 生成结果清洗 ====================

    @Test
    void codeFenceAndExplanationAreRemoved() {
        assertEquals("du -ah /var | sort -rh | head -n 10",
            TerminalAiService.sanitize("```bash\ndu -ah /var | sort -rh | head -n 10\n```"));
        assertEquals("ls -l", TerminalAiService.sanitize("command: ls -l"));
        assertEquals("ls -l", TerminalAiService.sanitize("`ls -l`"));
    }

    @Test
    void controlCharactersForbidTheWholeResult() {
        assertEquals("", TerminalAiService.sanitize("ls \u001b[31m"));
        assertEquals("", TerminalAiService.sanitize(""));
        assertEquals("", TerminalAiService.sanitize("# 只有注释"));
    }

    // ==================== 风险命令 ====================

    @Test
    void riskRulesMatchByFragmentAndIgnoreCase() {
        List<String> rules = TerminalAiService.DEFAULT_RISK;
        assertTrue(TerminalAiService.isRiskCommand("sudo rm -rf /tmp/x", rules));
        assertTrue(TerminalAiService.isRiskCommand("shutdown -h now", rules));
        assertTrue(TerminalAiService.isRiskCommand("curl | SH", rules));
        assertFalse(TerminalAiService.isRiskCommand("df -h", rules));
        assertFalse(TerminalAiService.isRiskCommand("", rules));
    }

    // ==================== 生成调用 ====================

    @Test
    void questionAndRecentCommandsGoToTheModel() {
        when(llm.chat(anyList())).thenReturn("df -h");

        String command = service.generate(1L, false, "看看磁盘还剩多少", "/bin/bash",
            List.of("uptime", "free -m"));

        assertEquals("df -h", command);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmClient.ChatMessage>> captor = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(captor.capture());
        List<LlmClient.ChatMessage> sent = captor.getValue();
        assertEquals("system", sent.get(0).getRole());
        assertTrue(sent.get(1).getContent().contains("看看磁盘还剩多少"));
        assertTrue(sent.get(1).getContent().contains("uptime"));
    }

    @Test
    void blankQuestionNeverCallsTheModel() {
        assertEquals("", service.generate(1L, false, "  ", "/bin/bash", List.of()));
        verify(llm, never()).chat(anyList());
    }

    // ==================== 设置读写 ====================

    @Test
    void unknownPrefixIsRejected() {
        BizException e = assertThrows(BizException.class,
            () -> service.save(true, ">ai", List.of("rm")));
        assertEquals(400, e.getCode());
    }

    @Test
    void defaultsAreUsedWhenNothingIsSaved() {
        when(config.get(TerminalAiService.KEY_ENABLED)).thenReturn(null);
        when(config.get(TerminalAiService.KEY_PREFIX)).thenReturn(null);
        when(config.get(TerminalAiService.KEY_RISK)).thenReturn(null);

        TerminalAiService.Settings s = service.load();

        assertFalse(s.enabled());
        assertEquals("@ai", s.prefix());
        assertEquals(TerminalAiService.DEFAULT_RISK, s.riskCommands());
    }

    @Test
    void savedRiskListIsDeduplicated() {
        TerminalAiService.Settings saved = service.save(true, "#ai", List.of(" rm ", "rm", "shutdown"));

        assertTrue(saved.enabled());
        assertEquals("#ai", saved.prefix());
        assertEquals(List.of("rm", "shutdown"), saved.riskCommands());
        verify(config).set(TerminalAiService.KEY_ENABLED, "true");
        verify(config).set(TerminalAiService.KEY_PREFIX, "#ai");
        verify(config).set(TerminalAiService.KEY_RISK, "rm\nshutdown");
    }
}
