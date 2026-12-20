package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.script.ScriptLibrary;
import com.aiops.script.ScriptLibraryService;
import com.aiops.ssh.CommandGuard;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LibraryScriptToolTest {
    @Test void usesSelectedRevisionAndExactSessionTargets() {
        var service = mock(ScriptLibraryService.class);
        var batch = mock(ExecOnMultipleHostsTool.class);
        var guard = mock(CommandGuard.class);
        var tool = new LibraryScriptTool(service,batch,guard);
        var script = mock(ScriptLibrary.class);
        when(service.require(4L, "ops")).thenReturn(script);
        when(script.getName()).thenReturn("磁盘检查");
        when(script.getScript()).thenReturn("df -h");
        when(script.getUpdatedAt()).thenReturn(Instant.EPOCH);
        var ctx = new ToolContext("ops",null,Set.of(8L,2L));
        assertThrows(BizException.class, () -> tool.execute(Map.of("action","check","id",4,"revision","old"),ctx));
        verifyNoInteractions(batch);
        var args = Map.<String,Object>of("hostIds",List.of(2L,8L),"command","df -h","purpose","脚本联查 · 磁盘检查");
        var pre = new ExecOnMultipleHostsTool.Pre(CommandGuard.GuardDecision.readOnly(),false,List.of(2L),"2");
        when(guard.check("df -h", CommandAudit.SOURCE_SCRIPT)).thenReturn(CommandGuard.GuardDecision.readOnly());
        when(batch.preCheck(args,ctx)).thenReturn(pre);
        when(batch.executeAuthorized(args,ctx,pre,null)).thenReturn(new ExecOnMultipleHostsTool.Result(false,null,"主机 2 · 成功"));
        String result = tool.execute(Map.of("action","check","id",4,"revision",Instant.EPOCH.toString(),"hostIds",List.of(99)),ctx);
        assertTrue(result.contains("未执行的主机编号：[8]"));
        assertTrue(result.contains("主机 2 · 成功"));
        assertFalse(new ToolContext("ops",2L).isHostAllowed(8L));
    }
}
