package com.aiops.agent;

import com.aiops.agent.AgentLoop.Msg;
import com.aiops.agent.AgentLoop.ApprovalHandler;
import com.aiops.agent.tool.AgentTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.AgentToolRegistry;
import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.agent.tool.ExecOnMultipleHostsTool;
import com.aiops.config.AppProperties;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmReviewer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.TreeSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import static com.aiops.agent.AgentLoopOrchestrator.stopReason;

/** Executes tools and keeps review, approval and event emission in one place. */
@Component
public class ToolExecutionDispatcher {
    private static final Logger log = LoggerFactory.getLogger(ToolExecutionDispatcher.class);
    private final ObjectMapper mapper;
    private final AppProperties.Agent props;
    private final LlmReviewer reviewer;
    private HostService hostService;

    public ToolExecutionDispatcher(ObjectMapper mapper, AppProperties.Agent props,
                                   LlmReviewer reviewer, HostService hostService) {
        this.mapper = mapper;
        this.props = props;
        this.reviewer = reviewer;
        this.hostService = hostService;
    }
    private static String currentUserRequest(List<Msg> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            Msg m = history.get(i);
            if ("user".equals(m.role) && m.content != null && !m.content.isBlank()) {
                return m.content;
            }
        }
        return "";
    }
    public String runReadOnly(String command, Long hostId, ToolContext ctx, Consumer<AgentEvent> emit, AgentToolRegistry registry) {
        if (ctx.taskMode() == TaskMode.MATERIAL) return "材料解读无法执行主机命令";
        com.aiops.common.ExecutionBudget.check();
        if (ctx.cancelled()) return "任务已停止，这条补查命令没有执行。";
        ExecCommandTool execTool = registry.execCommandTool();
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("command", command);
        args.put("purpose", "专家团补查");
        if (hostId == null && ctx.defaultHostId() == null && ctx.hostScope() != null
                && ctx.hostScope().size() == 1) {
            hostId = ctx.hostScope().iterator().next();
        }
        if (hostId != null) {
            args.put("hostId", hostId);
        }
        ToolContext readOnly = new ToolContext(ctx.operator(), ctx.defaultHostId(),
            ctx.hostScope(), TaskMode.DIAGNOSE, true, ctx.auditSource()).withCancellation(ctx::cancelled);
        if (emit == null) {
            String out = execTool.execute(args, readOnly);
            return out == null || out.isBlank() ? "（无输出）" : out;
        }
        String callId = "panel-" + java.util.UUID.randomUUID();
        // 这条路径确实只读：上下文固定为 DIAGNOSE + 会诊只读，
        // 护栏会把写操作直接硬拒，所以这里的 readOnly 可以写死 true。
        emit.accept(new AgentEvent.ToolCall(callId, ExecCommandTool.NAME, command, "专家团补查",
            readOnly.resolveHostId(args), true));
        ExecCommandTool.Result result = execTool.run(args, readOnly);
        emitToolResult(emit, callId, ExecCommandTool.NAME, result);
        return renderExec(result);
    }
    ToolStep runToolCalls(List<Msg> history, JsonNode toolCalls, List<Map<String, Object>> arguments, ToolContext ctx,
                                 Consumer<AgentEvent> emit, ApprovalHandler approver,
                                 Map<String, AgentTool> tools, List<String> duplicateGuard,
                                 long start, boolean fixExecuted) {
        for (int callIndex = 0; callIndex < toolCalls.size(); callIndex++) {
            String stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                skipToolCalls(history, toolCalls, callIndex, stopped, emit);
                break;
            }
            JsonNode call = toolCalls.get(callIndex);
            String callId = call.path("id").asText("");
            String fnName = call.path("function").path("name").asText("");
            Map<String, Object> args = arguments.get(callIndex);
            AgentTool tool = tools.get(fnName);

            ToolStep step;
            if (fnName.equals(ExecCommandTool.NAME)) {
                step = runExecCommand(callId, fnName, args, history, ctx, emit, approver,
                    duplicateGuard, start, fixExecuted, (ExecCommandTool) tool);
            } else if (fnName.equals(ExecOnMultipleHostsTool.NAME)) {
                step = runMultiHostExec(callId, fnName, args, history, ctx, emit,
                    duplicateGuard, start, fixExecuted, (ExecOnMultipleHostsTool) tool);
            } else {
                step = runOtherTool(callId, fnName, args, tool, history, ctx, emit,
                    duplicateGuard, start, fixExecuted);
            }
            fixExecuted = step.fixExecuted();
            if (step.stopReason() != null) {
                skipToolCalls(history, toolCalls, callIndex, step.stopReason(), emit, step.pendingCall());
                return step;
            }
        }

        return new ToolStep(null, fixExecuted);
    }

    /** 一条工具调用处理完后的走向：stopReason 非空表示本轮要中断，fixExecuted 表示已执行过修复。 */
    record ToolStep(String stopReason, boolean fixExecuted, boolean pendingCall) {
        ToolStep(String reason, boolean executed) { this(reason, executed, false); }
    }

    /** exec_command 分支：重复拦截 → 执行前自审 → 必要时转人工审批 → 执行并把结果写回对话。 */
    private ToolStep runExecCommand(String callId, String fnName, Map<String, Object> args,
                                    List<Msg> history, ToolContext ctx, Consumer<AgentEvent> emit,
                                    ApprovalHandler approver, List<String> duplicateGuard,
                                    long start, boolean fixExecuted, ExecCommandTool execTool) {
        String command = String.valueOf(args.getOrDefault("command", ""));
        String purpose = String.valueOf(args.getOrDefault("purpose", ""));
        Long hostId = ctx.resolveHostId(args);

        String key = hostId + "::" + command;
        if (duplicateGuard.contains(key)) {
            history.add(Msg.tool(callId,
                "你刚刚已经执行过同一条命令了，结果就在上面的对话里。"
                    + "请基于已有结果继续，或者换一条更有用的命令。"));
            return new ToolStep(null, fixExecuted);
        }
        duplicateGuard.add(key);

        // 自审必须发生在执行之前：AUTO 模式下模型给出的写操作命令，
        // 先由 LlmReviewer 判风险，再决定放行、转人工还是拒绝。
        // 顺序颠倒的话「高风险拒绝」就成了空话 —— 命令已经落到目标机上，
        // 审计也已记成放行，再补一句「已拒绝」只是自欺欺人。
        //
        // hostName 放在判空里面求值：它以前是实参，哪怕这次根本不需要
        // 自审也会先查一遍主机名。生产环境 reviewer 由构造器强制注入，
        // 判空只为手工装配的测试实例保留（缺自审时按「无意见」处理）。
        LlmReviewer.Verdict review = null;
        if (reviewer != null) {
            review = reviewer.reviewIfRequired(
                command, purpose, currentUserRequest(history), hostName(hostId, ctx.operator()),
                ctx.taskMode());
        }
        if (review != null) {
            emit.accept(new AgentEvent.Review(callId, command, review.getRisk().name(),
                review.isAllow(), review.getReason()));
            if (review.getRisk() == LlmReviewer.Risk.HIGH) {
                history.add(Msg.tool(callId,
                    "这条命令在执行前被自审判为高风险，已拒绝执行：" + review.getReason()
                        + " 不要重复请求它，请换个思路。"));
                emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0,
                    "", "", "自审拒绝（高风险）：" + review.getReason()).withoutCall());
                return new ToolStep(null, fixExecuted);
            }
        }

        String stopped = stopReason(ctx, start, props);
        if (stopped != null) {
            return new ToolStep(stopped, fixExecuted);
        }

        boolean needsHuman;
        String humanReason;
        ExecCommandTool.Result pre = null;

        // 工具卡必须在命令开跑之前上屏：否则慢命令（最长 300 秒）期间
        // 界面只有一个转圈，用户不知道在跑哪一条。此刻护栏还没判，
        // readOnly 不可信，用 pending 标出来，执行完再补真实值。
        emit.accept(new AgentEvent.ToolCall(callId, fnName, command, purpose, hostId,
            true, true));

        if (review == null || review.isAllow()) {
            pre = execTool.run(args, ctx);
            needsHuman = pre.isNeedsApproval();
            humanReason = pre.getReason();
        } else {
            // 自审没放行：连 run() 都不能调（它会真的执行），直接转人工审批。
            needsHuman = true;
            humanReason = "执行前自审要求你确认：" + review.getReason();
        }

        // 硬禁止的命令：run() 已经拦下没有执行，但如果不在这里明说，
        // 模型拿到的会是一条「退出码 null、输出为空」的正常结果，会误以为
        // 命令跑过了，进而据此下结论或反复重试同一条命令。
        // 批量分支（exec_on_multiple_hosts）有同样的处理，这里保持一致。
        if (pre != null && pre.isHardBlocked()) {
            // 卡片已经在本段开头发过，这里只补结果把它收尾。
            // 不重发 ToolCall：硬禁止的命令根本没有执行，标成「写操作」会误导。
            emitToolResult(emit, callId, fnName, pre);
            history.add(Msg.tool(callId,
                "这条命令被系统硬性禁止，人工批准也不能执行：" + pre.getReason()));
            return new ToolStep(null, fixExecuted);
        }

        if (needsHuman) {
            // Provider tool IDs can recur. Each approval exposed to clients needs its own ID.
            String approvalId = java.util.UUID.randomUUID().toString();
            emit.accept(new AgentEvent.ApprovalNeeded(approvalId, fnName, hostId,
                hostName(hostId, ctx.operator()), command, humanReason, purpose));

            stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                return new ToolStep(stopped, fixExecuted, true);
            }

            boolean approved = approver != null && approver.request(
                approvalId, hostId, hostName(hostId, ctx.operator()), command, humanReason, purpose);

            stopped = stopReason(ctx, start, props);
            if (stopped != null) {
                return new ToolStep(stopped, fixExecuted, true);
            }

            if (!approved && approver != null && approver.timedOut()) {
                String message = "审批超时，这条命令没有运行。请重新确认后再执行。";
                emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0, "", "", message));
                history.add(Msg.tool(callId, message));
                return new ToolStep(message, fixExecuted);
            }
            if (!approved) {
                String rejection = approver == null ? null : approver.rejectionReason();
                String userReason = rejection == null || rejection.isBlank() ? ""
                    : "\n用户拒绝说明：" + rejection;
                // 卡片已经上屏了，必须发一条结果把它收尾，
                // 否则它会永远停在「执行中…」，看起来像卡死。
                emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0,
                    "", "", "用户拒绝执行，这条命令没有运行" + userReason));
                history.add(Msg.tool(callId,
                    "用户拒绝执行这条命令。请求确认的依据：" + humanReason + userReason
                        + "\n不要重复请求完全相同的命令。请根据用户说明调整方案，不要猜测拒绝原因。"));
                return new ToolStep(null, fixExecuted);
            }

            ExecCommandTool.Result done = execTool.runApproved(args, ctx, ctx.operator());
            if (done.isHardBlocked()) {
                history.add(Msg.tool(callId,
                    "这条命令被系统硬性禁止，人工批准也不能执行：" + done.getReason()));
                emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0,
                    "", "", done.getReason()));
                return new ToolStep(null, fixExecuted);
            }
            // 审批通行的命令也要补一条带真实判定的 ToolCall：
            // 前面那条是 pending 占位，不补的话卡片上永远没有「只读 / 写操作」标签。
            emit.accept(new AgentEvent.ToolCall(callId, fnName, command, purpose, hostId,
                !done.isWrite()));
            emitToolResult(emit, callId, fnName, done);
            history.add(Msg.tool(callId, untrusted(fnName, renderExec(done))));
            fixExecuted = true;

            if (done.isAuditUnconfirmed()) return new ToolStep(ExecCommandTool.AUDIT_WARNING, fixExecuted);
            String writeFailure = stopAfterFailedWrite(command, done);
            if (writeFailure != null) return new ToolStep(writeFailure, fixExecuted);

            // 写操作执行后，此前所有观察都作废，不只是这一条命令：
            // 复查往往换一条命令看（比如用 systemctl status 复核 nginx），
            // 只删当前 key 会把它也一并挡住。
            duplicateGuard.clear();
            return new ToolStep(null, fixExecuted);
        }

        // readOnly 要反映这条命令的真面目：前端靠它标「只读/写操作」。
        // 写死 true 会把自动模式下已经真的执行了的写操作显示成只读。
        // pre.isWrite() 由护栏判定结果标记（普通写和危险档都算写），
        // 也就是「这条命令确实改了机器」这个事实。
        emit.accept(new AgentEvent.ToolCall(callId, fnName, command, purpose, hostId,
            !pre.isWrite()));
        emitToolResult(emit, callId, fnName, pre);
        history.add(Msg.tool(callId, untrusted(fnName, renderExec(pre))));
        if (pre.isAuditUnconfirmed()) return new ToolStep(ExecCommandTool.AUDIT_WARNING, fixExecuted || pre.isWrite());
        if (pre.isWrite()) {
            // 写操作已经真的落到机器上（自动/全自动模式下不经审批），
            // 此前采集的观察随之作废：模型重新跑同一条只读命令做复查是
            // 合理的，不该被「重复命令」拦下。人工审批那条路径同理。
            duplicateGuard.clear();
            fixExecuted = true;
            String writeFailure = stopAfterFailedWrite(command, pre);
            if (writeFailure != null) return new ToolStep(writeFailure, fixExecuted);
        }
        return new ToolStep(null, fixExecuted);
    }

    private static final java.util.regex.Pattern VM_START = java.util.regex.Pattern.compile(
        "(?:sudo\\s+)?virsh\\s+start\\s+(?:--domain\\s+)?([A-Za-z0-9][A-Za-z0-9_.-]{0,127})");
    private static final java.util.regex.Pattern INACTIVE_NETWORK = java.util.regex.Pattern.compile(
        "network ['\u2018]([A-Za-z0-9][A-Za-z0-9_.-]{0,127})['\u2019] is not active",
        java.util.regex.Pattern.CASE_INSENSITIVE);

    static String stopAfterFailedWrite(String command, ExecCommandTool.Result result) {
        if (!result.isWrite()) return null;
        boolean knownExit = result.getExitCode() != null;
        if (knownExit && result.getExitCode() == 0
                && (result.getErrorMessage() == null || result.getErrorMessage().isBlank())) return null;
        String receipt = java.util.stream.Stream.of(result.getStderr(), result.getErrorMessage(), result.getStdout())
            .filter(part -> part != null && !part.isBlank()).findFirst().orElse("").strip();
        String state = !knownExit ? "执行结果未确认，连接中断或超时后需要先确认当前状态"
            : result.getExitCode() == 0 ? "命令退出码为 0，但执行通道报告异常，结果需要复核"
            : "命令返回非零退出码 " + result.getExitCode();
        String header = "本轮变更已停止：" + state + "。";
        var vm = VM_START.matcher(command == null ? "" : command.strip());
        var network = INACTIVE_NETWORK.matcher(receipt);
        String next;
        if (knownExit && result.getExitCode() != 0 && vm.matches() && network.find()) {
            String name = vm.group(1);
            String net = network.group(1);
            next = "本次开机被 libvirt 拒绝：所依赖的虚拟网络 " + net + " 未激活。"
                + "先用 `virsh domiflist " + name + "` 和 `virsh net-info " + net
                + "` 核对网卡来源和活动状态。若该网络应当运行，按变更审批流程先激活网络，再启动该虚拟机一次，"
                + "用 `virsh domstate " + name + " --reason` 复查。宿主机的其他告警仍需单独核实。";
        } else {
            next = "先只读核对目标的实际状态和本次操作的前置条件，检查是否已有部分变更；确认后再决定下一步。";
        }
        // The tool result was redacted before reaching this point. Quote the excerpt as data, preserving the final error line.
        if (receipt.length() > 500) receipt = "…" + receipt.substring(receipt.length() - 499);
        receipt = receipt.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").replace("`", "｀");
        return header + (receipt.isBlank() ? "" : "\n\n执行回执（节选）\n\n```text\n" + receipt + "\n```")
            + "\n\n" + next;
    }

    /** exec_on_multiple_hosts 分支：批量通道只放行只读命令，硬拒的在 preCheck 里就拦下了。 */
    private ToolStep runMultiHostExec(String callId, String fnName, Map<String, Object> args,
                                      List<Msg> history, ToolContext ctx,
                                      Consumer<AgentEvent> emit, List<String> duplicateGuard,
                                      long start, boolean fixExecuted, ExecOnMultipleHostsTool multiExecTool) {
        String command = String.valueOf(args.getOrDefault("command", ""));
        String purpose = String.valueOf(args.getOrDefault("purpose", ""));

        ExecOnMultipleHostsTool.Pre pre = multiExecTool.preCheck(args, ctx);

        if (pre.hardBlocked()) {
            emit.accept(new AgentEvent.ToolCall(callId, fnName, command, purpose, null, false));
            emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0, "", "",
                pre.reason()));
            history.add(Msg.tool(callId,
                "这条命令被硬性禁止，没有在任何主机上执行：" + pre.reason()));
            return new ToolStep(null, fixExecuted);
        }

        String key = fnName + "::" + new TreeSet<>(pre.getHostIds()) + "::" + command;
        if (duplicateGuard.contains(key)) {
            history.add(Msg.tool(callId, "刚刚已对相同目标主机执行过这条命令，请基于已有结果继续。"));
            return new ToolStep(null, fixExecuted);
        }
        duplicateGuard.add(key);

        // 批量通道只允许只读命令（非只读在 preCheck 里就被硬拒），
        // 因此这里没有「需审批」的中间态。
        // 要修改系统必须先选定具体某一台主机走 exec_command。
        emit.accept(new AgentEvent.ToolCall(callId, fnName, command, purpose, null,
            !pre.isWrite()));
        String stopped = stopReason(ctx, start, props);
        if (stopped != null) {
            return new ToolStep(stopped, fixExecuted, true);
        }
        ExecOnMultipleHostsTool.Result r =
            multiExecTool.executeAuthorized(args, ctx, pre, null);
        emit.accept(new AgentEvent.ToolResult(callId, fnName, r.fullySuccessful() ? 0 : null, r.fullySuccessful(), 0,
            preview(r.getRendered()), "",
            r.isHardBlocked() ? r.getReason() : null).withHostOutcomes(r.hosts()));
        history.add(Msg.tool(callId, untrusted(fnName, r.getRendered())));
        if (pre.isWrite()) {
            fixExecuted = true;

            // 写操作执行后，此前所有观察都作废，不只是这一条命令：
            // 复查往往换一条命令看（比如用 systemctl status 复核 nginx），
            // 只删当前 key 会把它也一并挡住。
            duplicateGuard.clear();
        }
        return new ToolStep(null, fixExecuted);
    }

    /** 其余工具：重复拦截 → 上屏工具卡 → 执行 → 结果写回对话。 */
    private ToolStep runOtherTool(String callId, String fnName, Map<String, Object> args,
                                  AgentTool tool, List<Msg> history, ToolContext ctx,
                                  Consumer<AgentEvent> emit, List<String> duplicateGuard,
                                  long start, boolean fixExecuted) {
        String guardKey = tool.guardKey(args);
        if (duplicateGuard.contains(guardKey)) {
            // 文案按工具类型给：list_hosts 是「查过了直接用」，搜索是「换关键词」
            String hint = fnName.equals("web_search")
                ? "这个关键词刚刚已经搜过了，结果就在上面的对话里。"
                    + "请先看已有结果，需要补充就换一个更具体的关键词。"
                : "相同的工具请求已有结果。请先使用上一条证据，避免重复执行。";
            history.add(Msg.tool(callId, hint));
            return new ToolStep(null, fixExecuted);
        }
        duplicateGuard.add(guardKey);

        emit.accept(new AgentEvent.ToolCall(callId, fnName,
            String.valueOf(args.getOrDefault("command", "")),
            String.valueOf(args.getOrDefault("purpose", "")),
            ctx.resolveHostId(args), tool.readOnly()));
        String stopped = stopReason(ctx, start, props);
        if (stopped != null) {
            return new ToolStep(stopped, fixExecuted, true);
        }
        try {
            var batch = tool instanceof com.aiops.agent.tool.LibraryScriptTool script && "check".equals(args.get("action"))
                ? script.check(args, ctx) : null;
            String out = batch == null ? tool.execute(args, ctx) : batch.getRendered();
            boolean ok = batch == null || batch.fullySuccessful();
            emit.accept(new AgentEvent.ToolResult(callId, fnName, ok ? 0 : null, ok, 0,
                preview(out), "", null).withHostOutcomes(batch == null ? List.of() : batch.hosts()));
            history.add(Msg.tool(callId, untrusted(fnName, out)));
        } catch (RuntimeException e) {
            if (!ctx.cancelled()) log.warn("工具 {} 执行失败", fnName, e);
            String err = ctx.cancelled() ? "任务已停止，执行结果未确认"
                : com.aiops.audit.AuditQueryService.redactOnly("工具执行出错：" + e.getMessage());
            emit.accept(new AgentEvent.ToolResult(callId, fnName, null, false, 0, "", "", err));
            history.add(Msg.tool(callId, err));
        }
        return new ToolStep(null, fixExecuted);
    }

    /** 把解析出的结论转成前端事件；hostId 与「是否已执行修复」由本轮上下文补齐。 */
    /** 每个 assistant(tool_calls) 都必须有完整的 tool 响应，停止后重新提问仍能续接。 */
    static void skipToolCalls(List<Msg> history, JsonNode calls, int from,
                               String reason, Consumer<AgentEvent> emit) {
        skipToolCalls(history, calls, from, reason, emit, false);
    }

    static void skipToolCalls(List<Msg> history, JsonNode calls, int from,
                              String reason, Consumer<AgentEvent> emit, boolean pendingCall) {
        if (!calls.isArray()) return;
        // 模型可跨轮复用编号，只有本批助理消息之后的回执能证明已处理。
        var answered = new HashSet<String>();
        for (int i = history.size() - 1; i >= 0; i--) {
            Msg message = history.get(i);
            if ("assistant".equals(message.role) && message.toolCallsJson != null) break;
            if ("tool".equals(message.role)) answered.add(message.toolCallId);
        }
        for (int i = from; i < calls.size(); i++) {
            JsonNode call = calls.get(i);
            String callId = call.path("id").asText("");
            String name = call.path("function").path("name").asText("");
            if (!answered.add(callId)) continue;
            String result = "任务已停止，此工具未执行。" + reason;
            history.add(Msg.tool(callId, result));
            var receipt = new AgentEvent.ToolResult(callId, name, null, false, 0, "", "", result);
            emit.accept(i == from && pendingCall ? receipt : receipt.withoutCall());
        }
    }

    // 先校验整批，避免执行了前面的变更才发现后面的调用残缺。
    List<Map<String, Object>> parseBatch(JsonNode calls, Map<String, AgentTool> tools) {
        var ids = new HashSet<String>();
        var arguments = new ArrayList<Map<String, Object>>(calls.size());
        for (JsonNode call : calls) {
            String id = call.path("id").asText("");
            JsonNode function = call.path("function");
            AgentTool tool = tools.get(function.path("name").asText(""));
            if (id.isBlank() || !ids.add(id) || tool == null || !function.path("arguments").isString()) return List.of();
            JsonNode params;
            try {
                params = mapper.readTree(function.path("arguments").asText());
            } catch (tools.jackson.core.JacksonException e) {
                return List.of();
            }
            if (!params.isObject() || tool.requiredParams().stream().anyMatch(key -> !params.hasNonNull(key))) return List.of();
            Map<String, Object> args = new LinkedHashMap<>();
            params.properties().forEach(e -> args.put(e.getKey(), nodeToJava(e.getValue())));
            arguments.add(args);
        }
        return arguments;
    }

    private Object nodeToJava(JsonNode n) {
        if (n.isNumber()) {
            if (!n.isIntegralNumber()) return n.decimalValue();
            return n.asLong();
        }
        if (n.isBoolean()) {
            return n.asBoolean();
        }
        // 结构化参数（子代理的 tasks 数组）必须递归还原：
        // 之前统一 asText()，数组会被压成空串，工具只看到"参数为空"。
        if (n.isArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonNode child : n) {
                list.add(nodeToJava(child));
            }
            return list;
        }
        if (n.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (var e : n.properties()) {
                map.put(e.getKey(), nodeToJava(e.getValue()));
            }
            return map;
        }
        if (n.isNull()) {
            return null;
        }
        return n.asText();
    }

    private void emitToolResult(Consumer<AgentEvent> emit, String callId, String toolName,
                                ExecCommandTool.Result r) {
        emit.accept(new AgentEvent.ToolResult(callId, toolName, r.getExitCode(),
            r.getErrorMessage() == null && r.getExitCode() != null && r.getExitCode() == 0,
            r.getDurationMs(), preview(r.getStdout()), preview(r.getStderr()), r.getErrorMessage())
            .withAuditUnconfirmed(r.isAuditUnconfirmed()));
    }

    private static String renderExec(ExecCommandTool.Result r) {
        return (r.isAuditUnconfirmed() ? ExecCommandTool.AUDIT_WARNING + "\n" : "") + renderReceipt(r);
    }

    private static String renderReceipt(ExecCommandTool.Result r) {
        if (r.getErrorMessage() != null) {
            return "执行失败：" + r.getErrorMessage();
        }
        // 硬禁止的命令没有真正执行，exitCode 为 null。若照常渲染会输出
        // 「退出码：null、输出：（空）」，模型会把它当成一次成功的空结果。
        if (r.isHardBlocked()) {
            return "这条命令被系统硬性禁止，人工批准也不能执行：" + r.getReason();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("退出码：").append(r.getExitCode()).append("（耗时 ").append(r.getDurationMs()).append("ms）\n");

        sb.append("标准输出：\n").append(r.getStdout() == null || r.getStdout().isBlank()
            ? "（空）" : middle(r.getStdout(), 5000, 2500));
        if (r.getStderr() != null && !r.getStderr().isBlank()) {
            sb.append("\n错误输出：\n").append(middle(r.getStderr(), 1500, 800));
        }
        return sb.toString();
    }

    /**
     * 取主机名（给审批弹窗与自审用）。
     *
     * <p>直接按 id 取一行；拿不到就退回 hostId，不影响主流程。
     * 不要改回「拉全平台主机列表再逐行匹配」：那样每执行一条命令都要扫整张 host 表。
     */
    private String hostName(Long hostId, String operator) {
        if (hostId == null) {
            return "(未指定)";
        }
        if (hostService != null) {
            try {
                Host h = hostService.require(hostId);
                hostService.assertCanView(h, operator);
                if (h != null && h.getName() != null && !h.getName().isBlank()) {
                    return h.getName();
                }
            } catch (RuntimeException e) {
                // 主机被删或不可见：退回 id，不让取名失败影响执行
            }
        }
        return "hostId=" + hostId;
    }


    public void setHostService(HostService hostService) { this.hostService = hostService; }
    static String untrusted(String tool, String body) {
        return "<untrusted source=\"" + (tool == null ? "tool" : tool) + "\">\n"
            + (body == null ? "" : com.aiops.audit.AuditQueryService.redactOnly(body).replace("<", "&lt;").replace(">", "&gt;")) + "\n</untrusted>";
    }

    static String middle(String s, int head, int tail) {
        if (s == null) {
            return "";
        }
        if (s.length() <= head + tail) {
            return s;
        }
        int omitted = s.length() - head - tail;
        return s.substring(0, head)
            + "\n\n……（中间省略 " + omitted + " 字符）……\n\n"
            + s.substring(s.length() - tail);
    }

    private static String preview(String s) {
        return middle(com.aiops.audit.AuditQueryService.redactOnly(s), 1400, 600);
    }
}
