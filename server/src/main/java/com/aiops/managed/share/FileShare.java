package com.aiops.managed.share;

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
 * 平台建过的一个共享项（表 file_share）。
 *
 * <p>表里存的是「平台对目标机做过什么」的登记，而不是影响共享是否生效的唯一依据：
 * 目标机上的托管配置才是真的，本表用于列出托管项、判断归属（能不能删）、
 * 以及在托管配置丢失时告诉用户平台建过哪些。因此删除时仍以目标机配置里
 * 带 {@code aiops-managed} 标记的区块为准，本表只做一致性核对。
 */
@Entity
@Table(name = "file_share")
public class FileShare {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String kind;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    @Getter @Setter
    @Column(length = 512)
    private String path;

    /** 1 = 只读，0 = 可写。用 Boolean 而不是 TINYINT，映射由 Hibernate 处理。 */
    @Getter @Setter
    @Column(name = "readonly", nullable = false)
    private Boolean readonly = Boolean.TRUE;

    @Getter @Setter
    @Column(length = 64)
    private String account;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
