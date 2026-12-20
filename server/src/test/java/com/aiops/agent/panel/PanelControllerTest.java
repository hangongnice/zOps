package com.aiops.agent.panel;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PanelControllerTest {

    @Test
    void listsAllRolesWithFullDetails() {
        PanelController controller = new PanelController(new AgentRoleRegistry());

        List<Map<String, Object>> roles = controller.roles().getData();

        assertEquals(44, roles.size(), "31 个排查方向 + 13 个部署方向");
        for (Map<String, Object> r : roles) {
            assertTrue(r.containsKey("key"));
            assertTrue(r.containsKey("name"));
            assertTrue(r.containsKey("description"));
            assertTrue(r.containsKey("taskMode"));
            assertTrue(r.containsKey("color"));
            // 设置细节：前端要能展示"这个专家到底怎么想的"
            assertTrue(r.containsKey("model"));
            assertTrue(r.containsKey("maxTurns"));
            assertTrue(r.containsKey("tools"));
            assertTrue(r.containsKey("disallowedTools"));
            assertTrue(r.containsKey("prompt"));
            assertFalse(String.valueOf(r.get("prompt")).isBlank());
            assertFalse(String.valueOf(r.get("maxTurns")).equals("0"));
        }
    }

    @Test
    void bothTaskModesArePresent() {
        PanelController controller = new PanelController(new AgentRoleRegistry());
        List<Map<String, Object>> roles = controller.roles().getData();
        assertTrue(roles.stream().anyMatch(r -> "DIAGNOSE".equals(r.get("taskMode"))));
        assertTrue(roles.stream().anyMatch(r -> "DEPLOY".equals(r.get("taskMode"))));
    }
}
