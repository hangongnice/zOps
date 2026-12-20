package com.aiops.container;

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

/**
 * 平台创建过的容器：只记「谁通过平台建的、当时填了什么」。
 *
 * <p>容器本身的状态一律以目标机上的 docker 为准 —— 这张表不参与任何状态判断，
 * 也不做「平台记录里有、docker 里没有」的自动清理。容器被人从命令行删掉后，
 * 这里的那条记录仍然保留，作为操作留痕。
 */
@Entity
@Table(name = "container_record")
public class ContainerRecord {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    @Getter @Setter
    @Column(nullable = false, length = 255)
    private String image;

    /** 一行一条 {@code hostPort:containerPort}。 */
    @Getter @Setter
    @Column(columnDefinition = "TEXT")
    private String ports;

    /** 一行一条 {@code hostPath:containerPath}。 */
    @Getter @Setter
    @Column(columnDefinition = "TEXT")
    private String volumes;

    /** 一行一条 {@code KEY=VALUE}（值明文保存，平台不做额外加密——同一份内容也在审计里）。 */
    @Getter @Setter
    @Column(columnDefinition = "TEXT")
    private String env;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Getter @Setter
    @Column(length = 255)
    private String note;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
