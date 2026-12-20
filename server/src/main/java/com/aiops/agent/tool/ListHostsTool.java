package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
/** 列出系统里已接入的主机，让 AI 知道能操作哪些机器。 */
@Component
public class ListHostsTool implements AgentTool {
    public static final String NAME = "list_hosts";
    private static final int MAX_LISTED = 20;
    private final HostService hostService;
    public ListHostsTool(HostService hostService) {
        this.hostService = hostService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
            列出当前系统里已接入的所有 Linux 主机（名称、IP、端口、登录用户、系统版本）。
            当你不知道用户指的是哪台机器、或者需要确认有哪些机器可操作时，先调用这个。
            用户说"所有机器""每台机器"时，也先调它拿到清单。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of();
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
        // 普通用户只看自己添加的主机，避免 list_hosts 把全平台资产清单交出去。
        List<Host> hosts = hostService.listVisible(ctx == null ? null : ctx.operator());
        // 选了业务对象时，连清单也只给对象内的主机，避免 AI 把范围外的机器写进回答。
        if (ctx != null && ctx.hostScope() != null) {
            hosts.removeIf(h -> !ctx.hostScope().contains(h.getId()));
        }
        if (hosts.isEmpty()) {
            return ctx != null && ctx.hostScope() != null
                ? "当前资源对象里没有可操作的主机。请提示用户先到「资源对象」里添加主机。"
                : "系统里还没有接入任何主机。请提示用户到「主机管理」页面添加。";
        }

        Long currentId = ctx == null ? null : ctx.defaultHostId();

        List<Host> toShow = hosts;
        boolean truncated = false;
        if (hosts.size() > MAX_LISTED) {
            toShow = new ArrayList<>(hosts.subList(0, MAX_LISTED));
            if (currentId != null) {
                boolean alreadyIn = false;
                for (Host h : toShow) {
                    if (currentId.equals(h.getId())) {
                        alreadyIn = true;
                        break;
                    }
                }
                if (!alreadyIn) {
                    for (Host h : hosts) {
                        if (currentId.equals(h.getId())) {
                            toShow.set(toShow.size() - 1, h);
                            break;
                        }
                    }
                }
            }
            truncated = true;
        }

        StringBuilder sb = new StringBuilder("已接入 " + hosts.size() + " 台主机");
        sb.append(truncated ? "，以下列出 " + toShow.size() + " 台：\n\n" : "：\n\n");

        for (Host h : toShow) {
            boolean isCurrent = currentId != null && currentId.equals(h.getId());
            sb.append(isCurrent ? "▶ " : "  ");
            sb.append("hostId: ").append(h.getId()).append('\n');
            sb.append("    名称: ").append(h.getName());

            if (isCurrent) {
                sb.append("   ← 用户当前正在操作的机器");
            }
            sb.append('\n');
            sb.append("    地址: ").append(h.getHost()).append(':').append(h.getPort()).append('\n');
            sb.append("    登录用户: ").append(h.getUsername()).append('\n');
            sb.append("    系统: ").append(h.getOsDesc() == null ? "未探测" : h.getOsDesc()).append('\n');
            if (h.getNote() != null && !h.getNote().isBlank()) {
                sb.append("    备注: ").append(h.getNote()).append('\n');
            }
            sb.append('\n');
        }

        if (truncated) {
            sb.append("（还有 ").append(hosts.size() - toShow.size())
              .append(" 台未列出。如果用户要找的机器不在上面，请让用户到「主机管理」页面确认。)\n\n");
        }

        sb.append("调用 exec_command 时用上面的 hostId 指定目标机器。");
        if (currentId != null) {
            sb.append("用户已选定 hostId=").append(currentId)
              .append("，除非用户明确要操作别的机器，否则就用这一台。");
        }
        return sb.toString();
    }
}
