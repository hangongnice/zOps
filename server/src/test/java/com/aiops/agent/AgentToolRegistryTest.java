package com.aiops.agent;

import com.aiops.agent.tool.*;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.CommandAudit;
import com.aiops.llm.LlmConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentToolRegistryTest {
    private final LlmConfigService config = mock(LlmConfigService.class);
    private final ToolContext main = new ToolContext("alice", 1L);
    private static final List<String> ORDER = List.of(
        "list_hosts", "list_active_alerts", "get_host_metrics", "list_releases",
        "get_website_cluster_status", "list_pending_approvals", "exec_command",
        "exec_on_multiple_hosts", "library_script", "web_search", "spawn_subagents",
        "search_memory", "save_memory", "list_attachments", "read_attachment", "search_attachment");

    private record Plugin(String name, int order) implements AgentTool {
        Plugin(String name) { this(name, 100); }
        public String description() { return name; }
        public Map<String, Object> parameters() { return Map.of(); }
        public List<String> requiredParams() { return List.of(); }
        public boolean readOnly() { return true; }
        public String execute(Map<String, Object> args, ToolContext ctx) { return "ok"; }
    }

    @Test void springDiscoversPluginsAndAttachmentToolsWithoutFacadeSetters() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(LlmConfigService.class, () -> config);
            context.registerBean("zeta", AgentTool.class, () -> new Plugin("zeta"));
            context.registerBean("alpha", AgentTool.class, () -> new Plugin("alpha", 1));
            context.registerBean(AttachmentTools.class, () -> new AttachmentTools(null, null, null));
            context.register(AgentToolRegistry.class);
            context.refresh();
            var resolved = context.getBean(AgentToolRegistry.class).resolve(main);
            assertEquals(List.of("alpha", "list_attachments", "read_attachment", "search_attachment", "zeta"),
                List.copyOf(resolved.keySet()));
            assertThrows(UnsupportedOperationException.class, () -> resolved.clear());
        }
    }

    @Test void historicalOrderIsStableRegardlessOfDiscoveryOrder() {
        when(config.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(config.subagentsEnabled()).thenReturn(true);
        List<AgentTool> tools = new ArrayList<>(ORDER.stream().map(Plugin::new).toList());
        Collections.reverse(tools);
        var registry = AgentToolRegistry.of(config, tools);
        assertEquals(ORDER, List.copyOf(registry.resolve(main.withSession(7L, true)).keySet()));
    }

    @Test void explicitOrderAndNameTieBreakMakeUnknownPluginsDeterministic() {
        var registry = AgentToolRegistry.of(config, List.of(
            new Plugin("zeta", 2), new Plugin("beta", 2), new Plugin("alpha", 1)));
        assertEquals(List.of("alpha", "beta", "zeta"), List.copyOf(registry.resolve(main).keySet()));
    }

    @Test void supportsFiltersModeAndContextWhileMaterialAlwaysHasNoTools() {
        AgentTool deployOnly = new AgentTool() {
            public String name() { return "deploy_only"; }
            public String description() { return "deploy_only"; }
            public Map<String, Object> parameters() { return Map.of(); }
            public List<String> requiredParams() { return List.of(); }
            public boolean readOnly() { return false; }
            public boolean supports(TaskMode mode, ToolContext ctx) {
                return mode == TaskMode.MATERIAL || mode == TaskMode.DEPLOY && ctx.sessionId() != null;
            }
            public String execute(Map<String, Object> args, ToolContext ctx) { return "ok"; }
        };
        var registry = AgentToolRegistry.of(config, List.of(new Plugin("normal"), deployOnly));
        assertEquals(List.of("normal"), List.copyOf(registry.resolve(main).keySet()));
        var deploy = new ToolContext("alice", 1L, null, TaskMode.DEPLOY);
        assertFalse(registry.resolve(deploy).containsKey("deploy_only"));
        assertTrue(registry.resolve(deploy.withSessionId(1L)).containsKey("deploy_only"));
        assertTrue(registry.resolve(new ToolContext("alice", 1L, null, TaskMode.MATERIAL)).isEmpty());
        assertFalse(new Plugin("normal").supports(TaskMode.MATERIAL, main));
    }

    @Test void webSearchGateIsReevaluatedOnEveryResolution() {
        var registry = AgentToolRegistry.of(config, List.of(new Plugin("web_search")));
        assertTrue(registry.resolve(main).isEmpty());
        when(config.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        assertTrue(registry.resolve(main).containsKey("web_search"));
        when(config.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(false);
        assertTrue(registry.resolve(main).isEmpty());
    }

    @Test void spawnRequiresExpertSessionEnabledSettingAndAllowedDepth() {
        var registry = AgentToolRegistry.of(config, List.of(new Plugin("spawn_subagents")));
        var expert = main.withSession(7L, true);
        assertTrue(registry.resolve(expert).isEmpty());
        when(config.subagentsEnabled()).thenReturn(true);
        assertTrue(registry.resolve(main).isEmpty());
        assertTrue(registry.resolve(null).isEmpty());
        assertTrue(registry.resolve(expert).containsKey("spawn_subagents"));
        assertTrue(registry.resolve(expert.asSubagent("child", 4)).isEmpty());
        when(config.subagentsDepth()).thenReturn(1);
        assertTrue(registry.resolve(expert.asSubagent("child", 4)).containsKey("spawn_subagents"));
        assertTrue(registry.resolve(expert.asSubagent("child", 4).asSubagent("grandchild", 4)).isEmpty());
    }

    @Test void memorySaveRequiresAttendedNonConsultationMainAgent() {
        var registry = AgentToolRegistry.of(config,
            List.of(new Plugin("save_memory"), new Plugin("search_memory")));
        assertTrue(registry.resolve(main).containsKey("save_memory"));
        List<ToolContext> readonly = new ArrayList<>();
        readonly.add(null);
        readonly.add(main.asSubagent("child", 4));
        readonly.add(new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE, true, CommandAudit.SOURCE_AGENT));
        readonly.add(new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE, false, CommandAudit.SOURCE_INSPECT));
        for (var ctx : readonly) {
            assertFalse(registry.resolve(ctx).containsKey("save_memory"));
            assertTrue(registry.resolve(ctx).containsKey("search_memory"));
        }
    }

    @Test void optionalAttachmentsAndExecLookupWorkWithToolSubsets() {
        var exec = new ExecCommandTool(null, null, null, null, null, null);
        var registry = AgentToolRegistry.of(config, List.of(exec));
        assertSame(exec, registry.execCommandTool());
        var withAttachments = registry.withAttachments(new AttachmentTools(null, null, null));
        assertEquals(List.of("exec_command", "list_attachments", "read_attachment", "search_attachment"),
            List.copyOf(withAttachments.resolve(main).keySet()));
        assertEquals(1, registry.resolve(main).size());
        assertEquals(1, withAttachments.withAttachments(null).resolve(main).size());
        assertThrows(IllegalStateException.class, () -> AgentToolRegistry.of(config, List.of()).execCommandTool());
    }

    @Test void duplicateNamesFailRatherThanSilentlyReplacingAPlugin() {
        var registry = AgentToolRegistry.of(config, List.of(new Plugin("same"), new Plugin("same")));
        assertThrows(IllegalStateException.class, () -> registry.resolve(main));
    }
}

@SpringBootTest
@ActiveProfiles("test")
class AgentToolRegistrySpringContextTest {
    @Autowired AgentLoop loop;
    @Autowired AgentToolRegistry registry;
    @Autowired ExecCommandTool exec;
    @Autowired SpawnSubagentsTool spawn;
    @Autowired AgentSubagentRunner subagentRunner;

    @Test void fullApplicationContextResolvesTheSubagentProviderCycle() {
        assertNotNull(loop);
        assertNotNull(spawn);
        assertNotNull(subagentRunner);
        assertSame(exec, registry.execCommandTool());
        var tools = registry.resolve(new ToolContext("alice", 1L));
        assertTrue(tools.containsKey("list_hosts"));
        assertTrue(tools.containsKey("search_memory"));
        assertTrue(tools.containsKey("save_memory"));
        assertTrue(tools.containsKey(AttachmentTools.LIST));
        assertTrue(tools.containsKey(AttachmentTools.READ));
        assertTrue(tools.containsKey(AttachmentTools.SEARCH));
    }
}

