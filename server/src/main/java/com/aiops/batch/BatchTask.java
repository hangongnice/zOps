package com.aiops.batch;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
/** 一次批量任务（数据库表 batch_task）。 */
@Entity
@Table(name = "batch_task")
public class BatchTask {
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String MODE_AI = "AI";
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(nullable = false, length = 500)
    private String question;
    @Getter @Setter
    @Column(nullable = false, length = 2000)
    private String command;
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String mode;
    @Getter @Setter
    @Column(name = "host_count", nullable = false)
    private Integer hostCount;
    @Getter @Setter
    @Column(name = "ok_count")
    private Integer okCount;
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_RUNNING;
    @Getter @Setter
    @Column(name = "error_message", length = 500)
    private String errorMessage;
    @Getter @Setter
    @Column(name = "total_ms")
    private Integer totalMs;
    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;
    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Getter @Setter
    @Column(name = "finished_at")
    private Instant finishedAt;
    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
