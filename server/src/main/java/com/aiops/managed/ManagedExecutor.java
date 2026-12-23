package com.aiops.managed;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 受控写操作的执行通道。
 *
 * <p>平台新增的「写目标机」功能（网站、运行环境、容器创建、文件共享、SSH 配置、
 * 磁盘分区）都从这里执行命令，不走 {@code CommandGuard} —— 走不过去，也不该走：
 * 护栏判定的是「人/模型让它执行什么」，而这里执行的是**平台自己按模板拼出来的命令**，
 * 参数已经逐个白名单校验过，不拼用户原文、不经过模型。
 *
 * <p>这和既有的 {@code FirewallAdminService} / {@code VmService} 是同一条路数，
 * 只是抽成一份公用的，免得每个新模块各写一遍连接、审计、错误处理。
 *
 * <h3>三条不可让步的规矩</h3>
 * <ol>
 *   <li><b>命令只能由服务端拼</b>。调用方传的是结构化的参数（名字、端口、路径），
 *       不是一段 shell；本类负责把它们拼成命令，并在拼之前校验。</li>
 *   <li><b>每次执行都尝试记录审计</b>。审计写入失败单独报告，避免重复执行。</li>
 *   <li><b>标记归属</b>。平台创建的资源（站点配置、共享目录、SSH 片段…）都带
 *       {@link #MARKER} 标记，删除时只认带标记的，和防火墙那条 {@code aiops-managed}
 *       规则同一套思路：平台只动自己建的。</li>
 * </ol>
 */
@Service
public class ManagedExecutor {
    private static final Logger log = LoggerFactory.getLogger(ManagedExecutor.class);

    /** 平台管理资源的统一标记。配置文件名、注释行、目录名都用它。 */
    public static final String MARKER = "aiops-managed";

    /** 默认超时：写操作要跑包管理器、重启服务，比只读慢得多。 */
    private static final int DEFAULT_TIMEOUT_SECONDS = 120;

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private com.aiops.notice.NoticeService notices;
    public static final ScopedValue<java.util.concurrent.atomic.AtomicBoolean> AUDIT_FAILED = ScopedValue.newInstance();

    /**
     * 部署授权检查。
     *
     * <p>托管写通道**必须**过这道关：只检查「能不能用这台主机」是不够的 ——
     * 共享主机上的只读成员也有使用权，但不能改分区、改 SSH 配置。
     * 这道判断和终端、批量执行、Agent 工具用的是同一个
     * {@code DeployGrantService.canMakeChanges}，口径一致。
     *
     * <p>可选注入：单测里不装配时按放行处理，
     * 生产环境由容器注入。
     */
    private com.aiops.deploy.DeployGrantService deployGrants;

    /** 查操作者账号用：部署授权按 userId 判定，而写通道拿到的是用户名。 */
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;

    /** 默认值由 application.yaml 定义。开启后仍需通过 {@link #assertCanWrite}。 */
    @Value("${aiops.managed.enabled:true}")
    private boolean enabled;
    @Value("${aiops.release.enabled:${aiops.managed.enabled:true}}")
    private boolean releaseEnabled;

    public ManagedExecutor(HostService hostService, SshExecutor ssh,
                           SshReadGate gate, AuditQueryService audit,
                           com.aiops.repo.UserRepositories.UserRepo userRepo) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.userRepo = userRepo;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isReleaseEnabled() { return releaseEnabled; }

    public void assertReleaseWritable(Long hostId, String operator) {
        if (!releaseEnabled) throw new BizException(403,"此实例未开启项目发布");
        assertCanWrite(hostService.require(hostId),operator);
    }

    public String writeRelease(Long hostId,String operator,String kind,String command,int timeout) {
        if (!releaseEnabled) throw new BizException(403,"此实例未开启项目发布");
        Host host=hostService.require(hostId);
        assertCanWrite(host,operator);
        return execWrite(host,operator,kind,ManagedSource.RELEASE,command,timeout,false);
    }

    /** 可选注入：单测不装配时按「无部署授权体系」处理。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeployGrants(com.aiops.deploy.DeployGrantService deployGrants) {
        this.deployGrants = deployGrants;
    }

    /**
     * 执行一条平台拼装的命令。
     *
     * @param hostId    目标主机
     * @param operator  操作者账号（写审计）
     * @param kind      这次操作的类别，会显示在审计记录里，例如「创建网站」
     * @param source    审计来源，用 {@link ManagedSource} 里的常量
     * @param command   已经拼好、且参数已校验的命令
     * @return 命令的标准输出
     * @throws BizException 连接失败、超时、退出码非 0
     */
    /**
     * 写操作的前置门禁：在任何探测之前调用。
     *
     * <p>为什么单独一个方法：写接口通常先读一次状态再决定怎么写
     * （磁盘先读 lsblk、nginx 先读 conf），如果门禁只放在「写的那一刻」，
     * 关闭状态下调用方会先拿到「读不到磁盘」这类 404，看起来像功能坏了，
     * 而不是「功能被关掉了」。门禁放最前面，报错才准确。
     */
    public void assertWritable(Long hostId, String operator) {
        if (!enabled) {
            throw new BizException(403, "平台写操作当前被关闭（aiops.managed.enabled=false）");
        }
        assertCanWrite(hostService.require(hostId), operator);
    }

    /** 已加载主机的写入入口，校验与执行共用同一份主机对象。 */
    public void assertHostWritable(Host host, String operator) {
        if (!enabled) throw new BizException(403, "平台写操作当前被关闭（aiops.managed.enabled=false）");
        assertCanWrite(host, operator);
    }

    /**
     * 主机管理级写操作门禁（如 SSH 配置/密钥、凭据治理等可能接管主机的能力）：
     * 除受控写总开关与写权限外，团队共享主机额外要求 {@code TeamRole.ADMIN}。
     */
    public void assertManageable(Long hostId, String operator) {
        manageableHost(hostId, operator);
    }

    private Host manageableHost(Long hostId, String operator) {
        if (!enabled) {
            throw new BizException(403, "平台写操作当前被关闭（aiops.managed.enabled=false）");
        }
        Host h = hostService.require(hostId);
        hostService.assertCanManageHost(h, operator);
        assertCanWrite(h, operator);
        return h;
    }

    public String write(Long hostId, String operator, String kind, String source, String command) {
        Host h = require(hostId, operator);
        return write(h.getId(), operator, kind, source, command, DEFAULT_TIMEOUT_SECONDS);
    }

    public String write(Long hostId, String operator, String kind, String source, String command,
                        int timeoutSeconds) {
        if (!enabled) {
            throw new BizException(403, "平台写操作当前被关闭（aiops.managed.enabled=false）");
        }
        Host h = hostService.require(hostId);
        assertCanWrite(h, operator);
        return execWrite(h, operator, kind, source, command, timeoutSeconds, false);
    }

    /** 含系统口令的命令不参与审计模板指纹，避免产生可离线猜测口令的哈希。 */
    /** 将敏感载荷仅交给 SSH 标准输入，命令和审计中都不包含载荷。 */
    public String writeSensitiveInput(Long hostId, String operator, String kind, String source,
                                      String command, int timeout, byte[] input) {
        Host host = manageableHost(hostId, operator);
        return execWrite(host, operator, kind, source, command, timeout, true, input);
    }

    public String writeSensitive(Long hostId, String operator, String kind, String source,
                                 String command, int timeoutSeconds) {
        if (!enabled) throw new BizException(403, "平台写操作当前被关闭（aiops.managed.enabled=false）");
        Host h = hostService.require(hostId);
        assertCanWrite(h, operator);
        return execWrite(h, operator, kind, source, command, timeoutSeconds, true);
    }

    /**
     * 写操作前统一检查：主机使用权 + 部署授权。
     *
     * <p>两道都要过。第一道防的是「不认识的机器」；第二道防的是
     * 「能看到这台机器、但没有改它的授权」—— 共享主机上只读成员的典型情形。
     */
    private void assertCanWrite(Host h, String operator) {
        hostService.assertCanUse(h, operator);
        if (deployGrants == null) {
            return;
        }
        var user = userRepo == null ? null : userRepo.findByUsername(operator).orElse(null);
        if (user == null) {
            // 查不到账号时按「不允许」处理：宁可拦住，也不要给一个来历不明的操作者放行
            throw new BizException(403, "找不到操作者账号，拒绝写入");
        }
        if (!deployGrants.canMakeChanges(user.getId(), h.getId())) {
            throw new BizException(403,
                "当前账号对这台主机只有查看权限，不能执行变更操作。"
                    + "个人版请使用自己的主机；团队版请联系团队管理员调整角色");
        }
    }

    private String execWrite(Host h, String operator, String kind, String source,
                             String command, int timeoutSeconds, boolean sensitive) {
        return execWrite(h, operator, kind, source, command, timeoutSeconds, sensitive, null);
    }

    /** 固定安装脚本通过 SSH 标准输入传输，令牌不会出现在命令参数和审计正文中。 */
    public String runAdminScript(long hostId, String operator, String expectedFingerprint, Long expectedTeam,
                                 String kind, String source, byte[] script, int timeout) {
        Host host = manageableHost(hostId, operator);
        if (expectedFingerprint == null || expectedFingerprint.isBlank()
            || !expectedFingerprint.equals(host.getHostKeyFp()) || !java.util.Objects.equals(expectedTeam, host.getTeamId()))
            throw new BizException(409, "主机身份或归属已变化，请重新核对");
        return execWrite(host, operator, kind, source, "bash -s", timeout, true, script);
    }

    /** 固定托管脚本通过 stdin 传递私钥等敏感输入，仍执行完整写权限检查。 */
    public String runWriteScript(long hostId, String operator, String expectedFingerprint, Long expectedTeam,
                                 String kind, String source, byte[] script, int timeout) {
        assertWritable(hostId, operator);
        Host host = require(hostId, operator);
        if (expectedFingerprint == null || expectedFingerprint.isBlank()
            || !expectedFingerprint.equals(host.getHostKeyFp()) || !java.util.Objects.equals(expectedTeam, host.getTeamId()))
            throw new BizException(409, "主机身份或归属已变化，请重新核对");
        return execWrite(host, operator, kind, source, "bash -s", timeout, true, script);
    }

    /** Fixed server-owned read templates only. Secrets travel through stdin and never enter audit commands. */
    public String runReadScript(long hostId, String operator, String expectedFingerprint, Long expectedTeam,
                                String kind, String source, byte[] script, int timeout) {
        Host host = require(hostId, operator);
        if (expectedFingerprint == null || expectedFingerprint.isBlank()
            || !expectedFingerprint.equals(host.getHostKeyFp()) || !java.util.Objects.equals(expectedTeam, host.getTeamId()))
            throw new BizException(409, "主机身份或归属已变化，请重新核对");
        // The shared executor records outcome and passes stdin; write authorization lives in its write callers.
        return execWrite(host, operator, kind, source, "bash -s", timeout, true, script);
    }

    private String execWrite(Host h, String operator, String kind, String source,
                             String command, int timeoutSeconds, boolean sensitive, byte[] input) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        // 超时有上限：包管理器卡住时不能把整条请求线程一起拖死
        int timeout = Math.max(10, Math.min(timeoutSeconds, SshExecutor.MAX_COMMAND_TIMEOUT_SECONDS));

        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = input == null ? ssh.exec(h, password, command, timeout)
                : ssh.execWithInput(h, password, command, timeout, input);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null
                : (r == null ? "连接主机失败"
                    : (blank(r.errorMessage()) ? "退出码 " + r.exitCode() : r.errorMessage()));

            try {
                audit.recordForHost(h, operator, auditSummary(kind, sensitive ? "<敏感命令>" : command), source, ok, AuditQueryService.sanitize(reason),
                    r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                reportAuditFailure(h.getId(), operator, source, ok, ex);
            }

            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            if (!ok) {
                String detail = failureDetail(r);
                throw new BizException(500, detail.isBlank()
                    ? "命令执行失败（退出码 " + r.exitCode() + "）" : detail);
            }
            log.info("受控操作完成 host={} by={} kind={}", h.getId(), operator, kind);
            return r.stdout() == null ? "" : r.stdout();
        }
    }

    /** 只读探测：拼出来的查询命令，失败不抛（返回原始输出，交给调用方解析）。 */
    public String read(Host h, String operator, String kind, String source, String command) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = ssh.exec(h, password, command, 60);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            try {
                audit.recordForHost(h, operator, kind, source, r != null && r.isSuccess(),
                    r == null ? "连接主机失败" : null,
                    r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                reportAuditFailure(h.getId(), operator, source, r != null && r.isSuccess(), ex);
            }
            return r == null || r.stdout() == null ? "" : r.stdout();
        }
    }

    /** 校验主机归属并返回实体。所有写入口都先过这一步。 */
    public Host require(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        return h;
    }

    private void reportAuditFailure(Long hostId, String operator, String source, boolean ok, RuntimeException cause) {
        // 命令已经下发，不能把审计故障转换成可重试的执行错误。
        log.error("托管操作审计未确认 host={} source={} commandOk={} type={}",
            hostId, source, ok, cause.getClass().getSimpleName());
        if (AUDIT_FAILED.isBound()) AUDIT_FAILED.get().set(true);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request
                && request.getResponse() != null && !request.getResponse().isCommitted()) {
            request.getResponse().setHeader("X-ZOps-Audit", "unconfirmed");
        } else if (notices != null) {
            try {
                notices.notifyAuditFailure(operator, hostId, ok);
            } catch (RuntimeException failure) {
                log.error("审计异常通知未送达 host={} type={}", hostId, failure.getClass().getSimpleName());
            }
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** Base64配置可能含口令，指纹只覆盖脱敏模板，不把可逆载荷带入审计。 */
    static String auditSummary(String kind, String command) {
        String safe = AuditQueryService.sanitize(command)
            .replaceAll("'[A-Za-z0-9+/=]{80,}'", "'<配置载荷>'");
        try {
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(safe.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return kind + " [模板SHA256=" + hash + "]";
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256不可用", e);
        }
    }

    /**
     * 拼失败原因：先取框架给的错误，再看 stderr，最后看 stdout。
     *
     * <p><b>为什么必须看 stdout</b>：本类各模块拼的命令普遍带 {@code 2>&1}
     * （{@code docker compose}、{@code systemctl} 的输出本身就是混着来的），
     * 真正的报错会被合并进标准输出，stderr 是空的。只读 stderr 的话，
     * 「端口被占用」这种最有用的信息会丢，用户只看到一句
     * 「命令执行失败（退出码 1）」，等于什么都没说。
     */
    static String failureDetail(SshExecutor.SshExecResult r) {
        if (r == null) {
            return "";
        }
        if (!blank(r.errorMessage())) {
            return r.errorMessage();
        }
        String err = tail(r.stderr());
        return err.isBlank() ? tail(r.stdout()) : err;
    }

    /** 取最后几行：命令行的报错通常在末尾，前面的进度日志没有价值。 */
    private static String tail(String text) {
        if (blank(text)) {
            return "";
        }
        String[] lines = text.trim().split("\n");
        int from = Math.max(0, lines.length - 6);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < lines.length; i++) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        return sb.toString().trim();
    }
}
