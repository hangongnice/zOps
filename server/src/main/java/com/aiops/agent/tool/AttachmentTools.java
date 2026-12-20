package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.attachment.AgentAttachment;
import com.aiops.attachment.AttachmentRepo;
import com.aiops.attachment.AttachmentService;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话附件的只读工具。
 *
 * <p>附件不再整段塞进提问：模型先看到附件清单，需要时再按页/按关键词读。
 * 这样 1GB 的文档也不会一次撑爆上下文。
 */
@Component
public class AttachmentTools {
    public static final String LIST = "list_attachments";
    public static final String READ = "read_attachment";
    public static final String SEARCH = "search_attachment";
    private static final int DEFAULT_READ = 4000;
    private static final int MAX_READ = 12000;

    private final AttachmentService service;
    private final AttachmentRepo repo;
    private final UserRepositories.UserRepo users;

    public AttachmentTools(AttachmentService service, AttachmentRepo repo,
                           UserRepositories.UserRepo users) {
        this.service = service;
        this.repo = repo;
        this.users = users;
    }

    public AgentTool list() {
        return new ListTool();
    }

    public AgentTool read() {
        return new ReadTool();
    }

    public AgentTool search() {
        return new SearchTool();
    }

    private long userId(ToolContext ctx) {
        SysUser u = users.findByUsername(ctx.operator()).orElse(null);
        if (u == null) {
            throw new BizException(403, "当前账号不存在，无法读取附件");
        }
        return u.getId();
    }

    private List<AgentAttachment> visible(ToolContext ctx) {
        long owner = userId(ctx);
        if (ctx.sessionId() != null) {
            return repo.findBySessionIdOrderByCreatedAtAsc(ctx.sessionId()).stream()
                .filter(a -> a.getOwnerId().equals(owner)).toList();
        }
        return repo.findByOwnerIdOrderByCreatedAtDesc(owner).stream().limit(50).toList();
    }

    private class ListTool implements AgentTool {
        @Override
        public String name() {
            return LIST;
        }

        @Override
        public String description() {
            return "列出本会话的附件（文件名、类型、页数、可读字数）。需要看内容时用 read_attachment 或 search_attachment。";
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
            List<AgentAttachment> list = visible(ctx);
            if (list.isEmpty()) {
                return "本会话没有附件。";
            }
            StringBuilder sb = new StringBuilder("本会话附件：\n");
            int i = 1;
            for (AgentAttachment a : list) {
                sb.append(i++).append(". [ID ").append(a.getId()).append("] ")
                    .append(a.getFileName()).append("（").append(a.getContentType())
                    .append("，").append(human(a.getSize())).append("）");
                if (AgentAttachment.PARSE_OK.equals(a.getParseStatus())) {
                    sb.append("，可读取：").append(a.getPageCount()).append(" 页，")
                        .append(a.getCharCount()).append(" 字符");
                } else {
                    sb.append("，").append(AttachmentService.parseHint(a.getParseStatus()));
                }
                sb.append('\n');
            }
            return sb.toString();
        }
    }

    private class ReadTool implements AgentTool {
        @Override
        public String name() {
            return READ;
        }

        @Override
        public String description() {
            return "读取附件的一段文字。返回本次读取的范围和总字符数；如果还有剩余，用更大的 offset 继续读。";
        }

        @Override
        public Map<String, Object> parameters() {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("attachmentId", Map.of("type", "integer", "description", "附件 ID"));
            props.put("offset", Map.of("type", "integer", "description", "从第几个字符开始，默认 0"));
            props.put("limit", Map.of("type", "integer", "description", "最多读多少字符，默认 4000，最大 12000"));
            return props;
        }

        @Override
        public List<String> requiredParams() {
            return List.of("attachmentId");
        }

        @Override
        public boolean readOnly() {
            return true;
        }

        @Override
        public String guardKey(Map<String, Object> args) {
            return name() + "::" + ToolContext.str(args, "attachmentId") + "::"
                + ToolContext.str(args, "offset");
        }

        @Override
        public String execute(Map<String, Object> args, ToolContext ctx) {
            long id = num(args, "attachmentId");
            if (id <= 0) {
                return "缺少 attachmentId，请先调用 list_attachments 查看附件 ID。";
            }
            int offset = (int) num(args, "offset");
            int limit = (int) num(args, "limit");
            try {
                AttachmentService.ReadResult r = service.read(userId(ctx), id,
                    Math.max(0, offset), limit <= 0 ? DEFAULT_READ : Math.min(limit, MAX_READ));
                StringBuilder sb = new StringBuilder();
                sb.append("【附件】").append(r.fileName())
                    .append("（共 ").append(r.pageCount()).append(" 页）\n");
                sb.append("位置 ").append(r.start()).append('-').append(r.end())
                    .append(" / 共 ").append(r.totalChars()).append(" 字符\n\n");
                sb.append(r.text());
                if (r.hasMore()) {
                    sb.append("\n\n（还有 ").append(r.totalChars() - r.end())
                        .append(" 字符未读；把 offset 设为 ").append(r.end()).append(" 可继续）");
                }
                return sb.toString();
            } catch (BizException e) {
                return "读不了这个附件：" + e.getMessage();
            }
        }
    }

    private class SearchTool implements AgentTool {
        @Override
        public String name() {
            return SEARCH;
        }

        @Override
        public String description() {
            return "在附件文字里检索关键词，返回命中位置和上下文片段。适合先在长文档里定位，再读取附近内容。";
        }

        @Override
        public Map<String, Object> parameters() {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("attachmentId", Map.of("type", "integer", "description", "附件 ID"));
            props.put("keyword", Map.of("type", "string", "description", "要检索的关键词"));
            props.put("maxHits", Map.of("type", "integer", "description", "最多返回几条，默认 10，最大 30"));
            return props;
        }

        @Override
        public List<String> requiredParams() {
            return List.of("attachmentId", "keyword");
        }

        @Override
        public boolean readOnly() {
            return true;
        }

        @Override
        public String guardKey(Map<String, Object> args) {
            return name() + "::" + ToolContext.str(args, "attachmentId") + "::"
                + ToolContext.str(args, "keyword");
        }

        @Override
        public String execute(Map<String, Object> args, ToolContext ctx) {
            long id = num(args, "attachmentId");
            String keyword = ToolContext.str(args, "keyword");
            if (id <= 0 || keyword == null || keyword.isBlank()) {
                return "需要 attachmentId 和 keyword 两个参数。";
            }
            int hits = (int) num(args, "maxHits");
            try {
                List<AttachmentService.Hit> found = service.search(userId(ctx), id, keyword,
                    hits <= 0 ? 10 : hits);
                if (found.isEmpty()) {
                    return "没有找到关键词「" + keyword + "」。";
                }
                StringBuilder sb = new StringBuilder("命中 ").append(found.size()).append(" 处：\n");
                for (AttachmentService.Hit h : found) {
                    sb.append("- 位置 ").append(h.position()).append("：")
                        .append(h.snippet()).append('\n');
                }
                return sb.toString();
            } catch (BizException e) {
                return "检索失败：" + e.getMessage();
            }
        }
    }

    private static long num(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format("%.1fGB", bytes / (1024.0 * 1024 * 1024));
        }
        if (bytes >= 1024L * 1024) {
            return String.format("%.1fMB", bytes / (1024.0 * 1024));
        }
        if (bytes >= 1024) {
            return String.format("%.1fKB", bytes / 1024.0);
        }
        return bytes + "B";
    }
}
