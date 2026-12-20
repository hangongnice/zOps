package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.memory.FaultMemory;
import com.aiops.memory.FaultMemoryService;
import com.aiops.memory.UserMemory;
import com.aiops.memory.UserMemoryService;
import com.aiops.repo.UserRepositories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 检索长期记忆：当前用户启用的偏好 + 历史相似故障案例。
 *
 * <p>记忆库在每轮对话开始时会自动注入一次；这个工具用于模型在对话中途
 * 想更具体地回忆某个主题时主动检索（例如用户问「我之前说过什么偏好」）。
 */
@Component
public class SearchMemoryTool implements AgentTool {

    public static final String NAME = "search_memory";

    private static final int MAX_PREFS = 10;

    private final UserMemoryService userMemory;
    private final FaultMemoryService faultMemory;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.memory.MemoryScopeService scopes;

    public SearchMemoryTool(UserMemoryService userMemory, FaultMemoryService faultMemory,
                            UserRepositories.UserRepo userRepo) {
        this.userMemory = userMemory;
        this.faultMemory = faultMemory;
        this.userRepo = userRepo;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "检索长期记忆：个人版的用户偏好，或当前运维组的团队规范和已验证故障经验。"
            + "需要回忆操作规范、用户习惯或参考相似案例时先查一下。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "query", Map.of(
                "type", "string",
                "description", "检索关键词，例如「磁盘告警」「回答偏好」；留空则返回最近的用户偏好")
        );
    }

    @Override
    public List<String> requiredParams() {
        return List.of();
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        String query = ToolContext.str(args, "query");
        StringBuilder sb = new StringBuilder("以下是记忆库检索结果（仅供参考，必须结合当前主机重新验证）：\n");
        boolean any = false;
        var scope = scopes == null || ctx == null ? null
            : scopes.forAgent(ctx.operator(), ctx.defaultHostId(), ctx.hostScope(), ctx.sessionId()).orElse(null);
        if (scopes != null && scope == null) return "当前诊断没有可用的记忆范围，请选择本组主机或默认运维组。";

        try {
            var user = ctx == null ? null
                : userRepo.findByUsername(ctx.operator()).orElse(null);
            if (user != null) {
                List<UserMemory> prefs = scope == null ? userMemory.search(user.getId(), query, MAX_PREFS)
                    : userMemory.searchForScope(scope, query, MAX_PREFS, ctx.hostScope() == null ? ctx.defaultHostId() : null);
                if (!prefs.isEmpty()) {
                    any = true;
                    sb.append(scope != null && scope.shared() ? "\n[团队规范]\n" : "\n[用户偏好]\n");
                    for (UserMemory m : prefs) {
                        sb.append("- ").append(m.getContent()).append('\n');
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 记忆检索失败不能影响诊断主流程
        }

        try {
            if (query != null && !query.isBlank()) {
                if (scopes != null) {
                    String recalled = faultMemory.renderForSession(query, ctx.operator(), ctx.sessionId(), ctx.defaultHostId());
                    if (!recalled.isBlank()) { any = true; sb.append('\n').append(recalled); }
                } else {
                Long ownerId = ctx == null ? null
                    : userRepo.findByUsername(ctx.operator()).map(com.aiops.user.SysUser::getId).orElse(null);
                List<FaultMemory> hits = scope == null ? faultMemory.search(query, ownerId)
                    : faultMemory.searchForScope(query, scope);
                if (!hits.isEmpty()) {
                    any = true;
                    sb.append(scope != null && scope.shared() ? "\n[本运维组的共享故障经验]\n" : "\n[你过去遇到的类似故障]\n");
                    for (FaultMemory m : hits) {
                        sb.append("症状：").append(oneLine(m.getSymptom())).append('\n');
                        sb.append("根因：").append(oneLine(m.getRootCause())).append('\n');
                        if (m.getFixCommand() != null && !m.getFixCommand().isBlank()) {
                            sb.append("曾用修复：").append(oneLine(m.getFixCommand())).append('\n');
                        }
                        if (m.getVerifyCommand() != null && !m.getVerifyCommand().isBlank()) {
                            sb.append("复查方式：").append(oneLine(m.getVerifyCommand())).append('\n');
                        }
                        sb.append('\n');
                    }
                }
                }
            }
        } catch (RuntimeException ignored) {
        }

        if (!any) {
            return "记忆库里没有找到相关内容。";
        }
        return sb.toString().trim();
    }

    private static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }
}
