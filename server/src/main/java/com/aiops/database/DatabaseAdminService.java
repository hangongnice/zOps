package com.aiops.database;

import com.aiops.managed.ManagedExecutor;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 数据库的运维侧操作：账号与服务启停。
 *
 * <p>和 {@link DatabaseQueryService} 分开：那边是只读查询、套了会话级只读；
 * 这边的 GRANT 和服务启停需要写入权限。
 * 所有语句模板固定，用户输入只进：库名 / 账号名 / 主机名 / 密码，
 * 每个都过白名单，进不了 SQL 的其他位置。
 */
@Service
public class DatabaseAdminService {
    private static final Logger log = LoggerFactory.getLogger(DatabaseAdminService.class);

    private static final int SSH_TIMEOUT_SECONDS = 120;
    private static final int CONNECT_TIMEOUT_SECONDS = 8;

    /** 允许授予的权限；写成白名单，避免拼接任意 SQL。 */
    private static final Set<String> PRIVILEGES = Set.of(
        "ALL PRIVILEGES", "SELECT", "INSERT", "UPDATE", "DELETE",
        "CREATE", "DROP", "ALTER", "INDEX", "EXECUTE");

    /** 超级/内置数据库账号：团队共享主机仅允许团队管理员操作。 */
    private static final Set<String> PRIVILEGED_DB_USERS = Set.of(
        "root", "postgres", "admin", "mysql.sys", "mysql.session", "mysql.infoschema", "mariadb.sys");

    private final DbInstanceService instances;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final AuditQueryService audit;
    private final SshReadGate gate;
    private final DbCatalogRepo catalogRepo;

    private final ManagedExecutor managed;

    public DatabaseAdminService(DbInstanceService instances, HostService hostService,
                                SshExecutor ssh, AuditQueryService audit, SshReadGate gate,
                                DbCatalogRepo catalogRepo,
                                ManagedExecutor managed) {
        this.instances = instances;
        this.hostService = hostService;
        this.ssh = ssh;
        this.audit = audit;
        this.gate = gate;
        this.catalogRepo = catalogRepo;
        this.managed = managed;
    }

    public record DbUser(String user, String host) {
    }

    public record ServiceState(String mode, String name, String status) {
    }

    /** 修改库描述；只动平台自己的元数据，不碰目标库。 */
    public String updateDescription(Long instanceId, String operator, String name,
                                    String description) {
        prepareWrite(instanceId, operator);
        String db = ident(name, "库名");
        String text = description == null ? "" : description.trim();
        if (text.length() > 255) {
            throw new BizException(400, "描述最多 255 字");
        }
        DbCatalog meta = null;
        try {
            for (DbCatalog row : catalogRepo.findByInstanceId(instanceId)) {
                if (db.equals(row.getDbName())) {
                    meta = row;
                    break;
                }
            }
        } catch (RuntimeException ignored) {
            // 落到下面新建
        }
        if (meta == null) {
            meta = new DbCatalog();
            meta.setInstanceId(instanceId);
            meta.setDbName(db);
            meta.setCreatedAt(java.time.Instant.now());
        }
        meta.setDescription(text);
        catalogRepo.save(meta);
        return text;
    }

    // ---------------- 账号 ----------------

    /** 库的一行：表数量 + 已授权用户，对应数据库列表里的核心信息列。 */
    public record DbInfo(String name, long tables, List<String> users,
                         String description, String createdAt) {
    }

    /** 页面顶部要的概况：版本 + 全部库。 */
    public record Overview(String version, List<DbInfo> databases) {
    }

