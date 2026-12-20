package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文件列表的附加元数据：目录大小、属主用户名与组名。
 *
 * <p>这些信息 SFTP 的 {@code ls} 给不出来（JSch 能拿到 uid/gid 数字，
 * 但拿不到名字；目录总大小要递归统计），只能走一次只读 shell。
 *
 * <p>三条底线：
 * <ol>
 *   <li><b>路径不拼进 shell 字符串</b>：一律经 {@link RemotePathPolicy} 校验后
 *       用单引号包裹并转义，和 {@code FileTransferController} 里压缩/移动同一条规矩。</li>
 *   <li><b>命令由服务端拼</b>：参数只有路径，动词只有 du / stat / getent。</li>
 *   <li><b>落审计</b>：与其它远端读取一致，谁在什么机器上算了什么。</li>
 * </ol>
 */
@Service
public class RemoteFileMetaService {

    private static final int SIZE_TIMEOUT_SECONDS = 120;

    /** getent 输出的一行：name:passwd:uid:gid:gecos:home:shell */
    private static final Pattern GETENT_PASSWD = Pattern.compile("^([^:]*):[^:]*:(\\d+):(\\d+):");
    private static final Pattern GETENT_GROUP = Pattern.compile("^([^:]+):[^:]*:(\\d+):[^:]*$");

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    public RemoteFileMetaService(HostService hostService, SshExecutor ssh,
                                 SshReadGate gate, AuditQueryService audit) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
    }

    /** 一条目录的总大小（字节）。 */
    public record DirSize(String path, long bytes, boolean truncated, String message) {
    }

    /**
     * 批量解析 uid / gid → 用户名 / 组名。
     *
     * <p>一次 getent 把所有要查的 id 都带上，返回 {@code uid:名字} 与 {@code gid:名字}
     * 两张表。查不到的名字由调用方回退成数字，不显示「未知」——
     * 对运维来说「1000」比「未知」更有用。
     */
    public record IdNames(Map<String, String> users, Map<String, String> groups) {
    }

    /**
     * 递归统计目录大小。
     *
     * <p>用 {@code du -skxH} 统计本文件系统的磁盘占用，单位为 KiB。
     * 跟随所选路径本身的符号链接，但不跟随内部链接；不跨文件系统，挂载点可以单独统计。
     * 失败或结果无效时不返回部分数值。
     */
    public DirSize dirSize(Long hostId, String rawPath, String operator) {
        String path = RemotePathPolicy.listPath(rawPath);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        String quoted = shellQuote(path);
        String command = "du -skxH " + quoted + " 2>/dev/null";
        SshExecutor.SshExecResult r = exec(h, command, "统计目录大小 " + path, operator);

        if (!r.isSuccess()) {
            String message = r.timedOut() ? "目录统计超时，请分别计算较小的子目录"
                : r.errorMessage() != null && !r.errorMessage().isBlank() ? r.errorMessage()
                : "目录统计未完成，请检查访问权限、目录是否存在及目标机的 du 命令";
            return new DirSize(path, -1, true, message);
        }
        String out = r.stdout() == null ? "" : r.stdout().trim();
        try {
            long kibibytes = Long.parseLong(out.split("\\s+", 2)[0]);
            if (kibibytes >= 0) {
                return new DirSize(path, Math.multiplyExact(kibibytes, 1024), false, null);
            }
        } catch (NumberFormatException | ArithmeticException ignored) {
            // 不能把无效输出或溢出当成完整结果。
        }
        return new DirSize(path, -1, true, "目标主机返回的目录大小无效");
    }

    /** 批量 uid / gid 反查名字。 */
    public IdNames idNames(Long hostId, List<Integer> uids, List<Integer> gids, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        List<Integer> wantUids = distinctPositive(uids);
        List<Integer> wantGids = distinctPositive(gids);
        Map<String, String> users = new LinkedHashMap<>();
        Map<String, String> groups = new LinkedHashMap<>();
        if (wantUids.isEmpty() && wantGids.isEmpty()) {
            return new IdNames(users, groups);
        }

        // getent 一次查一个 id；用 shell 循环把多个 id 串起来，避免多次 SSH 往返。
        // 输入全部是服务端解析出来的整数，不存在注入面。
        StringBuilder sb = new StringBuilder();
        if (!wantUids.isEmpty()) {
            sb.append("for id in ").append(joinInts(wantUids)).append("; do")
                .append(" getent passwd \"$id\" 2>/dev/null; done;");
        }
        if (!wantGids.isEmpty()) {
            sb.append("echo '@@GROUPS';")
                .append("for id in ").append(joinInts(wantGids)).append("; do")
                .append(" getent group \"$id\" 2>/dev/null; done;");
        }

        SshExecutor.SshExecResult r = exec(h, sb.toString(), "解析文件属主", operator);
        String out = r.stdout() == null ? "" : r.stdout();

        boolean inGroups = false;
        for (String line : out.split("\\R")) {
            if ("@@GROUPS".equals(line.trim())) {
                inGroups = true;
                continue;
            }
            Matcher m = (inGroups ? GETENT_GROUP : GETENT_PASSWD).matcher(line);
            if (!m.find()) {
                continue;
            }
            String name = m.group(1);
            if (inGroups) {
                groups.put(m.group(2), name);
            } else {
                users.put(m.group(2), name);
            }
        }
        return new IdNames(users, groups);
    }

    /** 单引号包裹并把内部的单引号断成 {@code '\''}，这样任何字符都不会被 shell 解释。 */
    static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static List<Integer> distinctPositive(List<Integer> ids) {
        List<Integer> out = new ArrayList<>();
        if (ids == null) {
            return out;
        }
        for (Integer id : ids) {
            if (id != null && id >= 0 && !out.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static String joinInts(List<Integer> ids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(ids.get(i).intValue());
        }
        return sb.toString();
    }

    private SshExecutor.SshExecResult exec(Host h, String command, String kind, String operator) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r =
                ssh.exec(h, password, command, SIZE_TIMEOUT_SECONDS);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null : (r == null ? "连接主机失败"
                : (r.errorMessage() == null || r.errorMessage().isBlank()
                    ? "退出码 " + r.exitCode() : r.errorMessage()));
            try {
                audit.recordForHost(h, operator, "[" + kind + "]",
                    CommandAudit.SOURCE_TOOLBOX, ok, reason,
                    r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变读取结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }

    /** 给前端用的展示名：查不到就叫数字，不要叫「未知」。 */
    public static String nameOrId(Map<String, String> table, int id) {
        String name = table == null ? null : table.get(String.valueOf(id));
        return (name == null || name.isBlank()) ? String.valueOf(id) : name;
    }

    /** 权限八进制展示：SFTP 给的是 {@code rwxr-xr-x} 十位字符串。 */
    public static String octalFromPerms(String perms) {
        if (perms == null || perms.length() != 10) {
            return "";
        }
        int mode = 0;
        String bits = perms.substring(1);
        for (int i = 0; i < 9; i++) {
            mode <<= 1;
            if (bits.charAt(i) != '-') {
                mode |= 1;
            }
        }
        // 十位串只表达 rwx，不含 setuid/setgid/sticky；这里保持同样的语义
        return String.format(Locale.ROOT, "0%03o", mode);
    }

}
