package com.aiops.attachment;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/attachments")
public class AttachmentController {
    private final AttachmentService attachments;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Value("${aiops.upload.owner-quota-bytes:10737418240}")
    private long quotaBytes;

    public AttachmentController(AttachmentService attachments,
                                com.aiops.repo.UserRepositories.UserRepo userRepo) {
        this.attachments = attachments;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") int page, HttpServletRequest req) {
        SysUser user = requireUser(req);
        var result = attachments.list(user.getId(), page);
        return ApiResponse.ok(Map.of("items", result.getContent().stream().map(this::summary).toList(),
            "total", result.getTotalElements(), "usedBytes", attachments.usedBytes(user.getId()), "quotaBytes", quotaBytes));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id, HttpServletRequest req) {
        attachments.delete(requireUser(req).getId(), id);
        return ApiResponse.ok(null);
    }

    @org.springframework.web.bind.annotation.PostMapping("/{id}/retry")
    public ApiResponse<Void> retry(@PathVariable long id, HttpServletRequest req) {
        attachments.retry(requireUser(req).getId(), id);
        return ApiResponse.ok(null);
    }

    private Map<String, Object> summary(AgentAttachment a) {
        return Map.of("id", a.getId(), "fileName", a.getFileName(), "size", a.getSize(), "parseStatus", a.getParseStatus(),
            "pageCount", a.getPageCount(), "charCount", a.getCharCount(), "createdAt", a.getCreatedAt(), "bound", a.getSessionId() != null);
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> meta(@PathVariable Long id, HttpServletRequest req) {
        SysUser user = requireUser(req);
        AgentAttachment a = attachments.owned(user.getId(), id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("fileName", a.getFileName());
        m.put("contentType", a.getContentType());
        m.put("size", a.getSize());
        m.put("parseStatus", a.getParseStatus());
        m.put("charCount", a.getCharCount());
        m.put("pageCount", a.getPageCount());
        m.put("createdAt", a.getCreatedAt());
        return ApiResponse.ok(m);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long id, HttpServletRequest req) {
        SysUser user = requireUser(req);
        AgentAttachment a = attachments.owned(user.getId(), id);
        if (a.getStoredPath() == null) {
            throw new BizException(404, "附件原文件不存在");
        }
        String encoded = URLEncoder.encode(a.getFileName(), StandardCharsets.UTF_8)
            .replace("+", "%20");
        Resource body = new FileSystemResource(Paths.get(a.getStoredPath()));
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .body(body);
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
