package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.memory.UserMemoryService;
import com.aiops.memory.UserMemory;
import com.aiops.repo.UserRepositories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 让模型主动保存一条长期偏好。
 *
 * <p>只存「环境特征 / 表达偏好 / 操作习惯」这类可长期复用的信息；
 * 密码、密钥、令牌和一次性事实一律拒绝。相似条目由服务层合并，不会重复堆积。
 */
@Component
public class SaveMemoryTool implements AgentTool {

    public static final String NAME = "save_memory";

    private final UserMemoryService userMemory;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.memory.MemoryScopeService scopes;

    public SaveMemoryTool(UserMemoryService userMemory, UserRepositories.UserRepo userRepo) {
        this.userMemory = userMemory;
        this.userRepo = userRepo;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "保存长期记忆：个人版保存用户偏好；团队版只有当前运维组的组长可以保存团队规范。只保存环境特征、表达偏好、操作习惯；"
            + "不要保存密码/密钥/令牌、一次性事实或具体故障细节。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "content", Map.of(
                "type", "string",
                "description", "要记住的一句话，不超过 200 字，例如「主要管理单机 Debian + Docker，无 K8s」"),
            "category", Map.of(
                "type", "string",
                "enum", List.of("ENV", "STYLE", "HABIT"),
                "description", "ENV=环境 / STYLE=表达偏好 / HABIT=操作习惯；留空按 HABIT")
        );
    }

    @Override
    public List<String> requiredParams() {
        return List.of("content");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        String content = ToolContext.str(args, "content");
        if (content == null || content.isBlank()) {
            return "记忆内容不能为空。";
        }
        String rejected = com.aiops.memory.MemoryContent.rejection(content);
        if (rejected != null) return rejected;
        if (ctx == null) {
            return "当前没有用户上下文，无法保存记忆。";
        }
        var user = userRepo.findByUsername(ctx.operator()).orElse(null);
        if (user == null) {
            return "当前登录状态已失效，无法保存记忆。";
        }
        try {
            if (scopes != null) {
                var scope = scopes.forAgent(ctx.operator(), ctx.defaultHostId(), ctx.hostScope(), ctx.sessionId())
                    .orElseThrow(() -> new com.aiops.common.BizException(403, "当前没有可维护的运维组记忆"));
                scopes.requireManagement(user, scope.teamId());
                Long singleHost = ctx.hostScope() == null ? ctx.defaultHostId() : null;
                if (singleHost == null && UserMemory.CATEGORY_ENV.equalsIgnoreCase(ToolContext.str(args, "category"))) {
                    return "请先选择具体主机，再保存这台主机的环境。";
                }
                return userMemory.saveForScope(scope, content, ToolContext.str(args, "category"), singleHost);
            }
            return userMemory.saveManual(user.getId(), content,
                ToolContext.str(args, "category"));
        } catch (RuntimeException e) {
            return "保存记忆失败：" + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }
}
