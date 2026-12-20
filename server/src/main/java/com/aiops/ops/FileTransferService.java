package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.upload.UploadService;
import com.aiops.upload.UploadSession;
import com.aiops.upload.UploadSessionRepo;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** 文件管理的大文件上传：分片在应用服务器收齐后，再流式送到目标主机。 */
@Service
public class FileTransferService {
    private final HostService hostService;
    private final SshExecutor ssh;
    private final RemoteFileAccess access;
    private final AuditQueryService audit;
    private final UploadService uploads;
    private final UploadSessionRepo sessions;
    private final UserRepositories.UserRepo userRepo;

    public FileTransferService(HostService hostService, SshExecutor ssh,
                               RemoteFileAccess access, AuditQueryService audit,
                               UploadService uploads, UploadSessionRepo sessions,
                               UserRepositories.UserRepo userRepo) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.access = access;
        this.audit = audit;
        this.uploads = uploads;
        this.sessions = sessions;
        this.userRepo = userRepo;
    }

    /** 与旧上传接口同一套校验：能力开关、账号开关、文件权限、主机归属、部署授权、路径。 */
    public Host checkTarget(SysUser user, Long hostId, String remotePath) {
        access.requireEnabled(user);
        access.requireFilePerm(user, "upload", "上传");
        Host host = access.requireHostAccess(user, hostId);
        RemotePathPolicy.uploadTarget(remotePath);
        return host;
    }

    /**
     * 分片合并完成后调用：把合并文件流式送到目标主机。
     * 传输可能是几十 GB 级耗时，不能放在事务里，也不要把整个文件读进内存。
     */
    public void finishUpload(UploadSession s, Path merged) {
        SysUser user = userRepo.findById(s.getOwnerId())
            .orElseThrow(() -> new BizException(401, "上传人账号不存在"));
        Host host = checkTarget(user, s.getTargetHostId(), s.getRemotePath());
        String password = hostService.decryptPassword(host);
        if (password == null) {
            throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        }
        String command = "[文件上传] -> " + s.getRemotePath() + "（" + s.getFileSize() + " 字节）";
        try (InputStream in = Files.newInputStream(merged)) {
            ssh.uploadFile(host, password, s.getRemotePath(), in, s.getFileSize());
            audit.recordForHost(host, user.getUsername(), command,
                CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
            s.setStatus(UploadSession.STATUS_DONE);
            sessions.save(s);
        } catch (IOException e) {
            s.setStatus(UploadSession.STATUS_FAILED);
            sessions.save(s);
            throw new BizException(500, "读取合并文件失败：" + e.getMessage());
        } catch (RuntimeException e) {
            audit.recordForHost(host, user.getUsername(), command,
                CommandAudit.SOURCE_MANUAL, false, e.getMessage(), null, null, null, 0);
            s.setStatus(UploadSession.STATUS_FAILED);
            sessions.save(s);
            throw new BizException(500, "传输到目标主机失败：" + e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(merged);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响已完成的传输
            }
            uploads.deleteChunks(s.getId());
        }
    }
}
