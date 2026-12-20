package com.aiops.agent;

import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 结论超时后的自动选择：
 * 推荐项优先；没有推荐项才问模型；模型判断不了就继续等用户。
 */
@ExtendWith(MockitoExtension.class)
class AutoChooserTest {

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock TaskExecutor orchestrator;
    @Mock AppProperties.Agent props;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock AuthInterceptor streamTickets;
    @Mock HostService hostService;
    @Mock SystemConfigService config;
    @Mock LlmClient llm;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, orchestrator, props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo, streamTickets, config, llm,
            null, runs, streams);
    }

    @Test
    void recommendWinsWithoutCallingModel() {
        String chosen = controller.choose("磁盘满了", List.of("直接清理", "先备份再清理"), "先备份再清理");

        assertEquals("先备份再清理", chosen);
        verifyNoInteractions(llm);
    }

    @Test
    void modelPicksAnOptionWhenNoRecommendation() {
        when(llm.chat(anyList())).thenReturn("先备份再清理");

        String chosen = controller.choose("磁盘满了", List.of("直接清理", "先备份再清理"), "");

        assertEquals("先备份再清理", chosen);
    }

    @Test
    void unknownMeansKeepWaiting() {
        when(llm.chat(anyList())).thenReturn("UNKNOWN");

        assertNull(controller.choose("磁盘满了", List.of("直接清理", "先备份再清理"), ""));
    }

    @Test
    void modelFailureMeansKeepWaiting() {
        when(llm.chat(anyList())).thenThrow(new RuntimeException("上游超时"));

        assertNull(controller.choose("磁盘满了", List.of("直接清理", "先备份再清理"), ""));
    }

    @Test
    void freeformAnswerIsIgnored() {
        when(llm.chat(anyList())).thenReturn("我觉得先备份再清理更稳妥，因为……");

        assertNull(controller.choose("磁盘满了", List.of("直接清理", "先备份再清理"), ""));
    }

    @Test
    void singleOptionNeedsNoModel() {
        assertEquals("唯一方案", controller.choose("背景", List.of("唯一方案"), ""));
        verifyNoInteractions(llm);
    }

    @Test
    void emptyOptionsReturnNull() {
        assertNull(controller.choose("背景", List.of(), "推荐"));
    }
}
