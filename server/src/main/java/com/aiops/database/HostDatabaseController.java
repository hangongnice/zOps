package com.aiops.database;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 主机本地数据库进程/容器运维接口（提供全功能数据库管理能力）。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/database-ops")
public class HostDatabaseController {

    private final HostDatabaseService service;
    private final UserRepositories.UserRepo userRepo;

    public HostDatabaseController(HostDatabaseService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    public record TargetReq(HostDatabaseService.Target target) {}

    public record LogsReq(HostDatabaseService.Target target, Integer tail, Boolean timestamps) {}

    public record ConfigSaveReq(HostDatabaseService.Target target, String content, String revision, Boolean restart) {}

    public record CreateDbReq(
        HostDatabaseService.Target target,
        String name,
        String charset,
        String collation,
        String userMode,
        String username,
        String host,
        String password,
        String description
    ) {}

    public record DropDbReq(HostDatabaseService.Target target, String name) {}

    public record DescReq(HostDatabaseService.Target target, String name, String description) {}

    public record CreateUserReq(
        HostDatabaseService.Target target,
        String user,
        String host,
        String password,
        List<String> databases,
        String privilege
    ) {}

    public record UpdateUserReq(
        HostDatabaseService.Target target,
        String user,
        String host,
        String password,
        List<String> databases
    ) {}

    public record DropUserReq(HostDatabaseService.Target target, String user, String host) {}

    public record GrantReq(HostDatabaseService.Target target, String user, String host, String database) {}

    public record RemoteAccessReq(HostDatabaseService.Target target, boolean enable, String password) {}

    public record RootPasswordReq(HostDatabaseService.Target target, String password) {}

    public record VariablesSaveReq(
        HostDatabaseService.Target target,
        List<Map<String, Object>> variables,
        Boolean restart
    ) {}

    public record ServiceActionReq(HostDatabaseService.Target target, String operation) {}

    public record BackupListReq(HostDatabaseService.Target target, String database) {}

    public record BackupRestoreReq(HostDatabaseService.Target target, String file, String database, String filterDatabase) {}

    public record BackupDeleteReq(HostDatabaseService.Target target, String file, String filterDatabase) {}

    public record RedisCmdReq(HostDatabaseService.Target target, String command) {}

    public record TablesReq(HostDatabaseService.Target target, String database) {}

    public record QueryReq(HostDatabaseService.Target target, String database, String sql) {}

    @PostMapping("/overview")
    public ApiResponse<HostDatabaseService.OverviewResult> overview(@PathVariable Long hostId,
                                                                    @RequestBody TargetReq body,
                                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.overview(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/status")
    public ApiResponse<Map<String, Object>> status(@PathVariable Long hostId,
                                                   @RequestBody TargetReq body,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.status(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/load")
    public ApiResponse<HostDatabaseService.LoadSample> load(@PathVariable Long hostId,
                                                           @RequestBody TargetReq body,
                                                           HttpServletRequest req) {
        return ApiResponse.ok(service.load(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/database-loads")
    public ApiResponse<HostDatabaseService.DatabaseSamples> databaseLoads(@PathVariable Long hostId,
            @RequestBody TargetReq body, HttpServletRequest req) {
        return ApiResponse.ok(service.databaseLoads(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/variables")
    public ApiResponse<Map<String, String>> variables(@PathVariable Long hostId,
                                                      @RequestBody TargetReq body,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(service.variables(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/variables/save")
    public ApiResponse<Map<String, Object>> saveVariables(@PathVariable Long hostId,
                                                          @RequestBody VariablesSaveReq body,
                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.updateVariables(hostId, body.target(), body.variables(),
            Boolean.TRUE.equals(body.restart()), operator(req).getUsername()));
    }

    @PostMapping("/config")
    public ApiResponse<HostDatabaseService.ConfigResult> readConfig(@PathVariable Long hostId,
                                                                    @RequestBody TargetReq body,
                                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.readConfig(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/config/save")
    public ApiResponse<Map<String, Object>> saveConfig(@PathVariable Long hostId,
                                                       @RequestBody ConfigSaveReq body,
                                                       HttpServletRequest req) {
        return ApiResponse.ok(service.saveConfig(hostId, body.target(), body.content(), body.revision(),
            Boolean.TRUE.equals(body.restart()), operator(req).getUsername()));
    }

    @PostMapping("/logs")
    public ApiResponse<HostDatabaseService.LogsResult> logs(@PathVariable Long hostId,
                                                            @RequestBody LogsReq body,
                                                            HttpServletRequest req) {
        return ApiResponse.ok(service.logs(hostId, body.target(),
            body.tail() == null ? 100 : body.tail(),
            Boolean.TRUE.equals(body.timestamps()), operator(req).getUsername()));
    }

    @PostMapping("/slow-logs")
    public ApiResponse<HostDatabaseService.SlowLogsResult> slowLogs(@PathVariable Long hostId,
                                                                    @RequestBody LogsReq body,
                                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.slowLogs(hostId, body.target(),
            body.tail() == null ? 200 : body.tail(), operator(req).getUsername()));
    }

    @PostMapping("/users")
    public ApiResponse<List<HostDatabaseService.UserItem>> users(@PathVariable Long hostId,
                                                                 @RequestBody TargetReq body,
                                                                 HttpServletRequest req) {
        return ApiResponse.ok(service.users(hostId, body.target(), operator(req).getUsername()));
    }

    @PostMapping("/users/create")
    public ApiResponse<List<HostDatabaseService.UserItem>> createUser(@PathVariable Long hostId,
                                                                      @RequestBody CreateUserReq body,
                                                                      HttpServletRequest req) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("user", body.user());
        p.put("host", body.host());
        p.put("password", body.password());
        p.put("databases", body.databases() == null ? List.of() : body.databases());
        p.put("privilege", body.privilege() == null ? "ALL PRIVILEGES" : body.privilege());
        return ApiResponse.ok(service.createUser(hostId, body.target(), p, operator(req).getUsername()));
    }

    @PostMapping("/users/update")
    public ApiResponse<List<HostDatabaseService.UserItem>> updateUser(@PathVariable Long hostId,
                                                                      @RequestBody UpdateUserReq body,
                                                                      HttpServletRequest req) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("user", body.user());
        p.put("host", body.host());
        if (body.password() != null) p.put("password", body.password());
        if (body.databases() != null) p.put("databases", body.databases());
        return ApiResponse.ok(service.updateUser(hostId, body.target(), p, operator(req).getUsername()));
    }

    @PostMapping("/users/drop")
    public ApiResponse<List<HostDatabaseService.UserItem>> dropUser(@PathVariable Long hostId,
                                                                    @RequestBody DropUserReq body,
                                                                    HttpServletRequest req) {
        return ApiResponse.ok(service.dropUser(hostId, body.target(), body.user(), body.host(),
            operator(req).getUsername()));
    }

    @PostMapping("/grants/add")
    public ApiResponse<Void> addGrant(@PathVariable Long hostId,
                                      @RequestBody GrantReq body,
                                      HttpServletRequest req) {
        service.changeGrant(hostId, body.target(), body.user(), body.host(), body.database(),
            false, operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/grants/revoke")
    public ApiResponse<Void> revokeGrant(@PathVariable Long hostId,
                                         @RequestBody GrantReq body,
                                         HttpServletRequest req) {
        service.changeGrant(hostId, body.target(), body.user(), body.host(), body.database(),
            true, operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/databases/create")
    public ApiResponse<Void> createDatabase(@PathVariable Long hostId,
                                            @RequestBody CreateDbReq body,
                                            HttpServletRequest req) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", body.name());
        p.put("charset", body.charset());
        p.put("collation", body.collation());
        p.put("userMode", body.userMode());
        p.put("username", body.username());
        p.put("host", body.host());
        p.put("password", body.password());
        p.put("description", body.description());
        service.createDatabase(hostId, body.target(), p, operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/databases/drop")
    public ApiResponse<Void> dropDatabase(@PathVariable Long hostId,
                                          @RequestBody DropDbReq body,
                                          HttpServletRequest req) {
        service.dropDatabase(hostId, body.target(), body.name(), operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/databases/description")
    public ApiResponse<String> updateDescription(@PathVariable Long hostId,
                                                 @RequestBody DescReq body,
                                                 HttpServletRequest req) {
        return ApiResponse.ok(service.updateDescription(hostId, body.target(), body.name(),
            body.description(), operator(req).getUsername()));
    }

    @PostMapping("/remote-access")
    public ApiResponse<Map<String, Boolean>> remoteAccess(@PathVariable Long hostId,
                                                          @RequestBody RemoteAccessReq body,
                                                          HttpServletRequest req) {
        boolean res = service.setRemoteAccess(hostId, body.target(), body.enable(),
            body.password(), operator(req).getUsername());
        return ApiResponse.ok(Map.of("remoteAccess", res));
    }

    @PostMapping("/root-password")
    public ApiResponse<Void> rootPassword(@PathVariable Long hostId,
                                          @RequestBody RootPasswordReq body,
                                          HttpServletRequest req) {
        service.changeRootPassword(hostId, body.target(), body.password(), operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/service")
    public ApiResponse<HostDatabaseService.ServiceControlResult> serviceControl(@PathVariable Long hostId,
                                                                                @RequestBody ServiceActionReq body,
                                                                                HttpServletRequest req) {
        return ApiResponse.ok(service.controlService(hostId, body.target(), body.operation(),
            operator(req).getUsername()));
    }

    @PostMapping("/backups")
    public ApiResponse<List<HostDatabaseService.BackupItem>> backups(@PathVariable Long hostId,
                                                                     @RequestBody BackupListReq body,
                                                                     HttpServletRequest req) {
        return ApiResponse.ok(service.listBackups(hostId, body.target(), body.database(),
            operator(req).getUsername()));
    }

    @PostMapping("/backups/create")
    public ApiResponse<List<HostDatabaseService.BackupItem>> createBackup(@PathVariable Long hostId,
                                                                          @RequestBody BackupListReq body,
                                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.createBackup(hostId, body.target(), body.database(),
            operator(req).getUsername()));
    }

    @PostMapping("/backups/restore")
    public ApiResponse<List<HostDatabaseService.BackupItem>> restoreBackup(@PathVariable Long hostId,
                                                                           @RequestBody BackupRestoreReq body,
                                                                           HttpServletRequest req) {
        return ApiResponse.ok(service.restoreBackup(hostId, body.target(), body.file(), body.database(),
            body.filterDatabase(), operator(req).getUsername()));
    }

    @PostMapping("/backups/delete")
    public ApiResponse<List<HostDatabaseService.BackupItem>> deleteBackup(@PathVariable Long hostId,
                                                                          @RequestBody BackupDeleteReq body,
                                                                          HttpServletRequest req) {
        return ApiResponse.ok(service.deleteBackup(hostId, body.target(), body.file(),
            body.filterDatabase(), operator(req).getUsername()));
    }

    @PostMapping("/redis-exec")
    public ApiResponse<Map<String, String>> redisExec(@PathVariable Long hostId,
                                                      @RequestBody RedisCmdReq body,
                                                      HttpServletRequest req) {
        return ApiResponse.ok(Map.of("output", service.redisExec(hostId, body.target(), body.command(),
            operator(req).getUsername())));
    }

    @PostMapping("/tables")
    public ApiResponse<List<String>> tables(@PathVariable Long hostId,
                                            @RequestBody TablesReq body,
                                            HttpServletRequest req) {
        return ApiResponse.ok(service.tables(hostId, body.target(), body.database(), operator(req).getUsername()));
    }

    @PostMapping("/query")
    public ApiResponse<DatabaseQueryService.QueryResult> query(@PathVariable Long hostId,
                                                               @RequestBody QueryReq body,
                                                               HttpServletRequest req) {
        return ApiResponse.ok(service.readonlyQuery(hostId, body.target(), body.database(), body.sql(),
            operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
