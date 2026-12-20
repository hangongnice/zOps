package com.aiops.upload;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一次分片上传会话（数据库表 upload_session）。 */
@Entity
@Table(name = "upload_session")
public class UploadSession {
    public static final String PURPOSE_ATTACHMENT = "ATTACHMENT";
    public static final String PURPOSE_FILE_TRANSFER = "FILE_TRANSFER";
    public static final String PURPOSE_RELEASE = "RELEASE";
    public static final String STATUS_UPLOADING = "UPLOADING";
    public static final String STATUS_MERGING = "MERGING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    @Getter @Setter
    @Id
    @Column(length = 36)
    private String id;

    @Getter @Setter
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Getter @Setter
    @Column(nullable = false, length = 24)
    private String purpose;

    @Getter @Setter
    @Column(name = "file_name", nullable = false, length = 200)
    private String fileName;

    @Getter @Setter
    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Getter @Setter
    @Column(name = "chunk_size", nullable = false)
    private long chunkSize;

    @Getter @Setter
    @Column(name = "total_chunks", nullable = false)
    private int totalChunks;

    /** 已收分片序号，逗号分隔。单文件最多 1600 片。 */
    @Getter
    @Column(name = "received_bitmap", nullable = false, length = 8000)
    private String receivedBitmap = "";

    @Getter
    @Column(name = "content_hash", length = 64)
    private String contentHash;

    @Getter
    @Column(name = "result_json", columnDefinition = "MEDIUMTEXT")
    private String resultJson;

    public void setContentHash(String hash) { contentHash = hash; }
    public void setResultJson(String json) { resultJson = json; }

    @Getter @Setter
    @Column(name = "target_host_id")
    private Long targetHostId;

    @Getter @Setter
    @Column(name = "remote_path", length = 1024)
    private String remotePath;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_UPLOADING;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter @Setter
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    public void setReceivedBitmap(String receivedBitmap) {
        this.receivedBitmap = receivedBitmap == null ? "" : receivedBitmap;
    }
}
