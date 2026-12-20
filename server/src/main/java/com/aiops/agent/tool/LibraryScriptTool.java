package com.aiops.agent.tool;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.script.ScriptLibraryService;
import com.aiops.ssh.CommandGuard;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 用库中的版本做只读联查；目标从会话取得，参数不能扩大范围。 */
@Component
public class LibraryScriptTool implements AgentTool {
    private final ScriptLibraryService library;
    private final ExecOnMultipleHostsTool batch;
    private final CommandGuard guard;

    public LibraryScriptTool(ScriptLibraryService library, ExecOnMultipleHostsTool batch, CommandGuard guard) {
        this.library = library;
        this.batch = batch;
        this.guard = guard;
    }
    public String name() { return "library_script"; }
    public boolean readOnly() { return true; }
    public String description() {
        return "用户已选脚本编号和版本并要求检查时，用 check 执行该版本原文，版本失效或护栏拒绝后停止，不改用其他命令。解释脚本用 inspect，按名称查找用 find。check 返回逐机结果，禁止将失败或未返回解读为正常。";
    }
    public Map<String,Object> parameters() {
        return Map.of("action", Map.of("type","string","enum",List.of("find","inspect","check")),
            "query", Map.of("type","string","description","按名称查找"),
            "id", Map.of("type","integer","description","脚本编号"),
            "revision", Map.of("type","string","description","check 必填，来自用户所选版本或 find 的更新时间"));
    }
    public List<String> requiredParams() { return List.of("action"); }
    public String guardKey(Map<String,Object> args) { return name() + ":" + args.get("action") + ":" + args.get("id") + ":" + args.get("query"); }
    public String execute(Map<String,Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.cancelled()) throw new BizException(409, "没有可用的会话。");
        String action = ToolContext.str(args, "action");
        if ("find".equals(action)) {
            String query = java.util.Objects.toString(args.get("query"), "").strip().toLowerCase(java.util.Locale.ROOT);
            var rows = library.list(ctx.operator()).stream().filter(s -> s.getName().toLowerCase(java.util.Locale.ROOT).contains(query))
                .limit(20).map(s -> s.getId() + " · " + AuditQueryService.sanitize(s.getName()) + " · " + s.getUpdatedAt()).toList();
            return rows.isEmpty() ? "没有匹配的脚本" : String.join("\n", rows);
        }
        if (!"check".equals(action) && !"inspect".equals(action)) throw new BizException(400, "请选择 find、inspect 或 check。");
        var script = requireScript(args, ctx.operator());
        if ("inspect".equals(action)) {
            var text = AuditQueryService.redactOnly(script.getScript());
            return text.length() <= 12000 ? text : text.substring(0, 12000) + "\n（脚本较长，只展示前 12000 字；请勿据此断定完整脚本行为。）";
        }
        return check(script, args, ctx).getRendered();
    }
    public ExecOnMultipleHostsTool.Result check(Map<String,Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.cancelled()) throw new BizException(409, "没有可用的会话。");
        return check(requireScript(args, ctx.operator()), args, ctx);
    }
    private com.aiops.script.ScriptLibrary requireScript(Map<String,Object> args, String operator) {
        try { return library.require(Long.parseLong(String.valueOf(args.get("id"))), operator); }
        catch (NumberFormatException e) { throw new BizException(400, "脚本编号无效。"); }
    }
    private ExecOnMultipleHostsTool.Result check(com.aiops.script.ScriptLibrary script, Map<String,Object> args, ToolContext ctx) {
        if (script.getUpdatedAt() == null || !script.getUpdatedAt().toString().equals(ToolContext.str(args, "revision"))) throw new BizException(409, "脚本版本已变化或未确认，本次未执行。请用户重新选择。");
        var ids = ctx.hostScope() != null ? ctx.hostScope().stream().sorted().toList()
            : ctx.defaultHostId() != null ? List.of(ctx.defaultHostId()) : List.<Long>of();
        if (ids.isEmpty()) throw new BizException(400, "请先选择一台主机或具体的资源组，本次未执行。");
        var rule = guard.check(script.getScript(), CommandAudit.SOURCE_SCRIPT);
        if (!rule.allowed()) throw new BizException(400, "脚本未通过只读执行校验：" + rule.getReason());
        var command = Map.<String,Object>of("hostIds", ids, "command", script.getScript(), "purpose", "脚本联查 · " + script.getName());
        var pre = batch.preCheck(command, ctx);
        if (pre.hardBlocked() || pre.isWrite() || pre.isNeedsApproval()) throw new BizException(403, "本次脚本未执行：" + pre.reason());
        var skipped = ids.stream().filter(host -> !pre.getHostIds().contains(host)).toList();
        var result = batch.executeAuthorized(command, ctx, pre, null);
        if (skipped.isEmpty()) return result;
        var rows = new java.util.ArrayList<>(result.hosts());
        skipped.forEach(id -> rows.add(new com.aiops.agent.AgentEvent.HostOutcome(id, "#" + id, "skipped", "无访问权限或不可用")));
        return new ExecOnMultipleHostsTool.Result(result.isHardBlocked(), result.getReason(),
            "无访问权限或不可用，未执行的主机编号：" + skipped + "\n" + result.getRendered(), rows);
    }
}
