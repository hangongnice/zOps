package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import com.aiops.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 智能体团队名片查询：给前端展示"有哪些专家可用"。 */
@RestController
@RequestMapping("/api/agent/panel")
public class PanelController {

    private final AgentRoleRegistry registry;

    public PanelController(AgentRoleRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/roles")
    public ApiResponse<List<Map<String, Object>>> roles() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TaskMode mode : List.of(TaskMode.DIAGNOSE, TaskMode.DEPLOY)) {
            for (AgentRole r : registry.forTask(mode)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("key", r.key());
                m.put("name", r.name());
                m.put("description", r.description());
                m.put("taskMode", mode.wire());
                m.put("canLead", r.canExecute());
                m.put("color", r.color());
                // 配置细节：让用户能看到每个专家"到底怎么想的"
                m.put("model", r.model());
                m.put("maxTurns", r.maxTurns());
                m.put("tools", r.tools());
                m.put("disallowedTools", r.disallowedTools());
                m.put("prompt", r.prompt());
                out.add(m);
            }
        }
        return ApiResponse.ok(out);
    }
}
