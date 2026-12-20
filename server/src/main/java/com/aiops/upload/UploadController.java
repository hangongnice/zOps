package com.aiops.upload;

import com.aiops.attachment.AgentAttachment;
import com.aiops.attachment.AttachmentService;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** 通用分片上传入口：对话附件与文件管理共用。 */
@RestController
@RequestMapping("/api/upload")
public class UploadController {
    private final UploadService uploads;
    private final AttachmentService attachments;
    private final com.aiops.ops.FileTransferService fileTransfers;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.release.ReleaseService releases;

    public UploadController(UploadService uploads, AttachmentService attachments,
                            com.aiops.ops.FileTransferService fileTransfers,
                            com.aiops.repo.UserRepositories.UserRepo userRepo) {
        this.uploads = uploads;
        this.attachments = attachments;
        this.fileTransfers = fileTransfers;
        this.userRepo = userRepo;
    }

    @PostMapping("/init")
    public ApiResponse<Map<String, Object>> init(@RequestBody InitRequest req,
                                                 HttpServletRequest http) {
        SysUser user = requireUser(http);
        // 文件管理在 init 阶段就校验目标与权限，避免传完 10GB 才发现没权限
        if (UploadSession.PURPOSE_FILE_TRANSFER.equals(req.purpose())) {
            fileTransfers.checkTarget(user, req.targetHostId(), req.remotePath());
        }
        if (UploadSession.PURPOSE_RELEASE.equals(req.purpose())) {
            releases.checkUpload(user, req.targetHostId(), req.remotePath(), req.fileName());
        }
        UploadSession s = uploads.init(user.getId(), req.purpose(), req.fileName(),
            req.fileSize(), req.targetHostId(), req.remotePath(), req.contentHash());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uploadId", s.getId());
        m.put("chunkSize", s.getChunkSize());
        m.put("totalChunks", s.getTotalChunks());
        m.put("received", uploads.received(user.getId(), s.getId()));
        return ApiResponse.ok(m);
    }

    @PutMapping("/{uploadId}/chunk/{index}")
    public ApiResponse<Void> chunk(@PathVariable String uploadId, @PathVariable int index,
                                   HttpServletRequest http) throws IOException {
        SysUser user = requireUser(http);
        long size = http.getContentLengthLong();
        if (size < 0) {
            throw new BizException(400, "缺少分片长度");
        }
        uploads.putChunk(user.getId(), uploadId, index, http.getInputStream(), size);
        return ApiResponse.ok(null);
    }

    @GetMapping("/{uploadId}")
    public ApiResponse<Map<String, Object>> status(@PathVariable String uploadId,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        UploadSession s = uploads.owned(user.getId(), uploadId);
        Map<String, Object> m = new LinkedHashMap<>();
        if (UploadSession.STATUS_DONE.equals(s.getStatus()) && UploadSession.PURPOSE_ATTACHMENT.equals(s.getPurpose())
                && attachments.byUpload(user.getId(), uploadId) == null) throw new BizException(410, "附件已经删除");
        m.put("status", s.getStatus());
        m.put("received", uploads.received(user.getId(), uploadId));
        m.put("totalChunks", s.getTotalChunks());
        m.put("chunkSize", s.getChunkSize());
        m.put("fileName", s.getFileName());
        m.put("fileSize", s.getFileSize());
        m.put("result", uploads.result(s));
        return ApiResponse.ok(m);
    }

    @PostMapping("/{uploadId}/complete")
    public ApiResponse<Map<String, Object>> complete(@PathVariable String uploadId,
                                                     HttpServletRequest http) {
        SysUser user = requireUser(http);
        return uploads.withUploadLock(uploadId, () -> completeLocked(uploadId, user));
    }

    private ApiResponse<Map<String, Object>> completeLocked(String uploadId, SysUser user) {
        UploadSession s = uploads.owned(user.getId(), uploadId);
        Map<String, Object> previous = uploads.result(s);
        if (UploadSession.STATUS_DONE.equals(s.getStatus()) && UploadSession.PURPOSE_ATTACHMENT.equals(s.getPurpose())
                && attachments.byUpload(user.getId(), uploadId) == null) throw new BizException(410, "附件已经删除");
        if (previous != null && UploadSession.STATUS_DONE.equals(s.getStatus())) return ApiResponse.ok(previous);
        if (UploadSession.PURPOSE_RELEASE.equals(s.getPurpose()) && releases.uploaded(uploadId)) {
            Map<String, Object> result = Map.of("packageId", uploadId);
            uploads.saveResult(user.getId(), uploadId, result);
            return ApiResponse.ok(result);
        }
        if (UploadSession.PURPOSE_ATTACHMENT.equals(s.getPurpose())) {
            AgentAttachment recovered = attachments.byUpload(user.getId(), uploadId);
            if (recovered != null) {
                Map<String, Object> result = attachmentResult(recovered);
                uploads.saveResult(user.getId(), uploadId, result);
                return ApiResponse.ok(result);
            }
        } else if (UploadSession.STATUS_DONE.equals(s.getStatus())) {
            Map<String, Object> result = Map.of("path", s.getRemotePath());
            uploads.saveResult(user.getId(), uploadId, result);
            return ApiResponse.ok(result);
        }
        Path merged = uploads.complete(user.getId(), uploadId);
        try {
            if (UploadSession.PURPOSE_RELEASE.equals(s.getPurpose())) {
                var result = releases.completeUpload(user, s, merged);
                uploads.saveResult(user.getId(), uploadId, result);
                return ApiResponse.ok(result);
            }
            if (!UploadSession.PURPOSE_ATTACHMENT.equals(s.getPurpose())) {
                fileTransfers.finishUpload(s, merged);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("path", s.getRemotePath());
                uploads.saveResult(user.getId(), uploadId, m);
                return ApiResponse.ok(m);
            }
            AgentAttachment a = attachments.completeAttachment(user.getId(), merged, s);
            uploads.deleteChunks(s.getId());
            Map<String, Object> m = attachmentResult(a);
            uploads.saveResult(user.getId(), uploadId, m);
            return ApiResponse.ok(m);
        } catch (RuntimeException e) {
            uploads.finish(user.getId(), uploadId, false);
            throw e;
        } finally {
            uploads.deleteChunks(uploadId);
            try { java.nio.file.Files.deleteIfExists(merged); }
            catch (IOException e) { /* 定时清理会重试 */ }
        }
    }

    private Map<String, Object> attachmentResult(AgentAttachment a) {
        return Map.of("attachmentId", a.getId(), "parseStatus", a.getParseStatus(),
            "pageCount", a.getPageCount(), "charCount", a.getCharCount());
    }

    @DeleteMapping("/{uploadId}")
    public ApiResponse<Void> abort(@PathVariable String uploadId, HttpServletRequest http) {
        SysUser user = requireUser(http);
        uploads.abort(user.getId(), uploadId);
        return ApiResponse.ok(null);
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public record InitRequest(String purpose, String fileName, long fileSize,
                              Long targetHostId, String remotePath, String contentHash) {
        public InitRequest(String purpose, String fileName, long fileSize, Long targetHostId, String remotePath) {
            this(purpose, fileName, fileSize, targetHostId, remotePath, null);
        }
    }
}
