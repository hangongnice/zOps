package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件回收站。
 *
 * <p>删除不再当场 {@code rm -rf}，而是把目标挪进一个按时间戳命名的隔离目录，
 * 记录原路径，支持还原与彻底清空。这样「手滑删了」是可以救回来的 ——
 * 文件管理这类界面上，不可撤销的删除是最容易出现事故的操作。
 *
 * <p>布局（全部在目标主机上，不用数据库）：
 * <pre>
 *   /var/tmp/.aiops-trash/&lt;时间戳&gt;-&lt;原名&gt;           被删的内容
 *   /var/tmp/.aiops-trash/&lt;时间戳&gt;-&lt;原名&gt;.origin      原路径（单行纯文本）
 * </pre>
 * 用「时间戳-原名」而不是「UUID」，是因为用户可能直接 ssh 上去找文件，
 * 一眼能认出来比什么都强。
 *
 * <p>限制：跨分区移动会退化成「复制 + 删除」（{@code mv} 自己会这么做），
 * 大目录会慢；不做异步，保持一次请求一个结果。
 */
@Service
public class RemoteTrashService {

    /** 隔离目录。放在 /var/tmp 而不是 /tmp：后者重启会被清空。 */
    public static final String TRASH_DIR = "/var/tmp/.aiops-trash";

