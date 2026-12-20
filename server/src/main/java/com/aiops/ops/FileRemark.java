package com.aiops.ops;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 文件备注：给目标机上的一个路径写一句说明。
 *
 * <p>按主机共享，不按账号隔离 —— 同一台机器的运维约定应该是同一份；
 * {@code updatedBy} 只记「谁最后改的」，不参与权限判断。
 */
@Entity
@Table(name = "file_remark")
public class FileRemark {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 1024)
    private String path;

    @Getter @Setter
    @Column(nullable = false, length = 255)
    private String remark;

    @Getter @Setter
    @Column(name = "updated_by", length = 64)
    private String updatedBy;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
