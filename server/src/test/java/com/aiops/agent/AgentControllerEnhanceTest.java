package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.llm.LlmClient;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「增强提示词」接口。
 *
 * <p>这个接口以前零测试覆盖，于是两个问题一直没人发现：
 * ① 输入没有任何长度兜底（正式对话接口有 100 万字符上限），可以绕过前端直接灌超长内容；
 * ② 模型返回空内容时，接口返回空串，界面只能笼统报「增强失败」。
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerEnhanceTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;
    @Mock SystemConfigService autoChooseConfig;
    @Mock LlmClient llm;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        AppProperties.Agent props = new AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo, new AuthInterceptor(null, null),
            autoChooseConfig, llm, null, runs, streams);

        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("alice");
        u.setRole(SysUser.ROLE_USER);
        u.setStatus(1);
        // 有些用例在查到用户之前就返回了（空输入、超长输入），用 lenient 避免多余桩报错
        lenient().when(userRepo.findByUsername("alice")).thenReturn(Optional.of(u));
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private AgentController.EnhanceRequest body(String text) {
        AgentController.EnhanceRequest r = new AgentController.EnhanceRequest();
        r.setText(text);
        return r;
    }

    // ==================== 正常路径 ====================

    @Test
    void enhanceReturnsRewrittenText() {
        when(llm.chat(anyList())).thenReturn("  请排查 web-01 磁盘占用过高的问题  ");

        var resp = controller.enhance(body("磁盘满了"), reqAs("alice"));

        assertEquals("请排查 web-01 磁盘占用过高的问题", resp.getData().get("text"));
    }

    @Test
    void enhanceSendsTheUserTextToTheModel() {
        when(llm.chat(anyList())).thenReturn("改写后的请求");

        controller.enhance(body("磁盘满了"), reqAs("alice"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmClient.ChatMessage>> captor =
            ArgumentCaptor.forClass(List.class);
        verify(llm).chat(captor.capture());

        List<LlmClient.ChatMessage> sent = captor.getValue();
        assertEquals(2, sent.size());
        assertEquals("system", sent.get(0).getRole());
        assertEquals("user", sent.get(1).getRole());
        assertEquals("磁盘满了", sent.get(1).getContent());
    }

    @Test
    void inspectionPolishPreservesCriteriaAndUsesNoTools() {
        var request = body("根分区超过 90% 就算异常");
        request.setScope("inspection");
        when(llm.chat(anyList())).thenReturn("检查根分区使用率，超过 90% 标记为异常。");

        var result = controller.enhance(request, reqAs("alice"));

        assertEquals("检查根分区使用率，超过 90% 标记为异常。", result.getData().get("text"));
        verify(llm).chat(org.mockito.ArgumentMatchers.argThat(messages ->
            messages.getFirst().getContent().contains("只读巡检")
                && messages.getFirst().getContent().contains("阈值")
                && messages.get(1).getContent().equals("根分区超过 90% 就算异常")));
    }

    // ==================== 输入校验 ====================

    @Test
    void blankTextIsRejectedWithoutCallingModel() {
        BizException e = assertThrows(BizException.class,
            () -> controller.enhance(body("   "), reqAs("alice")));

        assertEquals(400, e.getCode());
        verify(llm, never()).chat(anyList());
    }

    @Test
    void overlyLongTextIsRejectedWithoutCallingModel() {
        String tooLong = "磁".repeat(5000);

        BizException e = assertThrows(BizException.class,
            () -> controller.enhance(body(tooLong), reqAs("alice")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("过长"), "错误文案要说清是太长：" + e.getMessage());
        verify(llm, never()).chat(anyList());
    }

    @Test
    void unknownUserIsRejected() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, "ghost");
        when(userRepo.findByUsername("ghost")).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class,
            () -> controller.enhance(body("磁盘满了"), req));

        assertEquals(401, e.getCode());
        verify(llm, never()).chat(anyList());
    }

    // ==================== 模型侧异常 ====================

    @Test
    void modelFailureBecomesReadableBusinessError() {
        when(llm.chat(anyList())).thenThrow(new LlmClient.LlmException(
            LlmClient.LlmException.Kind.PERMANENT, "尚未选择模型"));

        BizException e = assertThrows(BizException.class,
            () -> controller.enhance(body("磁盘满了"), reqAs("alice")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().startsWith("增强失败："), e.getMessage());
    }

    @Test
    void emptyModelOutputIsReportedClearly() {
        when(llm.chat(anyList())).thenReturn("   ");

        BizException e = assertThrows(BizException.class,
            () -> controller.enhance(body("磁盘满了"), reqAs("alice")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("没有返回"), e.getMessage());
    }

    @Test
    void overlyLongModelOutputIsTruncated() {
        when(llm.chat(anyList())).thenReturn("长".repeat(9000));

        var resp = controller.enhance(body("磁盘满了"), reqAs("alice"));

        assertEquals(4000, resp.getData().get("text").toString().length());
    }
}