    /**
     * 数据库列表所需概况数据：版本、每个库的表数量、每个库已授权的账号。
     * 三条查询一次拼出来，失败就退化（宁可少一列，也不要整页报错）。
     */
    public Overview overview(Long instanceId, String operator) {
        Ctx c = prepare(instanceId, operator);
        String version;
        try {
            version = runSql(c, "SELECT VERSION()", "数据库概况").trim();
        } catch (RuntimeException e) {
            version = "";
        }

        List<String> names = new ArrayList<>();
        for (String line : runSql(c, "SHOW DATABASES", "数据库概况").split("\n")) {
            String n = line.trim();
            if (!n.isEmpty() && !"Database".equalsIgnoreCase(n) && !n.contains("\t")) {
                names.add(n);
            }
        }

        java.util.Map<String, Long> tables = new java.util.HashMap<>();
        try {
            String out = runSql(c,
                "SELECT table_schema, COUNT(*) FROM information_schema.tables GROUP BY table_schema",
                "数据库概况");
            for (String line : out.split("\n")) {
                String[] p2 = line.split("\t");
                if (p2.length >= 2) {
                    try {
                        tables.put(p2[0], Long.parseLong(p2[1].trim()));
                    } catch (NumberFormatException ignored) {
                        // 跳过解析不了的行
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 没权限看 information_schema 就只显示库名
        }

        java.util.Map<String, List<String>> grants = new java.util.HashMap<>();
        try {
            String out = runSql(c, "SELECT Db, User, Host FROM mysql.db", "数据库概况");
            for (String line : out.split("\n")) {
                String[] p2 = line.split("\t");
                if (p2.length >= 3) {
                    grants.computeIfAbsent(p2[0], k -> new ArrayList<>())
                        .add(p2[1] + "@" + p2[2]);
                    grants.computeIfAbsent(p2[0].replace("\\_", "_"), k -> new ArrayList<>())
                        .add(p2[1] + "@" + p2[2]);
                }
            }
        } catch (RuntimeException ignored) {
            // 只有 root 能读 mysql.db；读不到就空着
        }

        java.util.Map<String, DbCatalog> catalog = new java.util.HashMap<>();
        try {
            for (DbCatalog row : catalogRepo.findByInstanceId(instanceId)) {
                catalog.put(row.getDbName(), row);
            }
        } catch (RuntimeException ignored) {
            // 元数据表读不到不影响列表本身
        }

        // 数据库列表只展示用户库，系统内置库过滤不展示
        java.util.Set<String> systemDbs = java.util.Set.of(
            "mysql", "information_schema", "performance_schema", "sys");
        List<DbInfo> dbs = new ArrayList<>();
        for (String n : names) {
            if (systemDbs.contains(n.toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            DbCatalog meta = catalog.get(n);
            if (meta == null) {
                // 第一次看到这个库：记一条，时间列从这里开始有值
                meta = new DbCatalog();
                meta.setInstanceId(instanceId);
                meta.setDbName(n);
                meta.setCreatedAt(java.time.Instant.now());
                try {
                    meta = catalogRepo.save(meta);
                } catch (RuntimeException ignored) {
                    // 写失败就只少了描述/时间，不影响列表
                }
            }
            dbs.add(new DbInfo(n, tables.getOrDefault(n, -1L),
                grants.getOrDefault(n, List.of()),
                meta.getDescription(),
                meta.getCreatedAt() == null ? null : meta.getCreatedAt().toString()));
        }
        return new Overview(version, dbs);
    }

    public List<DbUser> users(Long instanceId, String operator) {
        Ctx c = prepare(instanceId, operator);
        String out = runSql(c, "SELECT user, host FROM mysql.user ORDER BY user, host", "数据库账号列表");
        List<DbUser> list = new ArrayList<>();
        for (String line : out.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length >= 2) {
                list.add(new DbUser(parts[0], parts[1]));
            }
        }
        return list;
    }

    /** 建账号并按需授权；两步一起做，失败时把已建的用户删掉。 */
    public List<DbUser> createUser(Long instanceId, String operator, String user, String host,
                                   String password, String database, String privilege) {
        Ctx c = prepareWrite(instanceId, operator);
        String u = ident(user, "账号");
        if (PRIVILEGED_DB_USERS.contains(u.toLowerCase(Locale.ROOT))) {
            hostService.assertCanManageHost(c.host(), operator);
        }
        String h = hostPattern(host);
        if (password == null || password.length() < 4 || password.length() > 128) {
            throw new BizException(400, "密码长度要在 4~128 位之间");
        }
        String priv = privilege == null || privilege.isBlank()
            ? "SELECT" : privilege.trim().toUpperCase(Locale.ROOT);
        if (!PRIVILEGES.contains(priv)) {
            throw new BizException(400, "不支持的权限类型");
        }
        String db = ident(database, "库名");
        runSql(c, "CREATE USER " + quote(u) + "@" + quote(h) + " IDENTIFIED BY " + literal(password),
            "数据库管理（建账号）");
        try {
            runSql(c, "GRANT " + priv + " ON `" + db + "`.* TO " + quote(u) + "@" + quote(h),
                "数据库管理（授权）");
        } catch (RuntimeException e) {
            try {
                runSql(c, "DROP USER " + quote(u) + "@" + quote(h), "数据库管理（回滚建账号）");
            } catch (RuntimeException ignored) {
                // 回滚失败也要把原始错误抛出去
            }
            throw e;
        }
        return users(instanceId, operator);
    }

    public List<DbUser> dropUser(Long instanceId, String operator, String user, String host) {
        Ctx c = prepareWrite(instanceId, operator);
        String u = ident(user, "账号");
        if (PRIVILEGED_DB_USERS.contains(u.toLowerCase(Locale.ROOT))) {
            hostService.assertCanManageHost(c.host(), operator);
        }
        String h = hostPattern(host);
        runSql(c, "DROP USER " + quote(u) + "@" + quote(h), "数据库管理（删账号）");
        return users(instanceId, operator);
    }

    // ---------------- 服务启停 ----------------

    public ServiceState service(Long instanceId, String operator) {
        Ctx c = prepare(instanceId, operator);
        int port = c.instance().getPort();
        String out = run(c, "docker ps -a --format '{{.Names}}|{{.Ports}}|{{.Status}}' 2>/dev/null"
            + " | grep -m1 ':" + port + "->' || true", "数据库服务状态");
        String line = out.trim();
        if (!line.isEmpty()) {
            String[] p = line.split("\\|");
            if (p.length >= 3) {
                return new ServiceState("docker", p[0], p[2]);
            }
        }
        String active = run(c, "systemctl is-active mysql 2>/dev/null || true", "数据库服务状态").trim();
        if (!active.isEmpty()) {
            return new ServiceState("systemd", "mysql", active);
        }
        return new ServiceState("none", "", "unknown");
    }

    public ServiceState control(Long instanceId, String operator, String action) {
        Ctx c = prepareWrite(instanceId, operator);
        String act = switch (action == null ? "" : action.trim().toLowerCase(Locale.ROOT)) {
            case "start", "stop", "restart" -> action.trim().toLowerCase(Locale.ROOT);
            default -> throw new BizException(400, "只支持 start / stop / restart");
        };
        ServiceState st = service(instanceId, operator);
        if ("docker".equals(st.mode())) {
            if (!st.name().matches("[A-Za-z0-9_.-]{1,80}")) {
                throw new BizException(500, "容器名异常，已中止");
            }
            run(c, "docker " + act + " " + st.name(), "数据库管理（" + act + " 容器）");
        } else if ("systemd".equals(st.mode())) {
            run(c, "systemctl " + act + " mysql", "数据库管理（" + act + " 服务）");
        } else {
            throw new BizException(400, "没找到这个端口对应的容器或 mysql 服务，无法启停");
        }
        // 启停期间连接会断，这里如实返回最新状态，不假装成功
        return service(instanceId, operator);
    }

    // ---------------- 内部 ----------------

    private record Ctx(DbInstance instance, Host host, String sshPassword, String dbPassword,
                       String operator) {
    }

    /**
     * 写操作专用：在 {@link #prepare} 之上再过一道部署授权。
     *
     * <p>只读查询（概览、账号列表、服务状态）走 {@code prepare}，
     * 有主机使用权就能看；建库、建账号、启停服务是写操作，
     * 需要该主机的写入权限 —— 和终端、Agent 工具同一个口径。
     */
    private Ctx prepareWrite(Long instanceId, String operator) {
        return prepare(instanceId, operator, true);
    }

    private Ctx prepare(Long instanceId, String operator) {
        return prepare(instanceId, operator, false);
    }

    private Ctx prepare(Long instanceId, String operator, boolean write) {
        DbInstance d = instances.require(instanceId, operator);
        if (!DbInstance.ENGINE_MYSQL.equals(d.getEngine())) {
            throw new BizException(400, "这些功能目前只支持 MySQL 实例");
        }
        Host h = hostService.require(d.getHostId());
        if (write) managed.assertHostWritable(h, operator);
        else hostService.assertCanUse(h, operator);
        String dbPassword = instances.decryptPassword(d);
        if (dbPassword == null) {
            throw new BizException(400, DbInstanceService.CREDENTIAL_BROKEN_HINT);
        }
        String sshPassword = hostService.decryptPassword(h);
        if (sshPassword == null) {
            throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        }
        return new Ctx(d, h, sshPassword, dbPassword, operator);
    }

    private String runSql(Ctx c, String sql, String kind) {
        DbInstance d = c.instance();
        String command = DatabaseClient.MYSQL + "-h 127.0.0.1 -P " + d.getPort()
            + " -u " + DatabaseSqlGuard.shellQuote(d.getDbUser())
            + " --binary-mode --batch -N --default-character-set=utf8mb4"
            + " --connect-timeout=" + CONNECT_TIMEOUT_SECONDS + " 2>&1";
        // mariadb/mysql 客户端会把 "WARNING: ..." 打到 stdout，混进数据里就成了库名/版本
        return stripNoise(run(c, command, kind, DatabaseClient.input(d, c.dbPassword(), sql)));
    }

    /** 去掉客户端的告警行，只留真正的数据行。 */
    private static String stripNoise(String out) {
        if (out == null || out.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("WARNING:") || t.startsWith("mysql: [Warning]")
                || t.startsWith("mysqldump: [Warning]")) {
                continue;
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private String run(Ctx c, String command, String kind) {
        return run(c, command, kind, null);
    }

    private String run(Ctx c, String command, String kind, byte[] input) {
        try (SshReadGate.Permit ignored = gate.acquire(c.instance().getHostId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r;
            try {
                r = input == null ? ssh.exec(c.host(), c.sshPassword(), command, SSH_TIMEOUT_SECONDS)
                    : ssh.execWithInput(c.host(), c.sshPassword(), command, SSH_TIMEOUT_SECONDS, input);
            } catch (RuntimeException e) {
                long ms = (System.nanoTime() - started) / 1_000_000;
                record(c, kind, false, "SSH 执行异常", null, ms);
                throw new BizException(502, "连接数据库所在主机失败");
            }
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            if (r == null || !r.isSuccess()) {
                String detail = r == null ? "连接失败" : trim(r.stdout() + " " + r.errorMessage());
                record(c, kind, false, "命令执行失败", r == null ? null : r.exitCode(), ms);
                throw new BizException(502, detail.isBlank() ? "命令执行失败" : detail);
            }
            record(c, kind, true, null, r.exitCode(), ms);
            return r.stdout() == null ? "" : r.stdout();
        }
    }

    private void record(Ctx c, String kind, boolean ok, String reason, Integer exitCode, long ms) {
        try {
            audit.recordForHost(c.host(), c.operator(), kind, CommandAudit.SOURCE_DATABASE,
                ok, reason, exitCode, null, null, ms);
        } catch (RuntimeException e) {
            log.warn("数据库管理审计写入失败（主机 {}）", c.host().getId());
        }
    }

    private static String trim(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    private static String ident(String raw, String label) {
        String v = raw == null ? "" : raw.trim();
        if (!DatabaseSqlGuard.validIdentifier(v)) {
            throw new BizException(400, label + "不合法：只能是字母、数字、下划线或 $");
        }
        return v;
    }

    /** 账号的 host 部分允许 % 与 . - 组成的模式。 */
    private static String hostPattern(String raw) {
        String v = raw == null || raw.isBlank() ? "%" : raw.trim();
        if (!v.matches("[A-Za-z0-9_.%-]{1,64}")) {
            throw new BizException(400, "主机名不合法");
        }
        return v;
    }

    private static String quote(String v) {
        return "`" + v + "`";
    }

    /** SQL 字符串字面量：反斜杠与单引号都转义。 */
    private static String literal(String v) {
        return "'" + v.replace("\\", "\\\\").replace("'", "''") + "'";
    }
}
