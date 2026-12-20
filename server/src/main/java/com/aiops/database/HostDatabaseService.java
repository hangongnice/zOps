package com.aiops.database;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

/**
 * 面向主机自动识别到的本地数据库进程/容器（以及已登记实例）的统一运维服务。
 *
 * <p>覆盖完整数据库管理能力：概况、运行状态、性能参数、配置文件、日志、慢日志、
 * 用户/授权、远程访问、root 密码、备份恢复、服务启停、只读 SQL 与 Redis 控制台。
 * 所有写操作均经过部署写权限校验与审计记录；凭据仅经 stdin 传入远端 Python 助手，不进命令行参数或审计。
 */
@Service
public class HostDatabaseService {

    private static final Logger log = LoggerFactory.getLogger(HostDatabaseService.class);
    private static final int SSH_TIMEOUT_SECONDS = 45;
    private static final int LONG_SSH_TIMEOUT_SECONDS = 300;
    private static final Set<String> ALLOWED_ENGINES = Set.of("mysql", "postgres", "redis", "mongodb");
    private static final Set<String> ALLOWED_SOURCES = Set.of("docker", "process", "systemd");
    /** 数据库最高权限/系统内置账号：团队共享主机上仅团队管理员可创建、修改密码、删除或调整授权。 */
    private static final Set<String> PRIVILEGED_DB_USERS = Set.of(
        "root", "postgres", "admin", "mysql.sys", "mysql.session", "mysql.infoschema", "mariadb.sys");

    private static final String HELPER_B64 = loadHelperBase64();

    private final HostService hostService;
    private final DbInstanceService instances;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    private final DbCatalogRepo catalogRepo;
    private final ManagedExecutor managed;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.hostinfo.HostInfoService inventory;
    private final ObjectMapper json = new ObjectMapper();

    public HostDatabaseService(HostService hostService,
                               DbInstanceService instances,
                               SshExecutor ssh,
                               SshReadGate gate,
                               AuditQueryService audit,
                               DbCatalogRepo catalogRepo,
                               ManagedExecutor managed) {
        this.hostService = hostService;
        this.instances = instances;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.catalogRepo = catalogRepo;
        this.managed = managed;
    }

    public record Target(
        String engine,
        String source,
        String name,
        Integer port,
        String unit,
        Long instanceId
    ) {}

    public record OverviewDbRow(
        String name,
        long tables,
        List<String> users,
        String owner,
        String size,
        String description,
        String createdAt
    ) {}

    public record OverviewResult(
        boolean connected,
        boolean authRequired,
        String authHint,
        String version,
        boolean remoteAccess,
        String hostAddress,
        List<OverviewDbRow> databases,
        Map<String, Object> redisSummary
    ) {}

    public record UserItem(String user, String host, List<String> databases) {}

    public record LoadSample(String sampledAt, Long connections, Long active, Long opsPerSec,
                             Long totalOperations, Long uptimeSeconds, Long memoryBytes) {}

    public record ConfigResult(String path, String content, boolean writable, String source, String revision) {}

    public record LogsResult(String source, String content) {}

    public record SlowLogsResult(boolean enabled, double longQueryTime, String logFile, String content) {}

    public record ServiceControlResult(String mode, String name, String status) {}

    public record BackupItem(String name, long size, long mtime) {}

    public OverviewResult overview(Long hostId, Target target, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "overview", Map.of(), "主机数据库概况", SSH_TIMEOUT_SECONDS);
        boolean connected = data.path("connected").asBoolean(false);
        boolean authRequired = data.path("authRequired").asBoolean(false);
        String authHint = data.path("authHint").asText("");
        String version = data.path("version").asText("");
        boolean remoteAccess = data.path("remoteAccess").asBoolean(false);

        long catalogKey = catalogKey(hostId, ctx.target());
        Map<String, DbCatalog> catalogMap = new HashMap<>();
        try {
            for (DbCatalog row : catalogRepo.findByInstanceId(catalogKey)) {
                catalogMap.put(row.getDbName(), row);
            }
        } catch (RuntimeException ignored) {
            // 元数据失败不影响实时列表
        }