    private static final int TIMEOUT_SECONDS = 120;
    private static final DateTimeFormatter STAMP =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneId.systemDefault());

    /** 主目录下单个条目最大的保留量：垃圾堆太大以后没人愿意清理。 */
    private static final int MAX_LIST = 500;

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    public RemoteTrashService(HostService hostService, SshExecutor ssh,
                              SshReadGate gate, AuditQueryService audit) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
    }

    /** 回收站里的一项。 */
    public record TrashItem(String token, String name, String origin, long size,
                            long deletedAt, int uid, int gid, String mode) {
    }

    /**
     * 删除：移动到回收站。
     *
     * @return 回收站条目标识（就是目录名），前端可据此提示「已移入回收站」
     */
    public String moveToTrash(Long hostId, String rawPath, String operator) {
        String path = RemotePathPolicy.uploadTarget(rawPath);
        if ("/".equals(path)) {
            throw new BizException(400, "不能删除根目录");
        }
        assertNotTrashItself(path);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        String base = path.substring(path.lastIndexOf('/') + 1);
        if (base.isEmpty()) {
            throw new BizException(400, "无法识别的路径：" + path);
        }
        String token = STAMP.format(Instant.now()) + "-" + base;
        // 目录名里不能有斜杠；base 已经取到最后一个 / 之后，本身不含斜杠。
        // token 仍可能以 . 开头，mv 会当成隐藏文件，不影响结果。

        String command = SshExecutor.secureFileCommand("trash-put", List.of(path, token));

        run(h, operator, command, "[删除到回收站] " + path, "移动到回收站失败");
        return token;
    }

    /** 列出回收站：按删除时间倒序。 */
    public List<TrashItem> list(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        // 一条命令同时拿名字、大小、属主与删除时间；origin 单独一段，避免与名字混淆
        String command = String.join("\n",
            "D=" + RemoteFileMetaService.shellQuote(TRASH_DIR),
            "[ -d \"$D\" ] || exit 0",
            "echo '@@ITEMS'",
            "find \"$D\" -mindepth 1 -maxdepth 1 ! -name '*.origin' -printf '%f\\t%s\\t%T@\\t%u\\t%g\\t%m\\n' 2>/dev/null | head -n "
                + MAX_LIST,
            "echo '@@ORIGINS'",
            "for f in \"$D\"/*.origin; do [ -f \"$f\" ] || continue;"
                + " printf '%s\\t%s\\n' \"$(basename \"$f\" .origin)\" \"$(head -c 4096 \"$f\" | tr -d '\\n')\"; done");

        SshExecutor.SshExecResult r = exec(h, operator, command, "读取回收站");
        String out = r.stdout() == null ? "" : r.stdout();

        Map<String, String> origins = new LinkedHashMap<>();
        List<Map<String, String>> raw = new ArrayList<>();
        String section = "";
        for (String line : out.split("\\R")) {
            String t = line.trim();
            if ("@@ITEMS".equals(t)) {
                section = "items";
                continue;
            }
            if ("@@ORIGINS".equals(t)) {
                section = "origins";
                continue;
            }
            if (t.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if ("items".equals(section) && parts.length >= 6) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("token", parts[0]);
                m.put("size", parts[1]);
                m.put("mtime", parts[2]);
                m.put("user", parts[3]);
                m.put("group", parts[4]);
                m.put("mode", parts[5]);
                raw.add(m);
            } else if ("origins".equals(section) && parts.length >= 2) {
                origins.put(parts[0], parts[1]);
            }
        }

        List<TrashItem> items = new ArrayList<>();
        for (Map<String, String> m : raw) {
            String token = m.get("token");
            String origin = origins.getOrDefault(token, "");
            // 时间戳前缀里的原始名字 = token 去掉「yyyyMMdd-HHmmss-SSS-」
            String name = stripStamp(token);
            items.add(new TrashItem(token, name, origin,
                parseLong(m.get("size")), parseEpochSeconds(m.get("mtime")),
                -1, -1, m.get("mode")));
        }
        items.sort((a, b) -> Long.compare(b.deletedAt(), a.deletedAt()));
        return items;
    }

    /** 还原：从回收站搬回原路径。原路径已存在同名时拒绝，不覆盖。 */
    public String restore(Long hostId, String token, String operator) {
        String safeToken = requireToken(token);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        // 先取得元数据并在平台校验；远端仍会重读、比较并独立校验目标。
        SshExecutor.SshExecResult metadata = exec(h, operator,
            SshExecutor.secureFileCommand("trash-origin", List.of(safeToken)), "读取回收站原路径");
        if (!metadata.isSuccess()) throw new BizException(400, "无法读取回收站原路径记录");
        String origin = RemotePathPolicy.uploadTarget(metadata.stdout() == null ? "" : metadata.stdout().trim());
        String command = SshExecutor.secureFileCommand("trash-restore", List.of(safeToken, origin));
        run(h, operator, command, "[还原] " + origin, "还原失败");
        record(h, operator, "[还原] " + origin, true, null);
        return origin;
    }

    /** 彻底清空：单条或整个回收站。不可撤销。 */
    public void purge(Long hostId, String token, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        String safeToken = token == null || token.isBlank() ? "" : requireToken(token);
        String command = SshExecutor.secureFileCommand("trash-purge", List.of(safeToken));
        String label = safeToken.isEmpty() ? "[清空回收站]" : "[彻底删除] " + safeToken;
        run(h, operator, command, label, "清空失败");
    }

    // ==================== 内部 ====================

    /** 单测用：token 准入规则。 */
    static String requireTokenForTest(String token) {
        return requireToken(token);
    }

    /** 单测用：剥掉时间戳前缀。 */
    static String stripStampForTest(String token) {
        return stripStamp(token);
    }

    /** 只接受我们自己生成的目录名：不含斜杠、不含 ..、不以 / 开头。 */
    private static String requireToken(String token) {
        String t = token == null ? "" : token.trim();
        if (t.isEmpty() || t.contains("/") || t.contains("\\") || t.equals("..")
            || t.equals(".") || t.indexOf('\0') >= 0) {
            throw new BizException(400, "回收站条目标识不合法");
        }
        return t;
    }

    private static void assertNotTrashItself(String path) {
        if (path.startsWith(TRASH_DIR)) {
            throw new BizException(400, "回收站目录本身不能被删除，请用「清空回收站」");
        }
    }

    private static String stripStamp(String token) {
        // yyyyMMdd-HHmmss-SSS- 共 20 个字符（8+1+6+1+3+1）
        if (token.length() > 20 && token.charAt(8) == '-' && token.charAt(15) == '-'
            && token.charAt(19) == '-') {
            return token.substring(20);
        }
        return token;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** find 的 %T@ 是「秒.纳秒」；只取秒。 */
    private static long parseEpochSeconds(String s) {
        if (s == null || s.isBlank()) {
            return 0;
        }
        int dot = s.indexOf('.');
        String sec = dot > 0 ? s.substring(0, dot) : s.trim();
        try {
            return Long.parseLong(sec);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String firstErr(String out, String fallback) {
        for (String line : out.split("\\R")) {
            if (line.startsWith("ERR:")) {
                return line.substring(4).trim();
            }
        }
        return fallback;
    }

    private void run(Host h, String operator, String command, String auditText, String failText) {
        SshExecutor.SshExecResult r = exec(h, operator, command, auditText);
        if (!r.isSuccess()) {
            String why = r.errorMessage() != null && !r.errorMessage().isBlank()
                ? r.errorMessage()
                : (r.stderr() == null || r.stderr().isBlank()
                    ? firstErr(r.stdout() == null ? "" : r.stdout(), "退出码 " + r.exitCode())
                    : r.stderr().trim());
            record(h, operator, auditText, false, why);
            throw new BizException(400, failText + "：" + why);
        }
    }

    private SshExecutor.SshExecResult exec(Host h, String operator, String command, String kind) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = ssh.exec(h, password, command, TIMEOUT_SECONDS);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null : (r == null ? "连接主机失败"
                : (r.errorMessage() == null || r.errorMessage().isBlank()
                    ? firstErr(r.stdout() == null ? "" : r.stdout(), "退出码 " + r.exitCode())
                    : r.errorMessage()));
            record(h, operator, kind, ok, reason);
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }

    private void record(Host host, String operator, String text, boolean ok, String reason) {
        try {
            audit.recordForHost(host, operator, text, CommandAudit.SOURCE_MANUAL,
                ok, reason, ok ? 0 : null, null, null, 0);
        } catch (RuntimeException ex) {
            // 审计失败不改变操作结果
        }
    }
}
