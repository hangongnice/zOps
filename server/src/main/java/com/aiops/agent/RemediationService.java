package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.host.HostExecutionService;
import com.aiops.repo.SessionRepositories;
import com.aiops.ssh.CommandGuard;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 同一结论只尝试一次写入；先落任务状态再执行，结果未知时绝不自动重放。 */
@Service
public class RemediationService {
    private final SessionRepositories.RemediationRepo repo;
    private final SessionEventService events;
    private final HostExecutionService execution;
    private final CommandGuard guard;
    private final ObjectMapper mapper;
    private final Object[] locks = new Object[64];
    private final Set<Long> busy = ConcurrentHashMap.newKeySet();
    public RemediationService(SessionRepositories.RemediationRepo repo, SessionEventService events,
                              HostExecutionService execution, CommandGuard guard, ObjectMapper mapper) {
        this.repo = repo; this.events = events; this.execution = execution;
        this.guard = guard; this.mapper = mapper;
        Arrays.setAll(locks, i -> new Object());
    }
    public boolean isBusy(Long sessionId) { return busy.contains(sessionId); }

    public Map<String, Object> execute(AgentSession session, SysUser owner, Long reportId, boolean force) {
        if (TaskMode.fromWire(session.getTaskMode()) == TaskMode.MATERIAL)
            throw new BizException(400, "材料解读不支持执行修复");
        synchronized (locks[Math.floorMod(reportId.hashCode(), locks.length)]) {
            RemediationTask task = repo.findByReportId(reportId).orElse(null);
            if (task != null && (!session.getId().equals(task.getSessionId())
                    || !owner.getId().equals(task.getOwnerId()))) {
                throw new BizException(403, "无权查看或执行这条修复");
            }
            if (task != null && !"NEEDS_APPROVAL".equals(task.getStage())) return view(task);
            var report = events.report(session.getId(), reportId);
            String command = report.path("fixCommand").asText("").trim();
            Long reportHost = report.path("hostId").isIntegralNumber() ? report.path("hostId").asLong() : null;
            if (reportHost == null || !reportHost.equals(session.getHostId()) || emptyCommand(command)) {
                throw new BizException(400, "结论没有可执行的单主机修复命令");
            }
            if (report.path("fixExecuted").asBoolean(false)) {
                throw new BizException(409, "该结论已记录写操作，请先核对执行记录");
            }
            if (!busy.add(session.getId())) throw new BizException(409, "当前会话已有修复正在执行");
            try {
                if (task == null) {
                    task = new RemediationTask();
                    task.setSessionId(session.getId()); task.setReportId(reportId);
                    task.setOwnerId(owner.getId()); task.setHostId(reportHost);
                }
                task.setStage("EXECUTING");
                task = repo.saveAndFlush(task);
                try {
                    Map<String, Object> result = execution.execute(task.getHostId(), command, force, owner).getData();
                    task.setFixResult(json(result));
                    if (Boolean.TRUE.equals(result.get("blocked"))) {
                        task.setStage(Boolean.TRUE.equals(result.get("forceable")) ? "NEEDS_APPROVAL" : "BLOCKED");
                        task.setMessage(String.valueOf(result.get("reason")));
                    } else if (!success(result)) {
                        task.setStage("FIX_FAILED");
                        task.setMessage("修复命令执行失败；请查看输出，确认实际状态后重新诊断。");
                    } else {
                        task.setStage("VERIFYING");
                        repo.saveAndFlush(task);
                        String verify = report.path("verify").asText("").trim();
                        if (emptyCommand(verify) || Set.of("需要", "不需要").contains(verify)) {
                            task.setStage("NO_VERIFY");
                            task.setMessage("修复命令已执行；该结论没有可执行的复查命令，尚未复查。");
                        } else if (!guard.check(verify, "AGENT").allowed()) {
                            task.setStage("VERIFY_BLOCKED");
                            task.setMessage("修复命令已执行；复查只允许只读命令，此复查已被拒绝。");
                        } else {
                            Map<String, Object> checked = execution.execute(task.getHostId(), verify, false, owner).getData();
                            task.setVerifyResult(json(checked));
                            task.setStage(success(checked) ? "VERIFY_OK" : "VERIFY_FAILED");
                            task.setMessage(success(checked)
                                ? "修复命令已执行；复查命令成功。请对照验收标准核对输出，业务恢复尚需确认。"
                                : "修复命令已执行，但复查未通过，请查看输出。");
                        }
                    }
                } catch (RuntimeException e) {
                    task.setStage("UNKNOWN");
                    task.setMessage("执行结果无法确认，请先核对审计和主机状态；系统不会自动重复执行。");
                }
                if (!"NEEDS_APPROVAL".equals(task.getStage())) task.setFinishedAt(Instant.now());
                return view(repo.saveAndFlush(task));
            } finally {
                busy.remove(session.getId());
            }
        }
    }
    public List<Map<String, Object>> list(Long sessionId) {
        return repo.findBySessionIdOrderByIdAsc(sessionId).stream().map(this::view).toList();
    }
    private Map<String, Object> view(RemediationTask task) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reportId", task.getReportId()); out.put("stage", task.getStage());
        String message = task.getMessage();
        if (Set.of("EXECUTING", "VERIFYING").contains(task.getStage())) {
            message = isBusy(task.getSessionId()) ? "修复执行中，请稍后刷新查看结果。"
                : "上次执行被中断，结果无法确认。请查看审计和主机状态，系统不会重复执行。";
        }
        out.put("message", message);
        out.put("fix", parse(task.getFixResult())); out.put("verify", parse(task.getVerifyResult()));
        return out;
    }
    private Object parse(String value) { return value == null ? null : mapper.readTree(value); }
    private String json(Map<String, Object> value) {
        Map<String, Object> safe = new LinkedHashMap<>(value);
        for (String key : List.of("stdout", "stderr", "errorMessage")) {
            if (safe.get(key) instanceof String text) safe.put(key, com.aiops.audit.AuditQueryService.sanitize(text));
        }
        return mapper.writeValueAsString(safe);
    }
    private static boolean success(Map<String, Object> value) {
        return !Boolean.TRUE.equals(value.get("blocked")) && !Boolean.TRUE.equals(value.get("timedOut"))
            && (value.get("errorMessage") == null || value.get("errorMessage").toString().isBlank())
            && value.get("exitCode") instanceof Number n && n.intValue() == 0;
    }
    private static boolean emptyCommand(String value) {
        return value.isBlank() || Set.of("无", "暂无", "不需要", "none", "n/a", "-").contains(value.toLowerCase(Locale.ROOT));
    }
}

