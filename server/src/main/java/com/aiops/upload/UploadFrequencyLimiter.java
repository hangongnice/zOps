package com.aiops.upload;

import com.aiops.common.BizException;
import com.aiops.security.DistributedRateLimiter;
import com.aiops.security.DistributedRateLimiter.Window;
import com.aiops.security.InMemoryRateLimiter;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/** 按账号计整次上传；分片、续传查询、完成请求不占次数。 */
@Component
public class UploadFrequencyLimiter {
    private final Window minute;
    private final Window hour;
    private DistributedRateLimiter limiter = new InMemoryRateLimiter(128, 4096, 0);

    public UploadFrequencyLimiter(@Value("${aiops.upload.rate-per-minute:10}") int minuteLimit,
                                  @Value("${aiops.upload.rate-per-hour:60}") int hourLimit) {
        if (minuteLimit <= 0 || hourLimit < minuteLimit) throw new IllegalArgumentException("上传速率配置无效");
        this.minute = new Window(60_000, minuteLimit);
        this.hour = new Window(3_600_000, hourLimit);
    }

    @Autowired(required = false)
    public void setRateLimiter(DistributedRateLimiter limiter) {
        this.limiter = limiter;
    }

    public void check(long ownerId) { check(ownerId, System.currentTimeMillis()); }
    void check(long ownerId, long now) {
        if (!limiter.tryAcquire("upload:" + ownerId, now, minute, hour)) {
            throw new BizException(429,
                "上传过于频繁，请稍后再试（每分钟最多" + minute.limit() + "次，每小时最多" + hour.limit() + "次）");
        }
    }
}
