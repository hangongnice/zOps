package com.aiops.database;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 数据库运维操作：账号、备份、启停。 */
@RestController
@RequestMapping("/api/db-instances/{id}/admin")
public class DatabaseAdminController {

    private final DatabaseAdminService admin;
    private final UserRepositories.UserRepo userRepo;
    private final HostDatabaseService hostDatabases;

    public DatabaseAdminController(DatabaseAdminService admin, UserRepositories.UserRepo userRepo,
                                   HostDatabaseService hostDatabases) {
        this.admin = admin;
        this.userRepo = userRepo;
        this.hostDatabases = hostDatabases;
    }

    public record CreateUserRequest(
        @NotBlank @Size(max = 32) String user,
        @Size(max = 64) String host,
        @NotBlank @Size(min = 4, max = 128) String password,
        @NotBlank @Size(max = 64) String database,
        @Size(max = 32) String privilege) {
    }

    public record BackupRequest(@NotBlank @Size(max = 64) String database) {
    }

    public record RestoreRequest(
        @NotBlank @Size(max = 120) String file,
        @NotBlank @Size(max = 64) String database) {
    }

    @GetMapping("/overview")
    public ApiResponse<DatabaseAdminService.Overview> overview(@PathVariable Long id,
                                                              HttpServletRequest req) {
        return ApiResponse.ok(admin.overview(id, operator(req).getUsername()));
    }

    public record DescriptionRequest(
        @NotBlank @Size(max = 64) String name,
        @Size(max = 255) String description) {
    }

    @PostMapping("/description")
    public ApiResponse<String> updateDescription(@PathVariable Long id,
                                                 @RequestBody DescriptionRequest body,
                                                 HttpServletRequest req) {
        return ApiResponse.ok(admin.updateDescription(id, operator(req).getUsername(),
            body.name(), body.description()));
    }

    @GetMapping("/users")
    public ApiResponse<List<DatabaseAdminService.DbUser>> users(@PathVariable Long id,
                                                               HttpServletRequest req) {
        return ApiResponse.ok(admin.users(id, operator(req).getUsername()));
    }

    @PostMapping("/users")
    public ApiResponse<List<DatabaseAdminService.DbUser>> createUser(
        @PathVariable Long id, @RequestBody CreateUserRequest body, HttpServletRequest req) {
        return ApiResponse.ok(admin.createUser(id, operator(req).getUsername(), body.user(),
            body.host(), body.password(), body.database(), body.privilege()));
    }

    @DeleteMapping("/users")
    public ApiResponse<List<DatabaseAdminService.DbUser>> dropUser(@PathVariable Long id,
                                                                   @RequestParam String user,
                                                                   @RequestParam String host,
                                                                   HttpServletRequest req) {
        return ApiResponse.ok(admin.dropUser(id, operator(req).getUsername(), user, host));
    }

    @GetMapping("/backups")
    public ApiResponse<List<HostDatabaseService.BackupItem>> backups(@PathVariable Long id,
                                                                      HttpServletRequest req) {
        return ApiResponse.ok(hostDatabases.registeredBackup(id, operator(req).getUsername(), "backups_list", "", ""));
    }

    @PostMapping("/backups")
    public ApiResponse<List<HostDatabaseService.BackupItem>> backup(
        @PathVariable Long id, @RequestBody BackupRequest body, HttpServletRequest req) {
        return ApiResponse.ok(hostDatabases.registeredBackup(id, operator(req).getUsername(), "backup_create", body.database(), ""));
    }

    @PostMapping("/backups/restore")
    public ApiResponse<List<HostDatabaseService.BackupItem>> restore(
        @PathVariable Long id, @RequestBody RestoreRequest body, HttpServletRequest req) {
        return ApiResponse.ok(hostDatabases.registeredBackup(id, operator(req).getUsername(), "backup_restore", body.database(), body.file()));
    }

    @DeleteMapping("/backups")
    public ApiResponse<List<HostDatabaseService.BackupItem>> deleteBackup(
        @PathVariable Long id, @RequestParam String file, HttpServletRequest req) {
        return ApiResponse.ok(hostDatabases.registeredBackup(id, operator(req).getUsername(), "backup_delete", "", file));
    }

    @GetMapping("/service")
    public ApiResponse<DatabaseAdminService.ServiceState> service(@PathVariable Long id,
                                                                 HttpServletRequest req) {
        return ApiResponse.ok(admin.service(id, operator(req).getUsername()));
    }

    @PostMapping("/service/{action}")
    public ApiResponse<DatabaseAdminService.ServiceState> control(@PathVariable Long id,
                                                                 @PathVariable String action,
                                                                 HttpServletRequest req) {
        return ApiResponse.ok(admin.control(id, operator(req).getUsername(), action));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
