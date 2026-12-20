package com.aiops.vm;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import com.aiops.ops.RemotePathPolicy;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 镜像库：登记和管理目标机上的 ISO 文件。
 *
 * <p>三种来源共用一个记录表，区别只在「字节怎么到目标机」：
 * <ul>
 *   <li>{@code server}：路径本来就有，平台只探测一下，不搬运；</li>
 *   <li>{@code upload}：字节由浏览器经应用服务器转交（见 {@code FileTransferService}），
 *       本类只负责把记录建出来、把最终大小写回去；</li>
 *   <li>{@code download}：由目标机自己 {@code curl} 到目标路径，命令由本类拼，
 *       参数逐个校验后交给受控写通道。</li>
 * </ul>
 *
 * <p>写操作一律走 {@link ManagedExecutor}：它带总开关、部署授权和审计，
 * 与网站 / 文件共享 / 容器写操作是同一条通道。只读探测走原来的 SSH 读通道。
 */
@Service
public class VmIsoService {

    /** 一次探测命令最多带多少条路径：有界，避免一页记录拖出几十次 SSH。 */
    private static final int BATCH_PROBE_MAX_ROWS = 100;

    /** 一次探测命令拼接后的路径总字节数上限（按 UTF-8 计）；超出的记录按「未确认」返回。 */
    private static final int BATCH_PROBE_MAX_BYTES = 48 * 1024;

    private static final int PROBE_TIMEOUT_SECONDS = 30;

    /** 下载大镜像允许一小时，和文件传输的额度一致。 */
    private static final int DOWNLOAD_TIMEOUT_SECONDS = 300;

    private final VmIsoRepo repo;
    private final HostService hostService;
    private final ManagedExecutor managed;
    private final SshExecutor ssh;
    private final SshReadGate gate;

    public VmIsoService(VmIsoRepo repo, HostService hostService, ManagedExecutor managed,
                        SshExecutor ssh, SshReadGate gate) {
        this.repo = repo;
        this.hostService = hostService;
        this.managed = managed;
        this.ssh = ssh;
        this.gate = gate;
    }

