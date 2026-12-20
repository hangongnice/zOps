package com.aiops.script;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 手动执行脚本库里的脚本。
 *
 * <p>与定时任务走同一条安全链路：先过命令护栏（只读），再落审计，
 * 最后才发到目标主机。脚本比定时任务的命令长得多，但「能不能执行」的判定标准
 * 没有放宽 —— 脚本库不是绕过护栏的后门。
 */
@Service
public class ScriptRunService {

    private static final Logger log = LoggerFactory.getLogger(ScriptRunService.class);
    private static final int EXEC_TIMEOUT_SECONDS = 30;
    private static final int MAX_RESULT_CHARS = 4000;

    private final ScriptLibraryService library;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;

    public ScriptRunService(ScriptLibraryService library, HostService hostService,
                            SshExecutor ssh, CommandGuard guard, AuditQueryService audit) {
        this.library = library;
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
    }

    public Map<String, Object> run(Long hostId, Long scriptId, String operator) {
        ScriptLibrary script = library.require(scriptId, operator);
        if (hostId == null) {
            throw new BizException(400, "请选择目标主机");
        }
        if (operator == null) {
            throw new BizException(403, "无法确认操作者，拒绝执行");
        }
        Host host = hostService.require(hostId);
        hostService.assertCanUse(host, operator);

        var decision = guard.check(script.getScript(), CommandAudit.SOURCE_SCRIPT);
        if (!decision.allowed()) {
            audit.recordForHost(host, operator, script.getScript(), CommandAudit.SOURCE_SCRIPT,
                false, decision.getReason(), null, null, null, 0);
            throw new BizException(400,
                "命令被拒绝：" + decision.getReason() + "。脚本执行只允许只读命令");
        }

        long started = System.currentTimeMillis();
        SshExecResult r = ssh.exec(host, hostService.decryptPassword(host),
            script.getScript(), EXEC_TIMEOUT_SECONDS);
        long duration = System.currentTimeMillis() - started;
        audit.recordForHost(host, operator, script.getScript(), CommandAudit.SOURCE_SCRIPT,
            true, null, r.exitCode(), r.stdout(), r.stderr(), duration);
        log.info("脚本已执行 host={} script={} by={} exit={}", hostId, script.getName(), operator,
            r.exitCode());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", r.isSuccess());
        out.put("exitCode", r.exitCode());
        out.put("stdout", truncate(r.stdout()));
        out.put("stderr", truncate(r.stderr()));
        out.put("durationMs", duration);
        out.put("runAt", Instant.now().toString());
        if (!r.isSuccess() && r.errorMessage() != null && !r.errorMessage().isBlank()) {
            out.put("error", r.errorMessage());
        }
        return out;
    }

    private static String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= MAX_RESULT_CHARS
            ? s : s.substring(0, MAX_RESULT_CHARS) + "\n…（输出过长，已截断）";
    }
}
