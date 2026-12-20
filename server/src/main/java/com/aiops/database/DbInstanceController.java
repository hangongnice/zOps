package com.aiops.database;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 数据库实例登记与只读查询接口。 */
@RestController
@RequestMapping("/api/db-instances")
public class DbInstanceController {

    private final DbInstanceService service;
    private final DatabaseQueryService queryService;
    private final UserRepositories.UserRepo userRepo;

    public DbInstanceController(DbInstanceService service, DatabaseQueryService queryService,
                                UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.queryService = queryService;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<List<DbInstanceService.View>> list(HttpServletRequest req) {
        return ApiResponse.ok(service.list(operator(req).getUsername()));
    }

    @PostMapping
    public ApiResponse<DbInstanceService.View> create(
        @Valid @RequestBody DbInstanceService.Request body, HttpServletRequest req) {
        return ApiResponse.ok(service.create(body, operator(req).getUsername()));
    }

    @PutMapping("/{id}")
    public ApiResponse<DbInstanceService.View> update(
        @PathVariable Long id, @Valid @RequestBody DbInstanceService.Request body,
        HttpServletRequest req) {
        return ApiResponse.ok(service.update(id, body, operator(req).getUsername()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        service.delete(id, operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/test")
    public ApiResponse<TestView> test(@PathVariable Long id, HttpServletRequest req) {
        long ms = queryService.test(id, operator(req).getUsername());
        return ApiResponse.ok(new TestView(true, ms));
    }

    @GetMapping("/{id}/databases")
    public ApiResponse<List<String>> databases(@PathVariable Long id, HttpServletRequest req) {
        return ApiResponse.ok(queryService.databases(id, operator(req).getUsername()));
    }

    @GetMapping("/{id}/databases/summary")
    public ApiResponse<List<DatabaseQueryService.DbSummary>> databaseSummary(
        @PathVariable Long id, HttpServletRequest req) {
        return ApiResponse.ok(queryService.summaries(id, operator(req).getUsername()));
    }

    @PostMapping("/{id}/databases")
    public ApiResponse<Void> createDatabase(@PathVariable Long id,
                                            @Valid @RequestBody CreateDatabaseRequest body,
                                            HttpServletRequest req) {
        queryService.createDatabase(id, operator(req).getUsername(), body.name(), body.charset());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}/databases/{name}")
    public ApiResponse<Void> dropDatabase(@PathVariable Long id,
                                          @PathVariable String name,
                                          HttpServletRequest req) {
        queryService.dropDatabase(id, operator(req).getUsername(), name);
        return ApiResponse.ok(null);
    }

    public record CreateDatabaseRequest(
        @jakarta.validation.constraints.NotBlank(message = "库名不能为空")
        @Size(max = 64, message = "库名最长 64 字符") String name,
        @Size(max = 16, message = "字符集名过长") String charset) {
    }

    @GetMapping("/{id}/tables")
    public ApiResponse<List<String>> tables(@PathVariable Long id,
                                            @RequestParam String database,
                                            HttpServletRequest req) {
        return ApiResponse.ok(queryService.tables(id, database, operator(req).getUsername()));
    }

    @PostMapping("/{id}/query")
    public ApiResponse<DatabaseQueryService.QueryResult> query(@PathVariable Long id,
                                                               @Valid @RequestBody QueryRequest body,
                                                               HttpServletRequest req) {
        return ApiResponse.ok(queryService.query(id, body.database(), body.sql(),
            operator(req).getUsername()));
    }

    public record TestView(boolean ok, long tookMs) {
    }

    public record QueryRequest(
        @Size(max = 64, message = "库名最长 64 字符") String database,
        @jakarta.validation.constraints.NotBlank(message = "SQL 不能为空")
        @Size(max = 4000, message = "SQL 过长（上限 4000 字符）") String sql) {
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