    /**
     * 某台主机上的镜像列表。
     *
     * <p>只探测一次：整页路径拼进一条有界命令，一次 SSH 拿回全部结论。
     * 探测不到（连接失败 / 超时 / 输出对不上）一律标 UNKNOWN，**不改库**——
     * 记录是操作留痕，不该被一次采样抹掉。
     */
    public List<VmIsoView> list(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        List<VmIso> rows = repo.findByHostIdOrderByCreatedAtDesc(hostId);
        Map<Integer, ProbeResult> probes = probeBatch(h, rows);
        List<VmIsoView> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            ProbeResult r = probes.getOrDefault(i, ProbeResult.UNKNOWN);
            out.add(VmIsoView.of(rows.get(i), r));
        }
        return out;
    }

    /** 服务器选择：登记目标机上已有的文件。存在性先探测，不存在直接拒绝。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VmIsoView registerExisting(Long hostId, String name, String type, String rawPath,
                                      String description, String operator) {
        String path = requireIsoPath(rawPath);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        managed.assertWritable(hostId, operator);
        repo.findByHostIdAndPath(hostId, path).ifPresent(x -> {
            throw new BizException(400, "这个路径已经登记过了：" + path);
        });
        ProbeResult probe = probeOne(h, path);
        if (probe.isUnknown()) {
            throw unknownProbe();
        }
        if (!probe.isExists()) {
            throw new BizException(400, "目标机上没有这个文件：" + path);
        }
        VmIso row = base(hostId, name, type, path, description, operator);
        managed.assertWritable(hostId, operator);
        row.setSource(VmIso.SOURCE_SERVER);
        row.setStatus(VmIso.STATUS_READY);
        row.setSizeBytes(probe.size());
        return VmIsoView.of(repo.save(row), probe);
    }

    /**
     * 上传来源：先建一条 pending 记录，字节由前端分片传到目标机后再回填。
     *
     * <p>为什么不在这里直接传：上传是几十 GB 级的流式过程，接口返回前不能让浏览器
     * 一直挂着；分片与续传已经有 {@code FileTransferService} 那套基础设施。
     */
    @Transactional
    public VmIsoView prepareUpload(Long hostId, String name, String type, String rawPath,
                                   String description, String operator) {
        String path = requireIsoPath(rawPath);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        // 上传是写操作：总开关与部署授权先过，避免传完几十 GB 才被拒
        managed.assertWritable(hostId, operator);
        repo.findByHostIdAndPath(hostId, path).ifPresent(x -> {
            throw new BizException(400, "这个路径已经登记过了：" + path);
        });
        VmIso row = base(hostId, name, type, path, description, operator);
        row.setSource(VmIso.SOURCE_UPLOAD);
        row.setStatus(VmIso.STATUS_TRANSFERRING);
        // 还没传完，目标机上有什么未知，不能当成已存在
        return VmIsoView.of(repo.save(row), ProbeResult.UNKNOWN);
    }

    /** 上传完成后回填：文件已经落到目标机，记录转成就绪。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VmIsoView finishUpload(Long hostId, Long id, String operator) {
        VmIso row = requireOnHost(hostId, id);
        Host h = hostService.require(row.getHostId());
        hostService.assertCanUse(h, operator);
        managed.assertWritable(hostId, operator);
        ProbeResult probe = probeOne(h, row.getPath());
        managed.assertWritable(hostId, operator);
        if (probe.isUnknown()) {
            // 上传已经结束，不能抛错：前端会按失败回填。停在 transferring 又会一直显示上传中，
            // 转成待确认，等下次列表探测到文件时自动恢复就绪
            row.setStatus(VmIso.STATUS_UNVERIFIED);
            row.setError("上传已结束，暂时无法确认镜像文件，请稍后刷新");
            return VmIsoView.of(repo.save(row), probe);
        }
        row.setStatus(probe.isExists() ? VmIso.STATUS_READY : VmIso.STATUS_FAILED);
        if (!probe.isExists()) {
            row.setError("上传后目标机上没有找到这个文件");
        } else {
            row.setError(null);
            row.setSizeBytes(probe.size());
        }
        return VmIsoView.of(repo.save(row), probe);
    }

    /**
     * 远程下载：由目标机自己把 URL 拉到目标路径。
     *
     * <p>命令里的 URL 用单引号整体包裹（{@link ManagedArgs#quote}），协议只允许
     * http/https —— 否则 {@code file://} 能把本机文件复制到任意可写目录。
     *
     * <p>这里刻意不在事务里跑：下载是分钟级 SSH，绑着数据库事务会把连接池占死；
     * 而且失败时要把 FAILED 写进库，如果和下载同一个事务，抛出去就等于把失败记录一起回滚。
     * 子操作（{@code repo.save}）各自开事务，先提交记录再开始下载。
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VmIsoView downloadFromUrl(Long hostId, String name, String type, String url,
                                     String rawPath, String description, String operator) {
        String path = requireIsoPath(rawPath);
        String target = requireUrl(url);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        managed.assertWritable(hostId, operator);
        repo.findByHostIdAndPath(hostId, path).ifPresent(x -> {
            throw new BizException(400, "这个路径已经登记过了：" + path);
        });

        VmIso row = base(hostId, name, type, path, description, operator);
        row.setSource(VmIso.SOURCE_DOWNLOAD);
        row.setStatus(VmIso.STATUS_TRANSFERRING);
        row = repo.save(row);

        // 先下到同目录的唯一 part 文件，成功了再用 ln 原子发布到最终路径：
        // 半途断开不会在目标路径留下半截镜像，并发创建时 ln 失败而不是覆盖。
        String part = path + ".part-" + UUID.randomUUID();
        String cmd = String.join("\n",
            "set -e",
            "umask 077",
            "final=" + ManagedArgs.quote(path),
            "part=" + ManagedArgs.quote(part),
            "if [ -e \"$final\" ] || [ -L \"$final\" ]; then echo '@@EXISTS'; exit 1; fi",
            // 只清理本次的 part，别人正在下的文件不动
            "trap 'rm -f \"$part\"' EXIT",
            "mkdir -p \"$(dirname \"$final\")\"",
            "pin=$(python3 -c " + ManagedArgs.quote(DOWNLOAD_RESOLVER) + " " + ManagedArgs.quote(target) + ")",
            "curl -fsSL --max-redirs 0 --noproxy '*' --resolve \"$pin\" --retry 2 -o \"$part\" " + ManagedArgs.quote(target),
            "[ -s \"$part\" ] || { echo '@@EMPTY'; exit 1; }",
            "ln \"$part\" \"$final\"",
            "rm -f \"$part\"",
            "echo '@@DOWNLOADED'");
        try {
            managed.write(hostId, operator, "下载镜像 " + path, ManagedSource.VM_ISO, cmd,
                DOWNLOAD_TIMEOUT_SECONDS);
        } catch (RuntimeException e) {
            row.setStatus(VmIso.STATUS_FAILED);
            row.setError(shortText(e.getMessage()));
            try {
                repo.save(row);
            } catch (RuntimeException ignored) {
                // 落库失败也不能盖掉真正的下载错误
            }
            throw e;
        }
        ProbeResult probe = probeOne(h, path);
        if (probe.isUnknown()) {
            // 命令结束了但确认不了文件：停在 transferring 会永远显示「下载中」，
            // 转成一个明确的待确认状态，不重试下载
            row.setStatus(VmIso.STATUS_UNVERIFIED);
            row.setError("下载命令已结束，暂时无法确认镜像文件，请稍后刷新");
            return VmIsoView.of(repo.save(row), probe);
        }
        row.setStatus(probe.isExists() ? VmIso.STATUS_READY : VmIso.STATUS_FAILED);
        if (probe.isExists()) {
            row.setError(null);
            row.setSizeBytes(probe.size());
        } else {
            row.setError("下载命令已完成，但目标路径上没有找到文件");
        }
        return VmIsoView.of(repo.save(row), probe);
    }

    /** 改名称 / 发行版 / 描述；路径不动（路径一动就等于换了一个文件）。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VmIsoView update(Long hostId, Long id, String name, String type, String description, String operator) {
        VmIso row = requireOnHost(hostId, id);
        Host h = hostService.require(row.getHostId());
        hostService.assertCanUse(h, operator);
        if (!isBlank(name)) {
            row.setName(requireName(name));
        }
        if (type != null) {
            row.setType(type.trim());
        }
        if (description != null) {
            row.setDescription(description.trim().isEmpty() ? null : description.trim());
        }
        ProbeResult probe = probeOne(h, row.getPath());
        managed.assertWritable(hostId, operator);
        return VmIsoView.of(repo.save(row), probe);
    }

    /**
     * 删除记录；{@code deleteFile} 为真时连目标机上的文件一起删。
     *
     * <p>删文件是写操作，必须过受控写通道；只删记录则不动目标机。
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String delete(Long hostId, Long id, boolean deleteFile, String operator) {
        VmIso row = requireOnHost(hostId, id);
        Host h = hostService.require(row.getHostId());
        hostService.assertCanUse(h, operator);
        managed.assertWritable(hostId, operator);
        if (deleteFile) {
            String cmd = "rm -f " + ManagedArgs.quote(row.getPath()) + " && echo '@@DELETED'";
            managed.write(row.getHostId(), operator, "删除镜像文件 " + row.getPath(),
                ManagedSource.VM_ISO, cmd);
        }
        repo.delete(row);
        return "deleted";
    }

    /**
     * 上传失败时把记录标成失败，不删除：失败原因要留在列表里给人看。
     *
     * <p>和别的写操作一样要过主机归属校验 —— 否则拿到一个 id 就能把别人主机上的
     * 镜像记录改成失败（记录状态是共享可见的，属于越权写入）。
     */
    @Transactional
    public void markFailed(Long hostId, Long id, String reason, String operator) {
        VmIso row = requireOnHost(hostId, id);
        Host h = hostService.require(row.getHostId());
        hostService.assertCanUse(h, operator);
        row.setStatus(VmIso.STATUS_FAILED);
        row.setError(shortText(reason));
        repo.save(row);
    }

    private VmIso requireOnHost(Long hostId, Long id) {
        VmIso row = require(id);
        if (!row.getHostId().equals(hostId)) throw new BizException(404, "该主机下没有此镜像");
        return row;
    }

    public VmIso require(Long id) {
        return repo.findById(id).orElseThrow(() -> new BizException(404, "镜像记录不存在"));
    }

    // ---------- 内部 ----------

    private VmIso base(Long hostId, String name, String type, String path,
                       String description, String operator) {
        VmIso row = new VmIso();
        row.setHostId(hostId);
        row.setName(requireName(name));
        row.setType(type == null ? "" : type.trim());
        row.setPath(path);
        row.setDescription(description == null || description.trim().isEmpty()
            ? null : description.trim());
        row.setCreatedBy(operator);
        return row;
    }

    /** 名称不能空、不能过长；空名字在前端会被文件名回填，这里再兜一次。 */
    private static String requireName(String name) {
        String v = name == null ? "" : name.trim();
        if (v.isEmpty()) {
            throw new BizException(400, "请填写镜像名称");
        }
        if (v.length() > 200) {
            throw new BizException(400, "镜像名称过长（上限 200 字）");
        }
        return v;
    }

    /**
     * ISO 路径：必须是绝对路径、落在允许写入的位置、以 .iso 结尾。
     *
     * <p>这里借用文件管理的写路径规则：镜像就是往目标机写文件，
     * 系统目录与口令目录一视同仁地拒绝。
     */
    static String requireIsoPath(String raw) {
        String path = RemotePathPolicy.uploadTarget(raw);
        if (!path.toLowerCase(Locale.ROOT).endsWith(".iso")) {
            throw new BizException(400, "镜像路径必须以 .iso 结尾");
        }
        return path;
    }

    /** 下载地址只放行 http / https：file:// 会把本机文件搬到可写目录。 */
    // 在真正发起连接的主机解析，固定本次连接地址，跨域跳转须重新提交。
    private static final String DOWNLOAD_RESOLVER = """
        import ipaddress, socket, sys, urllib.parse
        u = urllib.parse.urlsplit(sys.argv[1])
        port = u.port or (443 if u.scheme == 'https' else 80)
        addresses = [ipaddress.ip_address(x[4][0]) for x in socket.getaddrinfo(u.hostname, port, type=socket.SOCK_STREAM)]
        if not addresses or not all(ip.is_global and not ip.is_multicast and not ip.is_reserved for ip in addresses):
            sys.exit("请使用公网镜像地址或改用上传")
        ip = addresses[0]
        print("%s:%s:%s" % (u.hostname,port,str(ip) if ip.version == 4 else "["+str(ip)+"]"))
        """;

    private static String requireUrl(String raw) {
        String v = raw == null ? "" : raw.trim();
        try {
            var uri = java.net.URI.create(v);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) { throw new BizException(400, "请填写有效的镜像下载地址"); }
        String lower = v.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new BizException(400, "下载地址只能是 http 或 https 开头");
        }
        if (v.length() > 2000) {
            throw new BizException(400, "下载地址过长");
        }
        if (v.contains("'") || v.contains("\"") || v.contains("`") || v.contains("$")
            || v.contains("\n") || v.contains("\r") || v.contains(" ")) {
            throw new BizException(400, "下载地址里有不允许的字符");
        }
        return v;
    }

    /**
     * 单条路径探测，复用批量探测的同一条命令，保证两边结论口径一致。
     *
     * <p>留空或连接失败返回 UNKNOWN：拿不准时不下结论。
     */
    private ProbeResult probeOne(Host h, String path) {
        Map<Integer, ProbeResult> r = probeBatch(h, List.of(probeRow(path)));
        return r.getOrDefault(0, ProbeResult.UNKNOWN);
    }

    /** probeBatch 只用到路径，单独造一个壳，避免为此查库。 */
    private static VmIso probeRow(String path) {
        VmIso row = new VmIso();
        row.setPath(path);
        return row;
    }

    /**
     * 一次 SSH 探测最多 {@value #BATCH_PROBE_MAX_ROWS} 条路径。
     *
     * <p>输出用「序号」而不是路径本身当标识：路径里有分隔符、换行或引号时，
     * 按路径回填会错行；序号是命令自己数出来的，和解析端一一对应。
     * 超出条数或总长度的记录不探测，直接按 UNKNOWN 返回 —— 宁可显示「未确认」，
     * 也不让一页列表拖出多次 30 秒超时。
     */
    private Map<Integer, ProbeResult> probeBatch(Host h, List<VmIso> rows) {
        Map<Integer, ProbeResult> out = new HashMap<>();
        if (rows == null || rows.isEmpty()) {
            return out;
        }
        String password = hostService.decryptPassword(h);
        if (password == null) {
            return out;
        }
        List<Integer> indexes = new ArrayList<>();
        StringBuilder script = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < rows.size() && indexes.size() < BATCH_PROBE_MAX_ROWS; i++) {
            String path = rows.get(i).getPath();
            if (path == null || path.isEmpty()) {
                continue;
            }
            String line = "p=" + ManagedArgs.quote(path) + "\n"
                + "if [ -f \"$p\" ]; then echo \"@@" + i + "|EXISTS|"
                + "$(stat -c %s \"$p\" 2>/dev/null || echo 0)\"; "
                + "else echo \"@@" + i + "|MISSING|0\"; fi\n";
            bytes += line.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > BATCH_PROBE_MAX_BYTES) {
                break;
            }
            script.append(line);
            indexes.add(i);
        }
        if (indexes.isEmpty()) {
            return out;
        }
        String stdout;
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            SshExecutor.SshExecResult r = ssh.exec(h, password, script.toString(),
                PROBE_TIMEOUT_SECONDS);
            if (r == null || !r.isSuccess() || r.stdout() == null) {
                return out;
            }
            stdout = r.stdout();
        } catch (RuntimeException e) {
            // 连接异常同样只是「没探测到」，不能把整页拉崩
            return out;
        }
        int parsed = 0;
        for (String line : stdout.split("\n")) {
            String s = line.trim();
            if (!s.startsWith("@@")) {
                continue;
            }
            int bar = s.indexOf('|');
            if (bar < 0) {
                continue;
            }
            int idx;
            try {
                idx = Integer.parseInt(s.substring(2, bar).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (!indexes.contains(idx) || out.containsKey(idx)) {
                continue;
            }
            String rest = s.substring(bar + 1);
            if (rest.startsWith("EXISTS|")) {
                out.put(idx, ProbeResult.exists(parseSize(rest.substring("EXISTS|".length()))));
                parsed++;
            } else if (rest.startsWith("MISSING|")) {
                out.put(idx, ProbeResult.MISSING);
                parsed++;
            }
        }
        if (parsed != indexes.size()) {
            // 输出不完整就当整批没结论：半份结果比没有更容易误导
            return new HashMap<>();
        }
        return out;
    }

    private static long parseSize(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static BizException unknownProbe() {
        return new BizException(502, "暂时无法确认目标机上的镜像文件，请稍后重试");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String shortText(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 480 ? t.substring(0, 480) : t;
    }

    /**
     * 一次探测的结论。
     *
     * <p>为什么要 UNKNOWN：探测不到（连不上、超时、输出对不上）和「文件真没了」
     * 是两回事，前者不能拿来当结论，否则一次 SSH 抖动就能让整页显示「已删除」。
     *
     * @param state EXISTS / MISSING / UNKNOWN
     * @param size  文件字节数；仅 EXISTS 时有意义
     */
    private record ProbeResult(String state, long size) {

        static final String STATE_EXISTS = "EXISTS";
        static final String STATE_MISSING = "MISSING";
        static final String STATE_UNKNOWN = "UNKNOWN";

        static final ProbeResult MISSING = new ProbeResult(STATE_MISSING, 0);
        static final ProbeResult UNKNOWN = new ProbeResult(STATE_UNKNOWN, 0);

        static ProbeResult exists(long size) {
            return new ProbeResult(STATE_EXISTS, Math.max(0, size));
        }

        boolean isExists() {
            return STATE_EXISTS.equals(state);
        }

        boolean isUnknown() {
            return STATE_UNKNOWN.equals(state);
        }
    }

    /**
     * 返回给前端的镜像。
     *
     * @param exists      目标机上是否确认还有这个文件；UNKNOWN 时固定 false
     * @param probeStatus 探测结论 EXISTS / MISSING / UNKNOWN；前端优先按它显示「未确认」
     */
    public record VmIsoView(Long id, Long hostId, String name, String type, String source,
                            String path, String status, long sizeBytes, String description,
                            String error, String createdBy, String createdAt, boolean exists,
                            String probeStatus) {

        static VmIsoView of(VmIso row, ProbeResult probe) {
            ProbeResult p = probe == null ? ProbeResult.UNKNOWN : probe;
            String status = row.getStatus();
            String error = row.getError();
            long size = row.getSizeBytes();
            if (VmIso.STATUS_UNVERIFIED.equals(status)) {
                // 待确认只改展示，不改持久化：确认到文件就当就绪，确认不到就当失败
                if (p.isExists()) {
                    status = VmIso.STATUS_READY;
                    size = p.size();
                    error = null;
                } else if (ProbeResult.STATE_MISSING.equals(p.state())) {
                    status = VmIso.STATUS_FAILED;
                    error = "导入结束后未找到镜像文件";
                }
            }
            return new VmIsoView(row.getId(), row.getHostId(), row.getName(), row.getType(),
                row.getSource(), row.getPath(), status, size,
                row.getDescription(), error, row.getCreatedBy(),
                row.getCreatedAt() == null ? null : row.getCreatedAt().toString(),
                p.isExists(), p.state());
        }
    }
}
