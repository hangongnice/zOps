package com.aiops.upload;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 分片上传配置。大小单位是字节。 */
@ConfigurationProperties(prefix = "aiops.upload")
public class UploadProperties {
    @Getter @Setter
    private long chunkSize = 8L * 1024 * 1024;
    @Getter @Setter
    private long maxAttachmentBytes = 1024L * 1024 * 1024;
    @Getter @Setter
    private long maxTransferBytes = 10L * 1024 * 1024 * 1024;
    @Getter @Setter
    private int sessionTtlHours = 24;
}
