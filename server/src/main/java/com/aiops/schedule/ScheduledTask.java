package com.aiops.schedule;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一个定时任务（数据库表 scheduled_task）。 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "scheduled_task")
public class ScheduledTask {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 120)
    private String name;

    @Getter @Setter
    @Column(name = "group_name", length = 64)
    private String groupName;

    @Getter @Setter
    @Column(name = "cron_expr", nullable = false, length = 64)
    private String cronExpr;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 1000)
    private String command;

    @Getter @Setter
    @Column(nullable = false)
    private Integer enabled = 1;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter @Setter
    @Column(name = "last_run_at")
    private Instant lastRunAt;
    @Column(name="active_run_id", length=36)
    private String activeRunId;

    @Getter @Setter
    @Column(name = "last_success")
    private Integer lastSuccess;

    @Getter @Setter
    @Lob
    @Column(name = "last_result", columnDefinition = "TEXT")
    private String lastResult;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
