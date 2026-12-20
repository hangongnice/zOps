package com.aiops.agent.tool;

import com.aiops.release.WebsiteClusterDirectory;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** 查询多主机静态网站集群入口、线上版本与各节点验收状态（严格只读）。 */
@Component
public class GetWebsiteClusterStatusTool implements AgentTool {
    public static final String NAME = "get_website_cluster_status";

    private final WebsiteClusterDirectory directory;
    private final UserRepositories.UserRepo userRepo;

    public GetWebsiteClusterStatusTool(WebsiteClusterDirectory directory, UserRepositories.UserRepo userRepo) {
        this.directory = directory;
        this.userRepo = userRepo;
    }

    @Override public String name() { return NAME; }

    @Override
    public String description() {
        return """
            查询当前账号有权访问的多主机网站集群状态，包括入口主机、监听端口、域名、当前生效版本、目标版本以及每个节点的回源验收结果。
            用户询问"网站集群状态怎么样""静态网站节点是否健康""入口指向哪个版本"时调用此工具。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "projectName", Map.of("type", "string", "description", "可选：按项目名称关键词筛选")
        );
    }

    @Override public List<String> requiredParams() { return List.of(); }
    @Override public boolean readOnly() { return true; }

    @Override
    public String guardKey(Map<String, Object> args) {
        return NAME + "::" + ToolContext.str(args, "projectName");
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.operator().isBlank()) {
            return "无法识别当前操作者身份，无法查询网站集群状态。";
        }
        SysUser user = userRepo.findByUsername(ctx.operator()).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return "当前账号不可用，无法查询网站集群状态。";
        }
        String keyword = ToolContext.str(args, "projectName");
        String filter = keyword == null ? "" : keyword.trim().toLowerCase();

        var dir = directory.list(user);
        var sites = dir.sites().stream()
            .filter(s -> ctx.hostScope() == null || ctx.hostScope().contains(s.site().gatewayHostId()))
            .filter(s -> filter.isEmpty()
                || (s.projectName() != null && s.projectName().toLowerCase().contains(filter))
                || (s.site().groupName() != null && s.site().groupName().toLowerCase().contains(filter)))
            .toList();

        if (sites.isEmpty()) {
            return "当前没有符合条件的网站集群记录。";
        }

        StringBuilder sb = new StringBuilder("共查询到 ").append(sites.size()).append(" 个网站集群：\n\n");
        for (var item : sites.stream().limit(10).toList()) {
            var s = item.site();
            String entry = (s.domain() != null && !s.domain().isBlank() ? s.domain() : s.gatewayAddress())
                + ":" + s.listenPort();
            sb.append("- 集群「").append(s.groupName()).append("」 / 项目「").append(item.projectName()).append("」\n");
            sb.append("  入口：").append(entry).append("（入口主机 ").append(s.gatewayName())
              .append(" hostId=").append(s.gatewayHostId()).append("）\n");
            sb.append("  状态：").append(s.status())
              .append(" | 生效版本：").append(item.activeVersion() == null ? "未上线" : item.activeVersion())
              .append(" | 目标版本：").append(item.requestedVersion() == null ? "-" : item.requestedVersion()).append('\n');
            if (s.detail() != null && !s.detail().isBlank()) {
                sb.append("  摘要：").append(s.detail()).append('\n');
            }
            for (var n : s.nodes()) {
                sb.append("  · 节点 ").append(n.hostName()).append(" (hostId=").append(n.hostId())
                  .append(")：[").append(n.status()).append("] ")
                  .append(n.detail() == null ? "" : n.detail()).append('\n');
            }
        }
        return sb.toString();
    }
}
