package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRoleRegistryTest {

    private final AgentRoleRegistry registry = new AgentRoleRegistry();

    @Test
    void loadsAllRoles() {
        assertEquals(44, registry.size(), "31 个排查方向 + 13 个部署方向");
    }

    @Test
    void diagnoseAndDeployCounts() {
        assertEquals(31, registry.forTask(TaskMode.DIAGNOSE).size());
        assertEquals(13, registry.forTask(TaskMode.DEPLOY).size());
    }

    @Test
    void everyRoleIsReadOnly() {
        for (String key : registry.keys()) {
            AgentRole r = registry.byKey(key).orElseThrow();
            assertTrue(r.readOnlyOnly(), "名片 " + key + " 不能带执行类工具");
            assertEquals(List.of(AgentRole.TOOL_CHECK), r.tools());
        }
    }

    @Test
    void everyPromptHasFiveSections() {
        for (String key : registry.keys()) {
            String p = registry.byKey(key).orElseThrow().prompt();
            assertTrue(p.contains("你是谁"), key + " 缺少「你是谁」");
            assertTrue(p.contains("你负责什么"), key + " 缺少「你负责什么」");
            assertTrue(p.contains("你怎么判断"), key + " 缺少「你怎么判断」");
            assertTrue(p.contains("你不负责什么"), key + " 缺少「你不负责什么」");
            assertTrue(p.contains("你怎么输出"), key + " 缺少「你怎么输出」");
        }
    }

    @Test
    void keysAreStable() {
        assertTrue(registry.byKey("network").isPresent());
        assertTrue(registry.byKey("system").isPresent());
        assertTrue(registry.byKey("database").isPresent());
        assertTrue(registry.byKey("security").isPresent());
        assertTrue(registry.byKey("app").isPresent());
        assertTrue(registry.byKey("architect").isPresent());
        assertTrue(registry.byKey("deploy-security").isPresent());
        assertTrue(registry.byKey("deploy-ops").isPresent());
    }

    @Test
    void missingRoleReturnsEmpty() {
        assertTrue(registry.byKey("nope").isEmpty());
    }
}
