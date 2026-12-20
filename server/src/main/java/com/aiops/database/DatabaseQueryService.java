package com.aiops.database;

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
import java.util.concurrent.ConcurrentHashMap;

/**
 * 只读 SQL 的执行：经 SSH 调用目标机上的 mysql / psql 客户端。
 *
 * <p>安全与可靠性边界：
 * <ul>
 *   <li>{@link DatabaseSqlGuard} 做 fail-closed 词法准入；</li>
 *   <li>mysql 固定 {@code --binary-mode}，psql 固定 {@code -X} 与 {@code ON_ERROR_STOP}；</li>
 *   <li>客户端退出状态、超时、SSH 错误在解析前传播，不再靠 stdout 关键词猜成功；</li>
 *   <li>SELECT 在数据库端包一层 LIMIT 501，展示层最多 500 行；</li>
 *   <li>服务端语句超时按 MySQL / MariaDB / PostgreSQL 分别设置，客户端超时兜底。</li>
 * </ul>
 */
@Service
public class DatabaseQueryService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseQueryService.class);
    private static final int SSH_TIMEOUT_SECONDS = 30;
    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int STATEMENT_TIMEOUT_MS = 15_000;
    static final int MAX_ROWS = 500;
    /** 失败详情返回给前端的上限；审计只记固定类别与退出码。 */
    private static final int MAX_ERROR_DETAIL = 200;
    /** 厂商探测结果缓存 10 分钟，避免每次查询多开一条 SSH。 */
    private static final long VENDOR_CACHE_MS = 10 * 60 * 1000L;
    /** 探测失败后的短缓存：避免每个查询都重复探测，同时让厂商恢复后尽快重新识别。 */
    private static final long VENDOR_UNKNOWN_CACHE_MS = 60_000L;

    /** 查询结果。成功时 {@code raw} 为空，避免把完整结果重复返回给前端。 */
    public record QueryResult(String engine, List<String> columns, List<List<String>> rows,
                              int rowCount, boolean truncated, String raw) {
    }

    private record RunOutcome(String stdout, long durationMs) {
    }

    private record Vendor(String kind, String version, long expiresAt) {
    }

    private final DbInstanceService instances;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final AuditQueryService audit;
    private final SshReadGate gate;
    private final ConcurrentHashMap<String, Vendor> vendors = new ConcurrentHashMap<>();

    public DatabaseQueryService(DbInstanceService instances, HostService hostService,
                                SshExecutor ssh, AuditQueryService audit, SshReadGate gate) {
        this.instances = instances;
        this.hostService = hostService;
        this.ssh = ssh;
        this.audit = audit;
        this.gate = gate;
    }

    public QueryResult query(Long instanceId, String database, String sql, String operator) {
        String reason = DatabaseSqlGuard.rejectReason(sql);
        if (reason != null) {
            throw new BizException(400, reason);
        }
        if (database != null && !database.isBlank() && !DatabaseSqlGuard.validSelectedDatabase(database)) {
            throw new BizException(400, "库名不合法");
        }
        Ctx c = prepare(instanceId, operator);
        String kind = DatabaseSqlGuard.statementKind(sql);
        try (SshReadGate.Permit ignored = gate.acquire(c.instance().getHostId())) {
            RunOutcome out = run(c, database, sql, true, "数据库查询（" + kind + "）");
            QueryResult result = c.instance().getEngine().equals(DbInstance.ENGINE_POSTGRES)
                ? parsePlain(c.instance().getEngine(), out.stdout())
                : parseTabular(c.instance().getEngine(), out.stdout());
            return result;
        }
    }

    /** 列出所有库。 */
    public List<String> databases(Long instanceId, String operator) {
        Ctx c = prepare(instanceId, operator);
        String sql = c.instance().getEngine().equals(DbInstance.ENGINE_POSTGRES)
            ? "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY 1"
            : "SHOW DATABASES";
        return firstColumn(query(instanceId, null, sql, operator));
    }

    /** 列出某个库里的表。 */
    public List<String> tables(Long instanceId, String database, String operator) {
        if (!DatabaseSqlGuard.validSelectedDatabase(database)) {
            throw new BizException(400, "库名不合法");
        }
        Ctx c = prepare(instanceId, operator);
        String sql = c.instance().getEngine().equals(DbInstance.ENGINE_POSTGRES)
            ? "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"
            : "SHOW TABLES";
        return firstColumn(query(instanceId, database, sql, operator));
    }

    /** 用 SELECT 1 探一次连通性。只有确实拿到一行 1 才算成功。 */
    public long test(Long instanceId, String operator) {
        Ctx c = prepare(instanceId, operator);
        try (SshReadGate.Permit ignored = gate.acquire(c.instance().getHostId())) {
            if (DbInstance.ENGINE_REDIS.equals(c.instance().getEngine())) {
                RunOutcome out = runCommand(c, redisPingCommand(c.instance(), c.dbPassword()),
                    "Redis 连通性测试");
                if (!"PONG".equals(out.stdout().strip())) {
                    throw new BizException(502, "Redis 连接测试没有返回预期的 PONG");
                }
                return Math.max(1, out.durationMs());
            }
            RunOutcome out = run(c, null, "SELECT 1", false, "数据库连通性测试");
            QueryResult r = c.instance().getEngine().equals(DbInstance.ENGINE_POSTGRES)
                ? parsePlain(c.instance().getEngine(), out.stdout())
                : parseTabular(c.instance().getEngine(), out.stdout());
            boolean one = r.rowCount() > 0 && !r.rows().isEmpty() && !r.rows().get(0).isEmpty()
                && "1".equals(r.rows().get(0).get(0).strip());
            if (!one) {
                throw new BizException(502, "连接测试没有返回预期的 SELECT 1 结果，"
                    + "请检查目标机客户端与数据库账号权限");
            }
            return Math.max(1, out.durationMs());
        }
    }

    /**
     * 库列表 + 每个库的表数量。数据库列表需要显示「表数量」，
     * 逐个库查一次太慢，这里用一条 information_schema 的聚合查询。
     */
    public record DbSummary(String name, long tables) {
    }

    /** 系统库不允许从平台删。 */
    private static final java.util.Set<String> PROTECTED_DATABASES = java.util.Set.of(
        "mysql", "information_schema", "performance_schema", "sys");

    public List<DbSummary> summaries(Long instanceId, String operator) {
        List<String> names = databases(instanceId, operator);
        java.util.Map<String, Long> counts = new java.util.HashMap<>();
        if (!names.isEmpty()) {
            try {
                String sql = "SELECT table_schema, COUNT(*) FROM information_schema.tables "
                    + "GROUP BY table_schema";
                for (List<String> row : query(instanceId, null, sql, operator).rows()) {
                    if (row.size() >= 2) {
                        try {
                            counts.put(row.get(0), Long.parseLong(row.get(1).trim()));
                        } catch (NumberFormatException ignored) {
                            // 计数解析不了就当作未知，不因此让整张表失败
                        }
                    }
                }
            } catch (RuntimeException e) {
                // 账号没有 information_schema 权限时仍然返回库名，只是没有表数量
            }
        }
        List<DbSummary> out = new java.util.ArrayList<>(names.size());
        for (String n : names) {
            out.add(new DbSummary(n, counts.getOrDefault(n, -1L)));
        }
        return out;
    }

    /**
     * 建库。这是平台第一处会真正改数据库结构的地方，所以：
     * 库名走白名单正则、字符集限定几种、只支持 MySQL，命令由服务端拼装。
     */
    public void createDatabase(Long instanceId, String operator, String name, String charset) {
        Ctx c = prepare(instanceId, operator);
        requireMysql(c);
        String db = safeName(name);
        String cs = charset == null || charset.isBlank() ? "utf8mb4" : charset.trim().toLowerCase();
        if (!java.util.Set.of("utf8mb4", "utf8", "gbk", "latin1").contains(cs)) {
            throw new BizException(400, "字符集只支持 utf8mb4 / utf8 / gbk / latin1");
        }
        adminRun(c, "CREATE DATABASE `" + db + "` DEFAULT CHARACTER SET " + cs
            + " COLLATE " + ("utf8mb4".equals(cs) ? "utf8mb4_general_ci" : cs + "_general_ci"),
            "数据库管理（建库）");
    }

    /**
     * 删库。库里的数据会一起消失，前端必须让用户手打库名确认；
     * 系统库与不存在的库都在这里挡掉。
     */
    public void dropDatabase(Long instanceId, String operator, String name) {
        Ctx c = prepare(instanceId, operator);
        requireMysql(c);
        String db = safeName(name);
        if (!databases(instanceId, operator).contains(db)) {
            throw new BizException(404, "库不存在，可能刚被删掉，请刷新后再试");
        }
        adminRun(c, "DROP DATABASE `" + db + "`", "数据库管理（删库）");
    }

    private void requireMysql(Ctx c) {
        if (!DbInstance.ENGINE_MYSQL.equals(c.instance().getEngine())) {
            throw new BizException(400, "暂只支持在 MySQL 实例上建库/删库");
        }
    }

    private static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        if (!DatabaseSqlGuard.validIdentifier(n)) {
            throw new BizException(400, "库名只能是字母、数字、下划线，最长 64 位");
        }
        if (PROTECTED_DATABASES.contains(n.toLowerCase(java.util.Locale.ROOT))) {
            throw new BizException(403, "系统库不允许从平台删除或重建");
        }
        return n;
    }

    /**
     * 执行一条管理语句。
     *
     * <p>刻意不套 {@code SET SESSION TRANSACTION READ ONLY}——建库/删库本来就要求写权限。
     * 防护改由调用方完成：语句模板固定、库名过白名单、系统库黑名单，
     * 用户输入进不了 SQL 的其他位置。
     */
    private void adminRun(Ctx c, String sql, String kind) {
        DbInstance d = c.instance();
        String command = "MYSQL_PWD=" + DatabaseSqlGuard.shellQuote(c.dbPassword())
            + " mysql -h 127.0.0.1 -P " + d.getPort()
            + " -u " + DatabaseSqlGuard.shellQuote(d.getDbUser())
            + " --default-character-set=utf8mb4 --connect-timeout=" + CONNECT_TIMEOUT_SECONDS
            + " -e " + DatabaseSqlGuard.shellQuote(sql) + " 2>&1";
        long started = System.nanoTime();
        SshExecutor.SshExecResult r;
        try {
            r = ssh.exec(c.host(), c.sshPassword(), command, SSH_TIMEOUT_SECONDS);
        } catch (RuntimeException e) {
            long ms = (System.nanoTime() - started) / 1_000_000;
            recordAudit(c, kind, false, "SSH 执行异常", null, ms);
            throw new BizException(502, "连接数据库所在主机失败");
        }
        long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
        if (r == null || !r.isSuccess()) {
            recordAudit(c, kind, false, failureCategory(r), r == null ? null : r.exitCode(), ms);
            throw new BizException(502, databaseError(r));
        }
        recordAudit(c, kind, true, null, r.exitCode(), ms);
        log.info("数据库管理：{} 执行完成（实例 {}，操作者 {}）", kind, d.getId(), c.operator());
    }

    // ------------------------------------------------------------------

    private record Ctx(DbInstance instance, Host host, String sshPassword, String dbPassword,
                       String operator) {
    }

    private Ctx prepare(Long instanceId, String operator) {
        DbInstance d = instances.require(instanceId, operator);
        Host h = hostService.require(d.getHostId());
        hostService.assertCanUse(h, operator);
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

    private RunOutcome run(Ctx c, String database, String sql, boolean limitRows, String kind) {
        DbInstance d = c.instance();
        if (DbInstance.ENGINE_REDIS.equals(d.getEngine())
            || DbInstance.ENGINE_MONGODB.equals(d.getEngine())) {
            throw new BizException(400, "该引擎暂不支持 SQL 查询，只支持登记与连接测试");
        }
        String vendor = vendor(c);
        String command = d.getEngine().equals(DbInstance.ENGINE_POSTGRES)
            ? postgresCommand(d, c.dbPassword(), database, sql, limitRows)
            : mysqlCommand(d, c.dbPassword(), database, sql, limitRows, vendor);
        return runCommand(c, command, kind);
    }

    private RunOutcome runCommand(Ctx c, String command, String kind) {
        long started = System.nanoTime();
        SshExecutor.SshExecResult r;
        try {
            r = ssh.exec(c.host(), c.sshPassword(), command, SSH_TIMEOUT_SECONDS);
        } catch (RuntimeException e) {
            long ms = (System.nanoTime() - started) / 1_000_000;
            // 审计只记固定类别；异常文本可能含命令或连接细节，不落库。
            recordAudit(c, kind, false, "SSH 执行异常", null, ms);
            log.warn("数据库只读查询 SSH 执行异常（主机 {}）：{}", c.host().getId(),
                safe(e.getMessage()));
            throw new BizException(502, "连接数据库所在主机失败，请查看脱敏诊断信息");
        }
        long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
        if (r == null || !r.isSuccess()) {
            // 客户端退出码 / 超时 / SSH 错误都在解析前传播，绝不把 stdout 当数据。
            recordAudit(c, kind, false, failureCategory(r), r == null ? null : r.exitCode(), ms);
            throw new BizException(r != null && r.isTimedOut() ? 504 : 502, databaseError(r));
        }
        recordAudit(c, kind, true, null, r.exitCode(), ms);
        return new RunOutcome(r.stdout() == null ? "" : r.stdout(), ms);
    }

    private static String redisPingCommand(DbInstance d, String password) {
        String script = """
            import base64,socket,sys
            port=int(sys.argv[1])
            user=base64.b64decode(sys.argv[2])
            password=base64.b64decode(sys.argv[3])
            def command(sock,stream,*args):
                sock.sendall(b'*'+str(len(args)).encode()+b'\\r\\n'+b''.join(
                    b'$'+str(len(a)).encode()+b'\\r\\n'+a+b'\\r\\n' for a in args))
                line=stream.readline(4096)
                if not line.endswith(b'\\r\\n') or not line.startswith(b'+'):
                    if line.startswith((b'-NOAUTH',b'-WRONGPASS')):
                        raise RuntimeError('Redis authentication failed')
                    raise RuntimeError('Redis rejected connection test')
                return line[1:-2]
            try:
                with socket.create_connection(('127.0.0.1',port),timeout=5) as sock:
                    with sock.makefile('rb') as stream:
                        if password:
                            args=(b'AUTH',user,password) if user else (b'AUTH',password)
                            if command(sock,stream,*args)!=b'OK':
                                raise RuntimeError('Redis authentication failed')
                        if command(sock,stream,b'PING')!=b'PONG':
                            raise RuntimeError('Redis did not return PONG')
                        print('PONG')
            except OSError:
                sys.exit('Redis connection failed or timed out')
            except RuntimeError as error:
                sys.exit(str(error))
            """;
        var encoder = java.util.Base64.getEncoder();
        return "python3 -c " + DatabaseSqlGuard.shellQuote(script) + " " + d.getPort() + " "
            + DatabaseSqlGuard.shellQuote(encoder.encodeToString(
                (d.getDbUser() == null ? "" : d.getDbUser()).getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            + " " + DatabaseSqlGuard.shellQuote(encoder.encodeToString(
                password.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private void recordAudit(Ctx c, String kind, boolean allowed, String reason,
                             Integer exitCode, long durationMs) {
        try {
            // 只记操作者、主机、类别、状态和耗时；SQL 原文、口令与查询结果都不入库。
            audit.recordForHost(c.host(), c.operator(), kind, CommandAudit.SOURCE_DATABASE,
                allowed, reason, exitCode, null, null, durationMs);
        } catch (RuntimeException e) {
            // 审计失败不改变查询结果，但必须留下可观察日志，不能静默丢弃。
            log.warn("数据库只读查询审计写入失败（主机 {}，类别 {}）：{}", c.host().getId(), kind,
                e.getClass().getSimpleName());
        }
    }

    /** 审计使用的固定失败类别，不含原始 SQL、客户端错误行或敏感常量。 */
    private static String failureCategory(SshExecutor.SshExecResult r) {
        if (r == null) {
            return "SSH 连接失败";
        }
        if (r.isTimedOut()) {
            return "命令执行超时";
        }
        if (r.errorMessage() == null || r.errorMessage().isBlank()) {
            return "命令执行失败";
        }
        return "命令执行错误";
    }

    /**
     * 探测 mysql 家族厂商。探测连接不设置任何厂商相关变量，避免 MariaDB 在返回
     * VERSION 之前就因未知变量失败；探测失败就按「未知」处理，本次不设置语句超时，
     * 由客户端/SSH 超时兜底，不做隐式重试。
     */
    private String vendor(Ctx c) {
        if (c.instance().getEngine().equals(DbInstance.ENGINE_POSTGRES)) {
            return "postgres";
        }
        String key = vendorKey(c.instance());
        long now = System.currentTimeMillis();
        Vendor cached = vendors.get(key);
        if (cached != null && cached.expiresAt() > now) {
            return cached.kind();
        }
        String version = probeVersion(c);
        String kind;
        long ttl;
        if (version == null) {
            kind = "unknown";
            ttl = VENDOR_UNKNOWN_CACHE_MS;
        } else {
            kind = version.toLowerCase(Locale.ROOT).contains("mariadb") ? "mariadb" : "mysql";
            ttl = VENDOR_CACHE_MS;
        }
        vendors.put(key, new Vendor(kind, version == null ? "" : version, now + ttl));
        return kind;
    }

    /**
     * 缓存必须绑定主机与端口：实例编辑后换了目标机，旧厂商结论不能再复用。
     */
    private static String vendorKey(DbInstance d) {
        return d.getId() + "@" + d.getHostId() + ":" + d.getPort();
    }

    private String probeVersion(Ctx c) {
        try {
            String command = mysqlCommand(c.instance(), c.dbPassword(), null,
                "SELECT VERSION()", false, "unknown");
            SshExecutor.SshExecResult r = ssh.exec(c.host(), c.sshPassword(), command,
                SSH_TIMEOUT_SECONDS);
            if (r != null && r.isSuccess() && r.stdout() != null && !r.stdout().isBlank()) {
                return r.stdout().strip();
            }
        } catch (RuntimeException e) {
            log.debug("MySQL 厂商探测失败，本次按未知厂商处理：{}", e.getClass().getSimpleName());
        }
        return null;
    }

    private static String mysqlCommand(DbInstance d, String password, String database,
                                       String sql, boolean limitRows, String vendor) {
        String body = limitRows ? DatabaseSqlGuard.withRowLimit(sql, MAX_ROWS) : sql;
        // 会话级只读：即使账号权限配置有误，写语句也会在数据库端被拒绝。
        String script = "SET SESSION TRANSACTION READ ONLY; " + mysqlTimeoutPrefix(vendor) + body;
        StringBuilder sb = new StringBuilder();
        sb.append("MYSQL_PWD=").append(DatabaseSqlGuard.shellQuote(password)).append(' ')
            .append("mysql -h 127.0.0.1 -P ").append(d.getPort())
            .append(" -u ").append(DatabaseSqlGuard.shellQuote(d.getDbUser()))
            .append(" --binary-mode --batch --default-character-set=utf8mb4")
            .append(" --connect-timeout=").append(CONNECT_TIMEOUT_SECONDS);
        if (database != null && !database.isBlank()) {
            sb.append(' ').append(DatabaseSqlGuard.shellQuote(database));
        }
        sb.append(" -e ").append(DatabaseSqlGuard.shellQuote(script)).append(" 2>&1");
        return sb.toString();
    }

    /**
     * MySQL 与 MariaDB 的语句超时变量不同；按厂商选择，避免一边直接坏掉。
     * 厂商未知时不设置任何变量，只靠客户端/SSH 超时兜底，避免凭猜测把一个
     * 变量发给不认识的服务器后再隐式重试一次长查询。
     */
    private static String mysqlTimeoutPrefix(String vendor) {
        if (vendor == null) {
            return "";
        }
        if ("mariadb".equals(vendor)) {
            return "SET SESSION max_statement_time=" + (STATEMENT_TIMEOUT_MS / 1000.0) + "; ";
        }
        if ("mysql".equals(vendor)) {
            return "SET SESSION MAX_EXECUTION_TIME=" + STATEMENT_TIMEOUT_MS + "; ";
        }
        return "";
    }

    private static String postgresCommand(DbInstance d, String password, String database,
                                          String sql, boolean limitRows) {
        String body = limitRows ? DatabaseSqlGuard.withRowLimit(sql, MAX_ROWS) : sql;
        // 超时与只读都通过 PGOPTIONS 在会话启动时设置，不把 SET 的
        // 命令标签混进 -t 的数据输出；-q 再兜底抑制命令状态行。
        String options = "-c statement_timeout=" + STATEMENT_TIMEOUT_MS
            + " -c default_transaction_read_only=on";
        StringBuilder sb = new StringBuilder();
        sb.append("PGCONNECT_TIMEOUT=").append(CONNECT_TIMEOUT_SECONDS).append(' ')
            .append("PGOPTIONS=").append(DatabaseSqlGuard.shellQuote(options)).append(' ')
            .append("PGPASSWORD=").append(DatabaseSqlGuard.shellQuote(password)).append(' ')
            .append("psql -X -q -v ON_ERROR_STOP=1 -h 127.0.0.1 -p ").append(d.getPort())
            .append(" -U ").append(DatabaseSqlGuard.shellQuote(d.getDbUser()))
            .append(" -d ").append(DatabaseSqlGuard.shellQuote(
                database == null || database.isBlank() ? "postgres" : database))
            .append(" -A -F '|' -t -c ").append(DatabaseSqlGuard.shellQuote(body)).append(" 2>&1");
        return sb.toString();
    }

    // ------------------------------------------------------------------ 解析

    static QueryResult parseTabular(String engine, String out) {
        List<String> lines = lines(out);
        // mysql 客户端会往 stderr 打 WARNING（如 --ssl-verify-server-cert 被忽略），
        // 命令里把 stderr 并进了 stdout，这些行会排在表头前面、被当成第一列。
        // 只跳过开头连续的 WARNING，不碰结果行里正常出现的同名文本。
        int start = 0;
        while (start < lines.size() && lines.get(start).startsWith("WARNING:")) {
            start++;
        }
        lines = lines.subList(start, lines.size());
        if (lines.isEmpty()) {
            return new QueryResult(engine, List.of(), List.of(), 0, false, "");
        }
        String[] head = lines.get(0).split("\t", -1);
        List<String> columns = new ArrayList<>(head.length);
        for (String h : head) {
            columns.add(h);
        }
        List<List<String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            if (rows.size() >= MAX_ROWS) {
                return new QueryResult(engine, columns, rows, rows.size(), true, "");
            }
            String[] cells = lines.get(i).split("\t", -1);
            List<String> row = new ArrayList<>(columns.size());
            for (int j = 0; j < columns.size(); j++) {
                row.add(j < cells.length ? unescape(cells[j]) : "");
            }
            rows.add(row);
        }
        return new QueryResult(engine, columns, rows, rows.size(), lines.size() - 1 > rows.size(), "");
    }

    /** postgres 走的是纯文本输出（-t 无表头），按行放进单列，至少不丢内容。 */
    static QueryResult parsePlain(String engine, String out) {
        List<String> all = lines(out);
        List<List<String>> rows = new ArrayList<>();
        for (String line : all) {
            if (rows.size() >= MAX_ROWS) {
                break;
            }
            rows.add(List.of(line));
        }
        return new QueryResult(engine, List.of("result"), rows, rows.size(),
            all.size() > rows.size(), "");
    }

    static List<String> firstColumn(QueryResult r) {
        List<String> out = new ArrayList<>();
        for (List<String> row : r.rows()) {
            if (!row.isEmpty() && !row.get(0).isBlank()) {
                out.add(row.get(0));
            }
        }
        return out;
    }

    /** mysql --batch 会把换行与制表符转义成 \n \t，展示时替换成空格。 */
    static String unescape(String s) {
        return s.replace("\\t", " ").replace("\\n", " ").replace("\\\\", "\\");
    }

    private static List<String> lines(String out) {
        List<String> list = new ArrayList<>();
        if (out == null) {
            return list;
        }
        for (String line : out.split("\n")) {
            String t = line.replace("\r", "");
            if (!t.isBlank()) {
                list.add(t);
            }
        }
        return list;
    }

    /**
     * 失败诊断只取一行脱敏文本并截断，不把完整 stdout/stderr 或查询结果返回给前端。
     * 审计不保存这段文本，避免 SQL 常量或客户端 LINE 1 片段落库。
     */
    private static String databaseError(SshExecutor.SshExecResult r) {
        if (r == null) {
            return "连接数据库所在主机失败";
        }
        if (r.isTimedOut()) {
            return "数据库命令执行超时（>" + SSH_TIMEOUT_SECONDS + " 秒），已中断";
        }
        String detail = firstLine(AuditQueryService.sanitize(
            r.stderr() == null || r.stderr().isBlank() ? r.stdout() : r.stderr()));
        if (detail.length() > MAX_ERROR_DETAIL) {
            detail = detail.substring(0, MAX_ERROR_DETAIL) + "…";
        }
        String code = r.exitCode() == null ? "未知" : String.valueOf(r.exitCode());
        return "数据库命令执行失败（退出码 " + code + "）"
            + (detail.isBlank() ? "，请检查目标机客户端与数据库账号权限" : "：" + detail);
    }

    private static String safe(String text) {
        if (text == null || text.isBlank()) {
            return "未知错误";
        }
        return AuditQueryService.sanitize(text);
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        for (String line : text.split("\n")) {
            if (!line.isBlank()) {
                return line.strip();
            }
        }
        return "";
    }
}
