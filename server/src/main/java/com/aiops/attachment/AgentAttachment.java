package com.aiops.attachment;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 对话附件元数据（数据库表 agent_attachment）。原文件与解析文本都落在 uploads 目录。 */
@Entity
@Table(name = "agent_attachment")
public class AgentAttachment {
    public static final String PARSE_STAGING = "STAGING";
    @Getter
    @jakarta.persistence.Column(name = "upload_id", length = 36, unique = true)
    private String uploadId;
    public void setUploadId(String value) { uploadId = value; }
    public static final String PARSE_OK = "OK";
    public static final String PARSE_PARSING = "PARSING";
    public static final String PARSE_UNSUPPORTED = "UNSUPPORTED";
    public static final String PARSE_FAILED = "FAILED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Getter @Setter
    @Column(name = "session_id")
    private Long sessionId;

    @Getter @Setter
    @Column(name = "file_name", nullable = false, length = 200)
    private String fileName;

    @Getter @Setter
    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;

    @Getter @Setter
    @Column(name = "size", nullable = false)
    private long size;

    @Getter @Setter
    @Column(length = 64)
    private String sha256;

    @Getter @Setter
    @Column(name = "stored_path", nullable = false, length = 1024)
    private String storedPath;

    @Getter @Setter
    @Column(name = "extracted_path", length = 1024)
    private String extractedPath;

    @Getter @Setter
    @Column(name = "page_index_path", length = 1024)
    private String pageIndexPath;

    @Getter @Setter
    @Column(name = "char_count", nullable = false)
    private long charCount;

    @Getter @Setter
    @Column(name = "page_count", nullable = false)
    private int pageCount;

    @Getter @Setter
    @Column(name = "parse_status", nullable = false, length = 16)
    private String parseStatus;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