        List<OverviewDbRow> rows = new ArrayList<>();
        JsonNode dbsNode = data.path("databases");
        if (dbsNode.isArray()) {
            for (JsonNode n : dbsNode) {
                String dbName = n.path("name").asText("");
                if (dbName.isBlank()) continue;
                DbCatalog meta = catalogMap.get(dbName);
                if (meta == null) {
                    meta = new DbCatalog();
                    meta.setInstanceId(catalogKey);
                    meta.setDbName(dbName);
                    meta.setCreatedAt(Instant.now());
                    try {
                        meta = catalogRepo.save(meta);
                    } catch (RuntimeException ignored) {
                        // 忽略并发或元数据写入异常
                    }
                }
                List<String> users = new ArrayList<>();
                if (n.path("users").isArray()) {
                    for (JsonNode u : n.path("users")) {
                        users.add(u.asText(""));
                    }
                }
                rows.add(new OverviewDbRow(
                    dbName,
                    n.path("tables").asLong(-1L),
                    users,
                    n.path("owner").asText(""),
                    n.path("size").asText(""),
                    meta.getDescription(),
                    meta.getCreatedAt() == null ? null : meta.getCreatedAt().toString()
                ));
            }
        }
        Map<String, Object> redisSummary = null;
        if (data.has("redisSummary") && data.get("redisSummary").isObject()) {
            redisSummary = json.convertValue(data.get("redisSummary"), Map.class);
        }
        return new OverviewResult(
            connected, authRequired, authHint, version, remoteAccess,
            ctx.host().getHost(), rows, redisSummary
        );
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> status(Long hostId, Target target, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "status", Map.of(), "数据库运行状态", SSH_TIMEOUT_SECONDS);
        return json.convertValue(data, Map.class);
    }

    public LoadSample load(Long hostId, Target target, String operator) {
        JsonNode data = loadData(hostId, target, operator, "load");
        return new LoadSample(Instant.now().toString(), count(data, "connections"), count(data, "active"),
            count(data, "opsPerSec"), count(data, "totalOperations"), count(data, "uptimeSeconds"),
            count(data, "memoryBytes"));
    }

    public record DatabaseSamples(String sampledAt, JsonNode databases) {}

    public DatabaseSamples databaseLoads(Long hostId, Target target, String operator) {
        JsonNode rows = loadData(hostId, target, operator, "database_loads");
        return new DatabaseSamples(Instant.now().toString(), rows);
    }

    private JsonNode loadData(Long hostId, Target target, String operator, String action) {
        Ctx ctx = prepare(hostId, target, operator, false);
        DbInstance instance = ctx.credentialSource();
        Map<String, Object> payload = Map.of();
        if (instance != null) {
            boolean docker = "docker".equals(ctx.target().source());
            if (!instance.getEngine().equals(ctx.target().engine())
                || (!docker && !instance.getPort().equals(ctx.target().port()))) {
                throw new BizException(400, "监控目标的引擎或端口与登记实例不一致");
            }
            if (docker) payload = Map.of("registeredPort", instance.getPort());
        }
        return invoke(ctx, action, payload, "数据库负载采样", "load".equals(action) ? 12 : 20);
    }

    private static Long count(JsonNode data, String key) {
        JsonNode value = data.path(key);
        return value.isIntegralNumber() && value.canConvertToLong() ? value.asLong() : null;
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> variables(Long hostId, Target target, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "variables", Map.of(), "数据库运行参数", SSH_TIMEOUT_SECONDS);
        Map<String, String> map = new LinkedHashMap<>();
        data.properties().forEach(e -> map.put(e.getKey(), e.getValue().asText("")));
        return map;
    }

    public ConfigResult readConfig(Long hostId, Target target, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "config_read", Map.of(), "读取数据库配置文件", SSH_TIMEOUT_SECONDS);
        return new ConfigResult(
            data.path("path").asText(""),
            data.path("content").asText(""),
            data.path("writable").asBoolean(false),
            data.path("source").asText("none"), data.path("revision").asText("")
        );
    }

    public Map<String, Object> saveConfig(Long hostId, Target target, String content, String revision, boolean restart, String operator) {
        Ctx ctx = prepareManage(hostId, target, operator);
        if (revision == null || !revision.matches("[a-f0-9]{64}"))
            throw new BizException(409, "配置缺少版本，请重新读取");
        if (content == null || content.isBlank()) {
            throw new BizException(400, "配置内容不能为空");
        }
        JsonNode data = invoke(ctx, "config_save",
            Map.of("content", content, "restart", restart, "revision", revision), "保存数据库配置", 120);
        return Map.of(
            "path", data.path("path").asText(""),
            "backup", data.path("backup").asText(""),
            "restarted", data.path("restarted").asBoolean(false)
        );
    }

    public LogsResult logs(Long hostId, Target target, int tail, boolean timestamps, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        int safeTail = Math.max(10, Math.min(tail, 2000));
        JsonNode data = invoke(ctx, "logs",
            Map.of("tail", safeTail, "timestamps", timestamps), "读取数据库日志", SSH_TIMEOUT_SECONDS);
        return new LogsResult(data.path("source").asText("none"), data.path("content").asText(""));
    }

    public SlowLogsResult slowLogs(Long hostId, Target target, int tail, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        int safeTail = Math.max(10, Math.min(tail, 1000));
        JsonNode data = invoke(ctx, "slow_logs", Map.of("tail", safeTail), "读取数据库慢日志", SSH_TIMEOUT_SECONDS);
        return new SlowLogsResult(
            data.path("enabled").asBoolean(false),
            data.path("longQueryTime").asDouble(10.0),
            data.path("logFile").asText(""),
            data.path("content").asText("")
        );
    }

    public List<UserItem> users(Long hostId, Target target, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "users", Map.of(), "读取数据库账号列表", SSH_TIMEOUT_SECONDS);
        return parseUsers(data);
    }

    public void createDatabase(Long hostId, Target target, Map<String, Object> payload, String operator) {
        String grantee = payload == null ? "" : String.valueOf(payload.getOrDefault("username", ""));
        Ctx ctx = prepareUserWrite(hostId, target, grantee, operator);
        invoke(ctx, "create_database", payload, "创建数据库", SSH_TIMEOUT_SECONDS);
        String name = String.valueOf(payload.getOrDefault("name", "")).trim();
        String desc = String.valueOf(payload.getOrDefault("description", "")).trim();
        if (!name.isBlank() && !desc.isBlank()) {
            saveDescriptionInternal(catalogKey(hostId, ctx.target()), name, desc);
        }
    }

    public void dropDatabase(Long hostId, Target target, String name, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        invoke(ctx, "drop_database", Map.of("name", name == null ? "" : name.trim()), "删除数据库", SSH_TIMEOUT_SECONDS);
    }

    public String updateDescription(Long hostId, Target target, String name, String description, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        String db = name == null ? "" : name.trim();
        if (!DatabaseSqlGuard.validSelectedDatabase(db)) {
            throw new BizException(400, "库名不合法");
        }
        String text = description == null ? "" : description.trim();
        if (text.length() > 255) {
            throw new BizException(400, "描述最多 255 字");
        }
        return saveDescriptionInternal(catalogKey(hostId, ctx.target()), db, text);
    }

    public List<UserItem> createUser(Long hostId, Target target, Map<String, Object> payload, String operator) {
        Ctx ctx = prepareUserWrite(hostId, target, payload == null ? null : String.valueOf(payload.getOrDefault("user", "")), operator);
        JsonNode data = invoke(ctx, "create_user", payload, "创建数据库账号", SSH_TIMEOUT_SECONDS);
        return parseUsers(data);
    }

    public List<UserItem> updateUser(Long hostId, Target target, Map<String, Object> payload, String operator) {
        Ctx ctx = prepareUserWrite(hostId, target, payload == null ? null : String.valueOf(payload.getOrDefault("user", "")), operator);
        JsonNode data = invoke(ctx, "update_user", payload, "更新数据库账号", SSH_TIMEOUT_SECONDS);
        return parseUsers(data);
    }

    public List<UserItem> dropUser(Long hostId, Target target, String user, String host, String operator) {
        Ctx ctx = prepareUserWrite(hostId, target, user, operator);
        JsonNode data = invoke(ctx, "drop_user",
            Map.of("user", user == null ? "" : user.trim(), "host", host == null ? "%" : host.trim()),
            "删除数据库账号", SSH_TIMEOUT_SECONDS);
        return parseUsers(data);
    }

    public void changeGrant(Long hostId, Target target, String user, String host, String database, boolean revoke, String operator) {
        Ctx ctx = prepareUserWrite(hostId, target, user, operator);
        invoke(ctx, revoke ? "grant_revoke" : "grant_add",
            Map.of("user", user == null ? "" : user.trim(),
                "host", host == null ? "%" : host.trim(),
                "database", database == null ? "" : database.trim()),
            revoke ? "取消数据库授权" : "添加数据库授权", SSH_TIMEOUT_SECONDS);
    }

    public boolean setRemoteAccess(Long hostId, Target target, boolean enable, String password, String operator) {
        Ctx ctx = prepareManage(hostId, target, operator);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enable", enable);
        if (password != null && !password.isBlank()) {
            body.put("password", password);
        }
        JsonNode data = invoke(ctx, "remote_access", body, "修改数据库远程访问", SSH_TIMEOUT_SECONDS);
        return data.path("remoteAccess").asBoolean(enable);
    }

    public void changeRootPassword(Long hostId, Target target, String password, String operator) {
        Ctx ctx = prepareManage(hostId, target, operator);
        invoke(ctx, "root_password", Map.of("password", password == null ? "" : password),
            "修改数据库 root 密码", SSH_TIMEOUT_SECONDS);
    }

    public Map<String, Object> updateVariables(Long hostId, Target target, List<Map<String, Object>> variables,
                                               boolean restart, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        JsonNode data = invoke(ctx, "update_variables",
            Map.of("variables", variables == null ? List.of() : variables, "restart", restart),
            "调整数据库性能参数", 120);
        return Map.of(
            "applied", data.path("applied").asInt(0),
            "persisted", data.path("persisted").asBoolean(false)
        );
    }

    public ServiceControlResult controlService(Long hostId, Target target, String operation, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        String op = operation == null ? "" : operation.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("start", "stop", "restart").contains(op)) {
            throw new BizException(400, "只支持 start / stop / restart");
        }
        JsonNode data = invoke(ctx, "service_control", Map.of("operation", op),
            "数据库服务控制（" + op + "）", 120);
        return new ServiceControlResult(
            data.path("mode").asText("none"),
            data.path("name").asText(""),
            data.path("status").asText("unknown")
        );
    }

    /** 登记实例通过同一个远端助手操作备份；目标地址和凭据均来自已授权的实例记录。 */
    List<BackupItem> registeredBackup(Long instanceId, String operator, String action, String database, String file) {
        DbInstance instance = instances.require(instanceId, operator);
        if (!DbInstance.ENGINE_MYSQL.equals(instance.getEngine())) {
            throw new BizException(400, "这些功能目前只支持 MySQL 实例");
        }
        Target target = new Target("mysql", "process", "mysql", null, null, instanceId);
        Ctx ctx = prepare(instance.getHostId(), target, operator, !"backups_list".equals(action));
        String kind = switch (action) {
            case "backup_create" -> "创建数据库备份";
            case "backup_restore" -> "导入数据库备份";
            case "backup_delete" -> "删除数据库备份";
            case "backups_list" -> "读取数据库备份";
            default -> throw new IllegalArgumentException("未知的备份操作");
        };
        return parseBackups(invoke(ctx, action, Map.of("database", database == null ? "" : database.trim(),
            "file", file == null ? "" : file.trim(), "filterDatabase", ""), kind, LONG_SSH_TIMEOUT_SECONDS));
    }

    public List<BackupItem> listBackups(Long hostId, Target target, String database, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "backups_list",
            Map.of("database", database == null ? "" : database.trim()), "读取数据库备份", SSH_TIMEOUT_SECONDS);
        return parseBackups(data);
    }

    public List<BackupItem> createBackup(Long hostId, Target target, String database, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        JsonNode data = invoke(ctx, "backup_create",
            Map.of("database", database == null ? "" : database.trim()), "创建数据库备份", LONG_SSH_TIMEOUT_SECONDS);
        return parseBackups(data);
    }

    public List<BackupItem> restoreBackup(Long hostId, Target target, String file, String database,
                                          String filterDatabase, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        JsonNode data = invoke(ctx, "backup_restore",
            Map.of("file", file == null ? "" : file.trim(),
                "database", database == null ? "" : database.trim(),
                "filterDatabase", filterDatabase == null ? "" : filterDatabase.trim()),
            "导入数据库备份", LONG_SSH_TIMEOUT_SECONDS);
        return parseBackups(data);
    }

    public List<BackupItem> deleteBackup(Long hostId, Target target, String file,
                                         String filterDatabase, String operator) {
        Ctx ctx = prepare(hostId, target, operator, true);
        JsonNode data = invoke(ctx, "backup_delete",
            Map.of("file", file == null ? "" : file.trim(),
                "filterDatabase", filterDatabase == null ? "" : filterDatabase.trim()),
            "删除数据库备份", SSH_TIMEOUT_SECONDS);
        return parseBackups(data);
    }

    public String redisExec(Long hostId, Target target, String command, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        JsonNode data = invoke(ctx, "redis_exec",
            Map.of("command", command == null ? "" : command.trim()), "Redis 只读命令", SSH_TIMEOUT_SECONDS);
        return data.path("output").asText("");
    }

    public List<String> tables(Long hostId, Target target, String database, String operator) {
        Ctx ctx = prepare(hostId, target, operator, false);
        if (!DatabaseSqlGuard.validSelectedDatabase(database)) {
            throw new BizException(400, "库名不合法");
        }
        JsonNode data = invoke(ctx, "tables", Map.of("database", database), "读取数据表列表", SSH_TIMEOUT_SECONDS);
        List<String> out = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode n : data) out.add(n.asText(""));
        }
        return out;
    }

    public DatabaseQueryService.QueryResult readonlyQuery(Long hostId, Target target, String database,
                                                          String sql, String operator) {
        String reason = DatabaseSqlGuard.rejectReason(sql);
        if (reason != null) {
            throw new BizException(400, reason);
        }
        if (database != null && !database.isBlank() && !DatabaseSqlGuard.validSelectedDatabase(database)) {
            throw new BizException(400, "库名不合法");
        }
        Ctx ctx = prepare(hostId, target, operator, false);
        String limited = DatabaseSqlGuard.withRowLimit(sql, DatabaseQueryService.MAX_ROWS);
        JsonNode data = invoke(ctx, "readonly_query",
            Map.of("database", database == null ? "" : database, "sql", limited),
            "数据库只读查询（" + DatabaseSqlGuard.statementKind(sql) + "）", SSH_TIMEOUT_SECONDS);
        List<String> cols = new ArrayList<>();
        if (data.path("columns").isArray()) {
            for (JsonNode c : data.path("columns")) cols.add(c.asText(""));
        }
        List<List<String>> rows = new ArrayList<>();
        if (data.path("rows").isArray()) {
            for (JsonNode r : data.path("rows")) {
                List<String> cells = new ArrayList<>();
                if (r.isArray()) {
                    for (JsonNode cell : r) cells.add(cell.asText(""));
                }
                rows.add(cells);
            }
        }
        return new DatabaseQueryService.QueryResult(
            data.path("engine").asText(ctx.target().engine()),
            cols, rows, data.path("rowCount").asInt(rows.size()),
            data.path("truncated").asBoolean(false), ""
        );
    }

    // ---------------- 内部 ----------------

    private record Ctx(Host host, String sshPassword, Target target, String dbUser, String dbPassword,
                       String operator, DbInstance credentialSource) {}

    private Ctx prepareUserWrite(Long hostId, Target raw, String dbUser, String operator) {
        String normalized = dbUser == null ? "" : dbUser.trim().toLowerCase(Locale.ROOT);
        if (PRIVILEGED_DB_USERS.contains(normalized)) {
            return prepareManage(hostId, raw, operator);
        }
        return prepare(hostId, raw, operator, true);
    }

    /** 主机管理级数据库写操作（重置 root 密码、开启/关闭 root 远程访问、修改超级账号）：团队共享主机仅允许团队管理员。 */
    private Ctx prepareManage(Long hostId, Target raw, String operator) {
        Ctx ctx = prepare(hostId, raw, operator, true);
        hostService.assertCanManageHost(ctx.host(), operator);
        return ctx;
    }

    private Ctx prepare(Long hostId, Target raw, String operator, boolean write) {
        if (raw == null) {
            throw new BizException(400, "缺少目标数据库服务信息");
        }
        String engine = raw.engine() == null ? "" : raw.engine().trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_ENGINES.contains(engine)) {
            throw new BizException(400, "不支持的数据库引擎");
        }
        String source = raw.source() == null ? "" : raw.source().trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_SOURCES.contains(source)) {
            throw new BizException(400, "不支持的服务来源类型");
        }
        String name = raw.name() == null ? "" : raw.name().trim();
        if (!name.matches("[A-Za-z0-9_.@-]{1,128}")) {
            throw new BizException(400, "数据库服务名称不合法");
        }
        String unit = raw.unit() == null ? "" : raw.unit().trim();
        if (!unit.isEmpty() && !unit.matches("[A-Za-z0-9_.@-]{1,128}")) {
            throw new BizException(400, "服务单元名不合法");
        }
        Integer port = raw.port();
        if (port != null && (port < 1 || port > 65535)) {
            throw new BizException(400, "端口号必须在 1~65535 之间");
        }

        Host host = hostService.require(hostId);
        if (write) managed.assertHostWritable(host, operator);
        else hostService.assertCanUse(host, operator);

        String sshPassword = hostService.decryptPassword(host);
        if (sshPassword == null) {
            throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        }

        String dbUser = null;
        String dbPassword = null;
        DbInstance inst = null;
        if (raw.instanceId() != null) {
            inst = instances.require(raw.instanceId(), operator);
            if (!hostId.equals(inst.getHostId())) {
                throw new BizException(400, "实例与所选主机不匹配");
            }
            if (!engine.equals(inst.getEngine()) || port != null && !port.equals(inst.getPort()))
                throw new BizException(400, "数据库实例与目标引擎或端口不匹配");
            dbUser = inst.getDbUser();
            dbPassword = instances.decryptPassword(inst);
            if (dbPassword == null) {
                throw new BizException(400, DbInstanceService.CREDENTIAL_BROKEN_HINT);
            }
            if (port == null) {
                port = inst.getPort();
            }
        }

        Target normalized = new Target(engine, source, name, port, unit, raw.instanceId());
        return new Ctx(host, sshPassword, normalized, dbUser, dbPassword, operator, inst);
    }

    private JsonNode invoke(Ctx ctx, String action, Map<String, Object> payload, String auditKind, int timeoutSec) {
        if (Set.of("service_control", "logs", "slow_logs", "config_read", "config_save").contains(action)) {
            Target target = ctx.target();
            var actual = inventory.databaseServices(ctx.host().getId(), ctx.operator()).services();
            boolean found = actual != null && actual.stream().anyMatch(item ->
                target.engine().equals(item.engine()) && target.source().equals(item.source())
                && target.name().equals(item.name())
                && (target.port() == null || target.port().equals(item.port()))
                && java.util.Objects.equals(target.unit(), java.util.Objects.toString(item.unit(), "")));
            if (!found) throw new BizException(409, "目标服务与主机最新识别结果不符，请刷新后重试");
        }
        Map<String, Object> targetMap = new LinkedHashMap<>();
        targetMap.put("engine", ctx.target().engine());
        targetMap.put("source", ctx.target().source());
        targetMap.put("name", ctx.target().name());
        if (ctx.target().port() != null) targetMap.put("port", ctx.target().port());
        if (ctx.target().unit() != null && !ctx.target().unit().isEmpty()) targetMap.put("unit", ctx.target().unit());
        if (ctx.dbUser() != null) targetMap.put("dbUser", ctx.dbUser());
        if (ctx.dbPassword() != null) targetMap.put("dbPassword", ctx.dbPassword());

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("action", action);
        envelope.put("target", targetMap);
        envelope.put("payload", payload == null ? Map.of() : payload);

        String payloadB64 = Base64.getEncoder().encodeToString(
            json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8));
        String command = "python3 -c 'import base64,gzip;exec(gzip.decompress(base64.b64decode(\"" + HELPER_B64 + "\")))' <<'__OPSMIND_DB_EOF__'\n"
            + payloadB64 + "\n__OPSMIND_DB_EOF__";

        try (SshReadGate.Permit ignored = gate.acquire(ctx.host().getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r;
            try {
                r = ssh.exec(ctx.host(), ctx.sshPassword(), command, timeoutSec);
            } catch (RuntimeException e) {
                long ms = (System.nanoTime() - started) / 1_000_000;
                recordAudit(ctx, auditKind, false, "SSH 执行异常", null, ms);
                throw new BizException(502, "连接目标主机失败");
            }
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            if (r == null || !r.isSuccess()) {
                String detail = r == null ? "连接目标主机失败" : sanitizeDetail(r.stderr(), r.stdout(), r.errorMessage());
                recordAudit(ctx, auditKind, false, "命令执行失败", r == null ? null : r.exitCode(), ms);
                throw new BizException(r != null && r.isTimedOut() ? 504 : 502,
                    detail.isBlank() ? "数据库操作执行失败" : detail);
            }
            String stdout = r.stdout() == null ? "" : r.stdout().trim();
            JsonNode root;
            try {
                root = json.readTree(stdout);
            } catch (RuntimeException e) {
                recordAudit(ctx, auditKind, false, "输出格式异常", r.exitCode(), ms);
                throw new BizException(502, "目标主机返回的数据格式异常");
            }
            if (!root.path("ok").asBoolean(false)) {
                int code = root.path("code").asInt(502);
                String err = sanitizeSingleLine(root.path("error").asText("数据库操作失败"));
                recordAudit(ctx, auditKind, false, "业务执行失败", r.exitCode(), ms);
                throw new BizException(code, err);
            }
            // 大屏只读轮询不逐次写成功审计，避免按分屏数与刷新频率增长；失败仍记录。
            if (!"load".equals(action) && !"database_loads".equals(action)) recordAudit(ctx, auditKind, true, null, r.exitCode(), ms);
            return root.path("data");
        }
    }

    private String saveDescriptionInternal(long key, String db, String text) {
        DbCatalog meta = null;
        try {
            for (DbCatalog row : catalogRepo.findByInstanceId(key)) {
                if (db.equals(row.getDbName())) {
                    meta = row;
                    break;
                }
            }
        } catch (RuntimeException ignored) {}
        if (meta == null) {
            meta = new DbCatalog();
            meta.setInstanceId(key);
            meta.setDbName(db);
            meta.setCreatedAt(Instant.now());
        }
        meta.setDescription(text);
        catalogRepo.save(meta);
        return text;
    }

    static long catalogKey(Long hostId, Target target) {
        if (target.instanceId() != null) {
            return target.instanceId();
        }
        long h = Math.abs((long) (target.engine() + ":" + target.name()).hashCode()) % 999_999L + 1L;
        return -(hostId * 1_000_000L + h);
    }

    private List<UserItem> parseUsers(JsonNode data) {
        List<UserItem> out = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode n : data) {
                List<String> dbs = new ArrayList<>();
                if (n.path("databases").isArray()) {
                    for (JsonNode d : n.path("databases")) dbs.add(d.asText(""));
                }
                out.add(new UserItem(n.path("user").asText(""), n.path("host").asText("%"), dbs));
            }
        }
        return out;
    }

    private List<BackupItem> parseBackups(JsonNode data) {
        List<BackupItem> out = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode n : data) {
                out.add(new BackupItem(n.path("name").asText(""), n.path("size").asLong(0), n.path("mtime").asLong(0)));
            }
        }
        return out;
    }

    private void recordAudit(Ctx ctx, String kind, boolean ok, String reason, Integer exitCode, long ms) {
        try {
            audit.recordForHost(ctx.host(), ctx.operator(), kind, CommandAudit.SOURCE_DATABASE,
                ok, reason, exitCode, null, null, ms);
        } catch (RuntimeException e) {
            log.warn("数据库操作审计写入失败（主机 {}）：{}", ctx.host().getId(), e.getClass().getSimpleName());
        }
    }

    private static String sanitizeDetail(String stderr, String stdout, String errMsg) {
        String raw = stderr != null && !stderr.isBlank() ? stderr
            : (stdout != null && !stdout.isBlank() ? stdout : (errMsg == null ? "" : errMsg));
        return sanitizeSingleLine(raw);
    }

    private static String sanitizeSingleLine(String raw) {
        String cleaned = AuditQueryService.sanitize(raw == null ? "" : raw).replaceAll("\\s+", " ").trim();
        return cleaned.length() > 260 ? cleaned.substring(0, 260) + "…" : cleaned;
    }

    private static String loadHelperBase64() {
        try (var in = HostDatabaseService.class.getResourceAsStream("/remote/database_manage.py")) {
            if (in == null) {
                throw new IllegalStateException("缺少远程脚本 database_manage.py");
            }
            var compressed = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(compressed)) {
                in.transferTo(gzip);
            }
            return Base64.getEncoder().encodeToString(compressed.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException("无法读取远程脚本 database_manage.py", e);
        }
    }
}
