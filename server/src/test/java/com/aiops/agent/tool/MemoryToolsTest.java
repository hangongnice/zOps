package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.memory.FaultMemory;
import com.aiops.memory.FaultMemoryService;
import com.aiops.memory.UserMemory;
import com.aiops.memory.UserMemoryService;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MemoryToolsTest {

    @Mock UserMemoryService userMemory;
    @Mock FaultMemoryService faultMemory;
    @Mock UserRepositories.UserRepo userRepo;

    private SearchMemoryTool searchTool;
    private SaveMemoryTool saveTool;
    private ToolContext ctx;

    @BeforeEach
    void setUp() {
        searchTool = new SearchMemoryTool(userMemory, faultMemory, userRepo);
        saveTool = new SaveMemoryTool(userMemory, userRepo);
        ctx = new ToolContext("alice", null);

        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("alice");
        lenient().when(userRepo.findByUsername("alice")).thenReturn(Optional.of(u));
    }

    @Test
    void saveMemory_rejectsSecretLikeContent() {
        String out = saveTool.execute(Map.of("content", "数据库密码是 abc123"), ctx);

        assertTrue(out.contains("敏感凭据"), out);
        verifyNoInteractions(userMemory);
    }

    @Test
    void saveMemory_storesPreferenceForCurrentUser() {
        when(userMemory.saveManual(eq(1L), eq("回答偏好先结论后细节"), any()))
            .thenReturn("已记住：回答偏好先结论后细节");

        String out = saveTool.execute(
            Map.of("content", "回答偏好先结论后细节", "category", "STYLE"), ctx);

        assertTrue(out.contains("已记住"), out);
        verify(userMemory).saveManual(1L, "回答偏好先结论后细节", "STYLE");
    }

    @Test
    void searchMemory_returnsPreferencesAndSimilarCases() {
        UserMemory pref = new UserMemory();
        pref.setContent("关注磁盘告警");
        when(userMemory.search(eq(1L), eq("磁盘"), anyInt())).thenReturn(List.of(pref));

        FaultMemory hit = new FaultMemory();
        hit.setSymptom("根分区写满");
        hit.setRootCause("日志未轮转");
        when(faultMemory.search("磁盘", 1L)).thenReturn(List.of(hit));

        String out = searchTool.execute(Map.of("query", "磁盘"), ctx);

        assertTrue(out.contains("关注磁盘告警"), out);
        assertTrue(out.contains("根分区写满"), out);
        assertTrue(out.contains("日志未轮转"), out);
    }

    @Test
    void searchMemory_blankQuery_skipsFaultSearch() {
        when(userMemory.search(eq(1L), any(), anyInt())).thenReturn(List.of());

        String out = searchTool.execute(Map.of(), ctx);

        assertTrue(out.contains("没有找到"), out);
        verify(faultMemory, never()).search(anyString());
    }
}
