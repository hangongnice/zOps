package com.aiops.version;

import com.aiops.common.ApiResponse;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/hosts/{hostId}/file-versions")
public class FileVersionController {
    private final FileVersionService service;
    public FileVersionController(FileVersionService service) { this.service = service; }
    public record Create(String note) {}
    public record Restore(String confirmation) {}
    @GetMapping public ApiResponse<FileVersionService.State> state(@PathVariable Long hostId, HttpServletRequest request) {
        return ApiResponse.ok(service.state(hostId, operator(request)));
    }
    @PutMapping("/policy") public ApiResponse<FileVersionService.State> configure(@PathVariable Long hostId, @RequestBody FileVersionService.Policy policy, HttpServletRequest request) {
        return ApiResponse.ok(service.configure(hostId, operator(request), policy));
    }
    @PostMapping public ApiResponse<FileVersionService.Version> create(@PathVariable Long hostId, @RequestBody Create input, HttpServletRequest request) {
        return ApiResponse.ok(service.create(hostId, operator(request), input.note()));
    }
    @PostMapping("/{id}/restore") public ApiResponse<FileVersionService.Version> restore(@PathVariable Long hostId, @PathVariable String id, @RequestBody Restore input, HttpServletRequest request) {
        var restored = service.restore(hostId, operator(request), id, input.confirmation());
        return new ApiResponse<>(0, restored.auditPending() ? "文件已恢复，恢复审计待补记" : "ok", restored.version());
    }
    @PostMapping("/restore-operations/{id}/retry-audit") public ApiResponse<Void> retryRestoreAudit(@PathVariable Long hostId, @PathVariable String id, HttpServletRequest request) {
        service.retryRestoreAudit(hostId, operator(request), id);
        return ApiResponse.ok(null);
    }
    @PostMapping("/restore-operations/{id}/acknowledge") public ApiResponse<Void> acknowledgeInterrupted(@PathVariable Long hostId, @PathVariable String id, HttpServletRequest request) {
        service.acknowledgeInterruptedRestore(hostId, operator(request), id);
        return ApiResponse.ok(null);
    }
    @DeleteMapping("/{id}") public ApiResponse<Void> delete(@PathVariable Long hostId, @PathVariable String id, HttpServletRequest request) {
        service.delete(hostId, operator(request), id);
        return ApiResponse.ok(null);
    }
    @GetMapping("/{id}/export") public ResponseEntity<byte[]> export(@PathVariable Long hostId, @PathVariable String id, HttpServletRequest request) {
        byte[] body = service.export(hostId, operator(request), id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"file-version-" + id + ".zip\"").body(body);
    }
    private static String operator(HttpServletRequest request) {
        String username = (String) request.getAttribute(AuthInterceptor.ATTR_USERNAME);
        if (username == null) throw new com.aiops.common.BizException(401, "请先登录");
        return username;
    }
}
