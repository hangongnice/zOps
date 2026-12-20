package com.aiops.upload;

import com.aiops.ops.DownloadCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/** 每小时清理过期上传会话与下载缓存，避免临时目录无限增长。 */
@Component
public class UploadCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(UploadCleanupJob.class);

    private final UploadSessionRepo repo;
    private final UploadService uploads;
    private final DownloadCacheService downloads;

    public UploadCleanupJob(UploadSessionRepo repo, UploadService uploads,
                            DownloadCacheService downloads) {
        this.repo = repo;
        this.uploads = uploads;
        this.downloads = downloads;
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 60_000L)
    public void clean() {
        List<UploadSession> expired = repo.findByStatusNotInAndExpiresAtBefore(
            List.of(UploadSession.STATUS_EXPIRED, UploadSession.STATUS_DONE), Instant.now(), org.springframework.data.domain.PageRequest.of(0, 100,
                org.springframework.data.domain.Sort.by("updatedAt", "id"))).getContent();
        int removed = 0;
        for (UploadSession s : expired) {
            try {
                uploads.abortInternal(s);
                removed++;
            } catch (RuntimeException e) {
                log.warn("上传临时文件清理失败，将在下一轮重试：{}", s.getId(), e);
            }
        }
        downloads.cleanup();
        repo.deleteByStatusAndExpiresAtBefore(UploadSession.STATUS_DONE, Instant.now().minusSeconds(7 * 86400L));
        repo.deleteByStatusAndExpiresAtBefore(UploadSession.STATUS_EXPIRED, Instant.now().minusSeconds(7 * 86400L));
        if (removed > 0) {
            log.info("清理过期上传会话 {} 个", removed);
        }
    }
}
