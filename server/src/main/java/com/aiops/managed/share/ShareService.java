package com.aiops.managed.share;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * 文件共享：探测 SMB / WebDAV / FTP，并管理平台自己建的那部分配置。
 *
 * <h3>三条边界</h3>
 * <ul>
 *   <li><b>只动自己建的。</b>SMB 只改 {@code smb.conf} 里
 *       {@code # aiops-managed begin…end} 之间的区块；WebDAV 只建
 *       {@code aiops-managed-webdav-<name>.service} 这一个单元；
 *       FTP 完全不新增账号（原因见 {@link #createEntry}）。</li>
 *   <li><b>不自动重启。</b>改完配置只做语法校验，启动/停止/重启是单独的按钮。
 *       vsftpd 重启会踢掉正在传文件的用户，smbd 重启会断掉已挂载的会话。</li>
 *   <li><b>校验失败就回滚。</b>smb.conf 改完立刻 {@code testparm -s}，不通过就用
 *       备份覆盖回去 —— 配置文件写坏会让整台机器的共享全挂，比改不动更糟。</li>
 * </ul>
 *
 * <h3>FTP 为什么只读</h3>
 * <p>新建 FTP 账号要么 {@code useradd}（新增系统账号，等于开一个可登录的 shell 用户），
 * 要么改 vsftpd 的虚拟用户库（需要 PAM 与 db_load，配错会让所有 FTP 用户都登不上）。
 * 两种都超出「平台只动自己建的」这条底线，所以这里只展示现有账号与名单配置。
 * 写入能力留给 SMB / WebDAV —— 它们有平台独占的托管区块/单元，风险面小得多。
 */
@Service
public class ShareService {
    private static final Logger log = LoggerFactory.getLogger(ShareService.class);

    /** SMB 托管区块的定位标记（与 {@link ShareParsers} 里拼装的一致）。 */
    static final String SMB_BEGIN = ShareParsers.SMB_BEGIN;
    static final String SMB_END = ShareParsers.SMB_END;

    /** WebDAV 单元的安装目录。与 smbd 一样，单元本身由 platform 独占命名。 */
    static final String WEBDAV_UNIT_DIR = "/etc/systemd/system";

    /**
     * 一次探测三类共享：一次建连，比连三次快，也少三次握手失败的机会。
     *
     * <p>用换行而不是 {@code "; "} 拼接：命令里有 {@code for … do}，
     * 用分号拼会变成 {@code do; …}，那是 shell 语法错误（不是风格问题，命令直接跑不起来）。
     */
    static final String PROBE = String.join("\n",
        "export PATH=$PATH:/usr/sbin:/sbin",
        "echo @@PKG; for p in apt-get dnf yum; do if command -v \"$p\" >/dev/null; then echo \"$p\"; break; fi; done",
        "echo @@SMB_BIN", "command -v smbd 2>/dev/null || true",
        "echo @@SMB_ACTIVE", "systemctl is-active smbd 2>/dev/null || systemctl is-active smb 2>/dev/null || true",
        "echo @@SMB_ENABLED", "systemctl is-enabled smbd 2>/dev/null || systemctl is-enabled smb 2>/dev/null || true",
        "echo @@SMB_CONF", "cat /etc/samba/smb.conf 2>/dev/null || true",
        "echo @@SMB_TESTPARM", "testparm -s 2>/dev/null | head -400 || true",
        "echo @@WEBDAV_BIN", "command -v rclone 2>/dev/null || true",
        "echo @@WEBDAV_UNITS",
        "for f in " + WEBDAV_UNIT_DIR + "/aiops-managed-webdav-*.service; do",
        "  [ -f \"$f\" ] || continue",
        "  echo \"== FILE $f\"",
        "  cat \"$f\" 2>/dev/null || true",
        "  echo \"== ACTIVE $(systemctl is-active \"$(basename \"$f\")\" 2>/dev/null || true)\"",
        "done",
        "echo @@FTP_BIN", "command -v vsftpd 2>/dev/null || true",
        "echo @@FTP_ACTIVE", "systemctl is-active vsftpd 2>/dev/null || true",
        "echo @@FTP_ENABLED", "systemctl is-enabled vsftpd 2>/dev/null || true",
        "echo @@FTP_CONF", "grep -Ei '^[[:space:]]*(userlist_enable|userlist_deny|userlist_file|local_enable|write_enable)' /etc/vsftpd.conf 2>/dev/null || true",
        "echo @@FTP_USERS", "cat /etc/vsftpd.user_list 2>/dev/null || cat /etc/vsftpd/user_list 2>/dev/null || true",
        "echo @@FTP_LOGIN", "awk -F: '$7 !~ /(nologin|false)$/ && $3 >= 1000 {print $1}' /etc/passwd 2>/dev/null | head -50 || true");

    private final ManagedExecutor exec;
    private final FileShareRepo repo;

    public ShareService(ManagedExecutor exec, FileShareRepo repo) {
        this.exec = exec;
        this.repo = repo;
    }

    // ==================== 探测 ====================

    /** 三类共享的安装/运行状态。 */
    public ShareModels.Status status(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取文件共享状态", ManagedSource.SHARE, PROBE);
        if (!raw.contains("@@SMB_BIN") || !raw.contains("@@FTP_LOGIN"))
            throw new BizException(502, "共享组件探测未完成，请核对主机连接后重试");
        return parseStatus(h, raw);
    }

    /** 单类的共享项列表。 */
    public ShareModels.Entries entries(Long hostId, String operator, ShareKind kind) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取文件共享项", ManagedSource.SHARE, PROBE);
        return entriesOf(h, raw, kind);
    }

    /** 包内可见：单测直接喂探测输出验证解析。 */
    ShareModels.Status parseStatus(Host h, String raw) {
        String manager = ShareParsers.section(raw, "@@PKG", "@@SMB_BIN").trim();
        List<ShareModels.KindState> kinds = new ArrayList<>();
        kinds.add(kindState(h, raw, ShareKind.SMB, manager));
        kinds.add(kindState(h, raw, ShareKind.WEBDAV, manager));
        kinds.add(kindState(h, raw, ShareKind.FTP, manager));
        return new ShareModels.Status(h.getId(), h.getName(), kinds,
            List.of("apt-get", "dnf", "yum").contains(manager) ? manager : "");
    }

    public ShareModels.Status install(Long hostId, String operator, ShareKind kind) {
        exec.assertWritable(hostId, operator);
        ShareModels.Status current = status(hostId, operator);
        if (installed(current, kind)) return current;
        if (current.packageManager().isEmpty())
            throw new BizException(400, "未检测到 apt-get、dnf 或 yum，请在主机终端安装后重新探测");
        exec.write(hostId, operator, "安装共享组件 " + kind.label(), ManagedSource.SHARE,
            installCommand(kind, current.packageManager()), 300);
        ShareModels.Status after = status(hostId, operator);
        if (!installed(after, kind))
            throw new BizException(502, "安装命令已结束，但重新探测仍未找到 " + kind.binary() + "，请核对主机");
        return after;
    }

    private boolean installed(ShareModels.Status snapshot, ShareKind kind) {
        return snapshot.kinds().stream().anyMatch(k -> kind.code().equals(k.kind()) && k.installed());
    }

    static String installCommand(ShareKind kind, String manager) {
        String packages = kind.packages(manager);
        String install = switch (manager) {
            case "apt-get" -> "runpkg apt-get update && runpkg apt-get install -y --no-install-recommends -- " + packages;
            case "dnf" -> "runpkg dnf install -y -- " + packages;
            case "yum" -> "runpkg yum install -y -- " + packages;
            default -> throw new BizException(400, "不支持该软件包管理器");
        };
        return String.join("\n", "set -e", "export PATH=$PATH:/usr/sbin:/sbin",
            "exec 9</var/lib", "command -v flock >/dev/null || { echo '主机缺少 flock' >&2; exit 2; }",
            "flock -n 9 || { echo '本机已有组件安装进行中，请稍后重新探测' >&2; exit 3; }",
            "command -v " + kind.binary() + " >/dev/null && exit 0",
            "runpkg() { if [ \"$(id -u)\" = 0 ]; then \"$@\"; else sudo -n -- \"$@\"; fi; }",
            "export DEBIAN_FRONTEND=noninteractive", install + " </dev/null");
    }

    private ShareModels.KindState kindState(Host h, String raw, ShareKind kind, String manager) {
        return switch (kind) {
            case SMB -> {
                String bin = ShareParsers.section(raw, "@@SMB_BIN", "@@SMB_ACTIVE").trim();
                boolean installed = !bin.isEmpty();
                boolean running = serviceRunning(raw, "SMB");
                boolean enabled = "enabled".equals(ShareParsers.section(raw,
                    "@@SMB_ENABLED", "@@SMB_CONF").trim());
                List<ShareParsers.SmbShare> shares = ShareParsers.parseSmb(
                    ShareParsers.section(raw, "@@SMB_CONF", "@@SMB_TESTPARM"));
                String note = installed
                    ? (running ? "" : "smbd 已安装但未运行，请选择「启动服务」")
                    : "未检测到 Samba 服务程序 smbd";
                yield new ShareModels.KindState(kind.code(), kind.label(), installed, running,
                    enabled, shares.size(), "smbd", note, kind.installHint(manager));
            }
            case WEBDAV -> {
                String bin = ShareParsers.section(raw, "@@WEBDAV_BIN", "@@WEBDAV_UNITS").trim();
                boolean installed = !bin.isEmpty();
                List<ShareParsers.WebdavUnit> units = ShareParsers.parseWebdavUnits(
                    ShareParsers.section(raw, "@@WEBDAV_UNITS", "@@FTP_BIN"));
                boolean anyActive = units.stream().anyMatch(ShareParsers.WebdavUnit::active);
                String note = installed
                    ? "用 rclone 起共享，每个共享一个独立单元；平台只建、只删自己的单元"
                    : "未检测到 WebDAV 组件 rclone";
                yield new ShareModels.KindState(kind.code(), kind.label(), installed, anyActive,
                    false, units.size(), "aiops-managed-webdav", note, kind.installHint(manager));
            }
            case FTP -> {
                String bin = ShareParsers.section(raw, "@@FTP_BIN", "@@FTP_ACTIVE").trim();
                boolean installed = !bin.isEmpty();
                boolean running = serviceRunning(raw, "FTP");
                boolean enabled = "enabled".equals(ShareParsers.section(raw,
                    "@@FTP_ENABLED", "@@FTP_CONF").trim());
                List<String> list = ShareParsers.lines(ftpUserlist(raw));
                String note = installed
                    ? "FTP 只展示现有账号与名单，不在平台上新建账号"
                    : "未检测到 FTP 服务程序 vsftpd";
                yield new ShareModels.KindState(kind.code(), kind.label(), installed, running,
                    enabled, list.size(), "vsftpd", note, kind.installHint(manager));
            }
        };
    }

    private static boolean serviceRunning(String raw, String protocol) {
        String marker = "@@" + protocol;
        return "active".equals(ShareParsers.section(raw, marker + "_ACTIVE", marker + "_ENABLED").trim());
    }

    /** 包内可见：单测直接喂探测输出验证解析。 */
    ShareModels.Entries entriesOf(Host h, String raw, ShareKind kind) {
        return switch (kind) {
            case SMB -> {
                List<ShareParsers.SmbShare> shares = ShareParsers.parseSmb(
                    ShareParsers.section(raw, "@@SMB_CONF", "@@SMB_TESTPARM"));
                List<ShareModels.Entry> items = new ArrayList<>(shares.size());
                for (ShareParsers.SmbShare s : shares) {
                    items.add(new ShareModels.Entry(s.name(), s.path(), s.readonly(), s.account(),
                        s.managed(), "", s.managed() ? "平台托管" : "主机原有（只读展示）"));
                }
                boolean installed = !ShareParsers.section(raw, "@@SMB_BIN", "@@SMB_ACTIVE")
                    .trim().isEmpty();
                yield new ShareModels.Entries(kind.code(), kind.label(), installed, serviceRunning(raw, "SMB"),
                    "托管区块",
                    "平台只写 " + SMB_BEGIN + " … " + SMB_END + " 之间的段落，主机原有共享一律只读展示。"
                        + "改完会做 testparm -s 校验，不通过自动回滚。",
                    items);
            }
            case WEBDAV -> {
                List<ShareParsers.WebdavUnit> units = ShareParsers.parseWebdavUnits(
                    ShareParsers.section(raw, "@@WEBDAV_UNITS", "@@FTP_BIN"));
                List<ShareModels.Entry> items = new ArrayList<>(units.size());
                for (ShareParsers.WebdavUnit u : units) {
                    items.add(new ShareModels.Entry(u.name(), u.path(), u.readonly(), "",
                        true, u.active() ? "active" : "inactive",
                        u.port() > 0 ? "监听 0.0.0.0:" + u.port() : ""));
                }
                boolean installed = !ShareParsers.section(raw, "@@WEBDAV_BIN", "@@WEBDAV_UNITS")
                    .trim().isEmpty();
                yield new ShareModels.Entries(kind.code(), kind.label(), installed,
                    units.stream().anyMatch(ShareParsers.WebdavUnit::active),
                    "独立 systemd 单元",
                    "每个共享是一个独立的 aiops-managed-webdav-<名字>.service，"
                        + "不带认证、默认只读；端口对公网开放前先在防火墙限制来源。",
                    items);
            }
            case FTP -> {
                String conf = ShareParsers.section(raw, "@@FTP_CONF", "@@FTP_USERS");
                List<String> list = ShareParsers.lines(ftpUserlist(raw));
                List<String> logins = ShareParsers.lines(
                    ShareParsers.section(raw, "@@FTP_LOGIN", null));
                List<ShareModels.Entry> items = new ArrayList<>();
                boolean deny = ShareParsers.ftpUserlistDeny(conf);
                for (String user : list) {
                    // 名单里的一行：先按实际配置解释它是放行还是拒绝，再标出是否存在对应系统账号
                    String role = deny ? "拒绝名单" : "允许名单";
                    boolean hasAccount = logins.contains(user);
                    items.add(new ShareModels.Entry(user, "", null, "",
                        false, "", role + (hasAccount ? " · 有同名登录账号" : " · 无同名账号")));
                }
                boolean installed = !ShareParsers.section(raw, "@@FTP_BIN", "@@FTP_ACTIVE")
                    .trim().isEmpty();
                String mode = ShareParsers.ftpUserlistEnabled(conf)
                    ? (ShareParsers.ftpUserlistDeny(conf) ? "拒绝名单（userlist_deny=YES）" : "允许名单")
                    : "未启用名单（userlist_enable 未开）";
                yield new ShareModels.Entries(kind.code(), kind.label(), installed, serviceRunning(raw, "FTP"), mode,
                    "FTP 不在平台上新建账号：useradd 会多出一个可登录的系统用户，"
                        + "改虚拟用户库又需要 PAM 配合。这里只展示 vsftpd 的现有名单与账号，"
                        + "改名单请直接在主机上编辑 /etc/vsftpd.user_list。",
                    items);
            }
        };
    }

    private static String ftpUserlist(String raw) {
        return ShareParsers.section(raw, "@@FTP_USERS", "@@FTP_LOGIN");
    }

    // ==================== 新建 ====================

    /**
     * 新建一个共享项。
     *
     * <p>SMB 走「读现有 → 重建托管区块 → testparm 校验 → 失败回滚」四步；
     * WebDAV 直接写一个带标记的 unit 并 daemon-reload（不 start）；
     * FTP 明确拒绝（见类注释）。
     */
    public ShareModels.Entries createEntry(Long hostId, String operator, ShareKind kind,
                                           ShareModels.Form form) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        if (form == null) {
            throw new BizException(400, "请求内容为空");
        }
        return switch (kind) {
            case SMB -> createSmb(h, operator, form);
            case WEBDAV -> createWebdav(h, operator, form);
            case FTP -> throw new BizException(400,
                "FTP 不支持在平台上新建账号：新增系统账号或改虚拟用户库都可能让现有 FTP 用户登不上。"
                    + "请直接在主机上编辑 /etc/vsftpd.user_list 或新增系统账号。");
        };
    }

    private ShareModels.Entries createSmb(Host h, String operator, ShareModels.Form form) {
        String name = ManagedArgs.name(form.name(), "共享名");
        // 共享名不能与 Samba 的保留段重名，重名会让 testparm 与客户端都困惑
        if ("global".equalsIgnoreCase(name) || "homes".equalsIgnoreCase(name)
            || "printers".equalsIgnoreCase(name)) {
            throw new BizException(400, "共享名不能是 global / homes / printers（Samba 保留段名）");
        }
        String path = SharePathGuard.requireShareable(form.path(), "共享目录");
        boolean readonly = form.readonly() == null || form.readonly();
        String account = form.account() == null || form.account().isBlank()
            ? "" : ManagedArgs.name(form.account(), "账号名");

        ensureSmbInstalled(h, operator);
        SmbSnapshot snapshot = currentSmbShares(h, operator);
        List<ShareParsers.SmbShare> all = snapshot.shares();
        if (all.stream().anyMatch(s -> s.name().equals(name))) {
            throw new BizException(409, "已经有一个叫 " + name + " 的共享了，换个名字");
        }
        // 只把「平台自己建的」写回托管区块：主机原有共享原样留在标记区块之外
        List<ShareParsers.SmbShare> managed = managedOnly(all);
        managed.add(new ShareParsers.SmbShare(name, path, readonly, account, true));

        writeSmbBlock(h, operator, managed, snapshot.sha256(), "新建 SMB 共享");

        FileShare row = new FileShare();
        row.setHostId(h.getId());
        row.setKind(ShareKind.SMB.code());
        row.setName(name);
        row.setPath(path);
        row.setReadonly(readonly);
        row.setAccount(account.isEmpty() ? null : account);
        row.setCreatedBy(operator);
        repo.save(row);
        log.info("SMB 共享已新建 host={} by={} name={} path={}", h.getId(), operator, name, path);
        return entries(h.getId(), operator, ShareKind.SMB);
    }

    private ShareModels.Entries createWebdav(Host h, String operator, ShareModels.Form form) {
        String name = ManagedArgs.name(form.name(), "共享名");
        String path = SharePathGuard.requireShareable(form.path(), "共享目录");
        boolean readonly = form.readonly() == null || form.readonly();
        int port = ManagedArgs.port(form.port(), "端口");

        String bin = exec.read(h, operator, "读取 rclone 位置", ManagedSource.SHARE,
            "command -v rclone 2>/dev/null || true").trim();
        if (bin.isEmpty()) {
            throw new BizException(400, "未检测到 rclone，请先安装 rclone 再配置 WebDAV 共享");
        }
        if (!readonly) exec.assertManageable(h.getId(), operator);
        String unitName = webdavUnitName(name);
        String unitPath = WEBDAV_UNIT_DIR + "/" + unitName;
        String content = ShareParsers.buildWebdavUnit(name, path, port, readonly, bin);

        // 内容经 base64 传输而不是 heredoc：heredoc 的终止符必须是独立一行，
        // 而这里所有命令都在同一行内执行，拼完终止符会和下一条语句挤在同一行，
        // heredoc 永远不结束 —— 用 heredoc 写文件是个陷阱。
        String b64 = Base64.getEncoder().encodeToString(
            content.getBytes(StandardCharsets.UTF_8));
        String cmd = String.join("\n",
            "set -e",
            "exec 9<" + WEBDAV_UNIT_DIR + "; flock -w 5 9; test ! -L " + unitPath,
            "if [ -f " + unitPath + " ]; then echo '@@EXISTS'; exit 0; fi",
            "printf '%s' " + ManagedArgs.quote(b64) + " | base64 -d > " + unitPath,
            "systemctl daemon-reload",
            "systemctl enable " + unitName + " >/dev/null 2>&1 || true",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "新建 WebDAV 共享", ManagedSource.SHARE, cmd);
        if (out.contains("@@EXISTS")) {
            throw new BizException(409, "已经有一个叫 " + name + " 的 WebDAV 共享了");
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "写入 WebDAV 单元后未确认完成，请手动检查 " + unitPath);
        }

        FileShare row = new FileShare();
        row.setHostId(h.getId());
        row.setKind(ShareKind.WEBDAV.code());
        row.setName(name);
        row.setPath(path);
        row.setReadonly(readonly);
        row.setAccount(null);
        row.setCreatedBy(operator);
        repo.save(row);
        log.info("WebDAV 共享已新建 host={} by={} name={} port={}", h.getId(), operator, name, port);
        return entries(h.getId(), operator, ShareKind.WEBDAV);
    }

    // ==================== 删除 ====================

    /**
     * 删掉一个平台建的共享项。
     *
     * <p>会不会真的改目标机，以「目标机上是否存在带标记的托管项」为准：
     * 主机原有的共享即使名字对上了也拒绝删（403），并提示去主机上改。
     */
    public ShareModels.Entries deleteEntry(Long hostId, String operator, ShareKind kind,
                                           String name) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        String safeName = ManagedArgs.name(name, "共享名");
        return switch (kind) {
            case SMB -> deleteSmb(h, operator, safeName);
            case WEBDAV -> deleteWebdav(h, operator, safeName);
            case FTP -> throw new BizException(400,
                "FTP 名单不归平台管，不能在平台上删除。请直接在主机上编辑 /etc/vsftpd.user_list。");
        };
    }

    private ShareModels.Entries deleteSmb(Host h, String operator, String name) {
        ensureSmbInstalled(h, operator);
        SmbSnapshot snapshot = currentSmbShares(h, operator);
        List<ShareParsers.SmbShare> shares = snapshot.shares();
        // 同名共享可能同时存在于主机原有段落与托管区块（用户自己建过一个同名的）。
        // 只找「平台建的那个」；主机原有那个即使名字对上也不动。
        ShareParsers.SmbShare target = shares.stream()
            .filter(s -> s.managed() && s.name().equals(name))
            .findFirst()
            .orElse(null);
        if (target == null) {
            boolean foreignExists = shares.stream()
                .anyMatch(s -> !s.managed() && s.name().equals(name));
            // 主机上已经没有这个共享时，把平台侧的登记一并清掉，避免留下删不掉的死记录
            repo.findByHostIdAndKindAndName(h.getId(), ShareKind.SMB.code(), name)
                .ifPresent(repo::delete);
            if (foreignExists) {
                throw new BizException(403,
                    "「" + name + "」是主机原有的共享，平台只删自己建的（带 aiops-managed 标记的段落）");
            }
            throw new BizException(404, "这个共享不在了，可能刚被改过，请刷新后再试");
        }
        shares.remove(target);
        writeSmbBlock(h, operator, managedOnly(shares), snapshot.sha256(), "删除 SMB 共享");
        repo.findByHostIdAndKindAndName(h.getId(), ShareKind.SMB.code(), name)
            .ifPresent(repo::delete);
        log.info("SMB 共享已删除 host={} by={} name={}", h.getId(), operator, name);
        return entries(h.getId(), operator, ShareKind.SMB);
    }

    private ShareModels.Entries deleteWebdav(Host h, String operator, String name) {
        String unitName = webdavUnitName(name);
        String unitPath = WEBDAV_UNIT_DIR + "/" + unitName;
        // 先停再删：删掉单元文件但进程还在跑，端口会一直被占着，用户会以为没删掉
        String cmd = String.join("\n",
            "set -e; exec 9<" + WEBDAV_UNIT_DIR + "; flock -w 5 9; test ! -L " + unitPath,
            "if [ ! -f " + unitPath + " ]; then echo '@@NONE'; exit 0; fi",
            "systemctl stop " + unitName + " >/dev/null 2>&1 || true",
            "systemctl disable " + unitName + " >/dev/null 2>&1 || true",
            "rm -f " + unitPath,
            "systemctl daemon-reload",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "删除 WebDAV 共享", ManagedSource.SHARE, cmd);
        if (out.contains("@@NONE")) {
            throw new BizException(404, "这个共享不在了，可能刚被改过，请刷新后再试");
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "删除 WebDAV 单元后未确认完成，请手动检查 " + unitPath);
        }
        repo.findByHostIdAndKindAndName(h.getId(), ShareKind.WEBDAV.code(), name)
            .ifPresent(repo::delete);
        log.info("WebDAV 共享已删除 host={} by={} name={}", h.getId(), operator, name);
        return entries(h.getId(), operator, ShareKind.WEBDAV);
    }

    // ==================== 服务启停 ====================

    /**
     * 启停服务。action 只允许 start / stop / restart。
     *
     * <p>WebDAV 没有「一个服务」的概念（每个共享一个单元），所以这一路对 WebDAV
     * 明确报 400，避免用户以为点了按钮就管住了全部共享。
     */
    public ShareModels.Entries service(Long hostId, String operator, ShareKind kind,
                                       String action) {
        Host h = exec.require(hostId, operator);
        String act = ManagedArgs.oneOf(action, "动作", "start", "stop", "restart");
        if (kind == ShareKind.WEBDAV) {
            throw new BizException(400,
                "WebDAV 每个共享是独立单元，没有统一的服务开关。请在共享列表里单独启停。");
        }
        String unit = switch (kind) {
            case SMB -> "smbd";
            case FTP -> "vsftpd";
            default -> throw new BizException(400, "这类共享没有统一的服务");
        };
        String installLabel = kind == ShareKind.SMB ? "SMB" : "FTP";
        // smbd 在 RHEL 上叫 smb；探测时已经两个都试过，这里保持一致
        String units = kind == ShareKind.SMB ? "smbd smb" : "vsftpd";
        // 换行拼接：命令里有 for 循环，用 "; " 会拼出 "do;" —— shell 语法错误
        String cmd = String.join("\n",
            "set -e",
            "ok=0",
            "for u in " + units + "; do",
            "  if systemctl " + act + " \"$u\" 2>/dev/null; then ok=1; break; fi",
            "done",
            "[ \"$ok\" = 1 ] || { echo '@@FAIL'; exit 1; }",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator,
            "启停 " + installLabel + " 服务（" + act + "）", ManagedSource.SHARE, cmd);
        if (!out.contains("@@OK")) {
            throw new BizException(500, installLabel + " 服务" + act + " 失败，请检查主机日志");
        }
        log.info("{} 服务已执行 {} host={} by={}", installLabel, act, h.getId(), operator);
        return entries(h.getId(), operator, kind);
    }

    /** WebDAV 单个单元的启停。 */
    public ShareModels.Entries serviceWebdav(Long hostId, String operator, String name,
                                             String action) {
        Host h = exec.require(hostId, operator);
        String safeName = ManagedArgs.name(name, "共享名");
        String act = ManagedArgs.oneOf(action, "动作", "start", "stop", "restart");
        String unitName = webdavUnitName(safeName);
        String unitPath = WEBDAV_UNIT_DIR + "/" + unitName;
        String cmd = String.join("; ",
            "set -e; exec 9<" + WEBDAV_UNIT_DIR + "; flock -w 5 9; test ! -L " + unitPath,
            "if [ ! -f " + unitPath + " ]; then echo '@@NONE'; exit 0; fi",
            "systemctl " + act + " " + unitName + " || { echo '@@FAIL'; exit 1; }",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "WebDAV 共享 " + act,
            ManagedSource.SHARE, cmd);
        if (out.contains("@@NONE")) {
            throw new BizException(404, "这个 WebDAV 共享不在了，请刷新后再试");
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "WebDAV 单元 " + act + " 失败，请检查主机日志");
        }
        return entries(h.getId(), operator, ShareKind.WEBDAV);
    }

    // ==================== SMB 托管区块 ====================

    private record SmbSnapshot(List<ShareParsers.SmbShare> shares, String sha256) { }

    /** 读出当前 smb.conf 的全部共享和版本。 */
    private SmbSnapshot currentSmbShares(Host h, String operator) {
        String conf = exec.read(h, operator, "读取 smb.conf", ManagedSource.SHARE,
            "cat /etc/samba/smb.conf 2>/dev/null || true");
        try {
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(conf.getBytes(StandardCharsets.UTF_8)));
            return new SmbSnapshot(new ArrayList<>(ShareParsers.parseSmb(conf)), hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 当前托管区块里的共享（platform 建的那些）。重建区块时只写这些。 */
    static List<ShareParsers.SmbShare> managedOnly(List<ShareParsers.SmbShare> all) {
        List<ShareParsers.SmbShare> out = new ArrayList<>();
        for (ShareParsers.SmbShare s : all) {
            if (s.managed()) {
                out.add(s);
            }
        }
        return out;
    }

    private void ensureSmbInstalled(Host h, String operator) {
        // 没有 smbd 时写 smb.conf 不会报错，但也没任何效果，不如直接说清楚
        String bin = exec.read(h, operator, "检查 smbd", ManagedSource.SHARE,
            "command -v smbd 2>/dev/null || true").trim();
        if (bin.isEmpty()) {
            throw new BizException(400, "未检测到 Samba 服务程序 smbd，请先安装 Samba");
        }
    }

    /**
     * 重写托管区块并校验。
     *
     * <p>阻塞顺序不能换：先备份 → 整块重建 → {@code testparm -s} → 失败用备份覆盖回去。
     * 主机上原有的共享段落由 awk 原样保留，只有标记区块被替换。
     *
     * <p>新区块经 base64 写入而不是 heredoc：heredoc 的终止符必须是独立一行，
     * 命令拼装后它无法单独成行（实测 bash 只给警告，文件内容被截断）。
     *
     * <p>用换行拼接命令：内部有 {@code if … then … else … fi}，
     * 用 {@code "; "} 拼会得到 {@code then; …}，shell 直接语法错误。
     */
    private void writeSmbBlock(Host h, String operator, List<ShareParsers.SmbShare> managed,
                               String expectedHash, String actionLabel) {
        String block = ShareParsers.buildSmbBlock(managed);
        String b64 = Base64.getEncoder().encodeToString(
            block.getBytes(StandardCharsets.UTF_8));
        // 定界符必须成对出现：只删不补或只补不删都会把主机原有配置一并吞掉
        String cmd = String.join("\n",
            "set -e",
            "conf=/etc/samba/smb.conf",
            "if [ ! -f \"$conf\" ]; then echo '没有 /etc/samba/smb.conf，先安装并初始化 Samba'; exit 1; fi",
            "if ! command -v flock >/dev/null 2>&1 || ! command -v sha256sum >/dev/null 2>&1; then echo '@@LOCK_MISSING' >&2; exit 1; fi",
            "exec 9>>\"$conf.aiops-lock\"",
            "if ! flock -w 10 9; then echo '@@LOCK_BUSY' >&2; exit 1; fi",
            "expected='" + expectedHash + "'",
            "actual=$(sha256sum \"$conf\")",
            "actual=${actual%% *}",
            "if [ \"$actual\" != \"$expected\" ]; then echo '@@CONFLICT' >&2; exit 1; fi",
            "if ! awk 'BEGIN{s=0;n=0;bad=0} "
                + "{t=$0;sub(/^[[:space:]]+/,\"\",t);sub(/[[:space:]]+$/,\"\",t);"
                + "if(t==\"" + SMB_BEGIN + "\"){if(t!=$0||s||n)bad=1;s=1;n++}"
                + "else if(t==\"" + SMB_END + "\"){if(t!=$0||!s)bad=1;s=0}} "
                + "END{if(bad||s)exit 1}' \"$conf\"; then echo '@@UNBALANCED' >&2; exit 1; fi",
            "cp -a \"$conf\" \"$conf.aiops-bak\"",
            "awk 'BEGIN{s=0} /^" + SMB_BEGIN + "$/{s=1;next} /^" + SMB_END + "$/{s=0;next}"
                + " s==0{print}' \"$conf\" > \"$conf.aiops-new\"",
            "printf '%s' " + ManagedArgs.quote(b64) + " | base64 -d >> \"$conf.aiops-new\"",
            "cat \"$conf.aiops-new\" > \"$conf\"",
            "rm -f \"$conf.aiops-new\"",
            "if testparm -s \"$conf\" >/dev/null 2>&1; then",
            "  rm -f \"$conf.aiops-bak\"",
            "  echo '@@OK'",
            "else",
            "  testparm -s \"$conf\" 2>&1 | tail -20 || true",
            "  if mv -f \"$conf.aiops-bak\" \"$conf\"; then echo '@@TEST_FAIL' >&2; else echo '@@ROLLBACK_FAILED' >&2; fi",
            "  exit 1",
            "fi");
        String out;
        try {
            out = exec.write(h.getId(), operator, actionLabel, ManagedSource.SHARE, cmd);
        } catch (BizException e) {
            String detail = e.getMessage() == null ? "" : e.getMessage();
            if (detail.contains("@@CONFLICT")) {
                throw new BizException(409, "共享配置已被其他操作修改，请刷新后重试");
            }
            if (detail.contains("@@LOCK_BUSY")) {
                throw new BizException(409, "共享配置正在修改，请稍后重试");
            }
            if (detail.contains("@@LOCK_MISSING")) {
                throw new BizException(503, "目标主机缺少 flock 或 sha256sum，无法安全修改共享配置");
            }
            if (detail.contains("@@UNBALANCED")) {
                throw new BizException(500, "smb.conf 的 aiops-managed 标记不成对、重复、顺序错误或含多余空格，请手动检查后重试");
            }
            if (detail.contains("@@ROLLBACK_FAILED")) {
                throw new BizException(500, "smb.conf 校验未通过且自动回滚失败，请立即检查目标主机配置");
            }
            if (detail.contains("@@TEST_FAIL")) {
                throw new BizException(500, "smb.conf 校验未通过，已自动回滚");
            }
            throw e;
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "写入 smb.conf 后未确认生效，请手动检查 /etc/samba/smb.conf");
        }
    }

    private static String webdavUnitName(String name) {
        return "aiops-managed-webdav-" + name.toLowerCase(Locale.ROOT) + ".service";
    }
}
