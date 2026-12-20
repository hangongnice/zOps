package com.aiops.config;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
/** 一条系统配置（数据库表 sys_config）。 */
@Entity
@Table(name = "sys_config")
public class SysConfig {
    @Getter @Setter
    @Id
    @Column(name = "config_key", length = 64)
    private String key;
    @Getter @Setter
    @Column(name = "config_value", length = 2000)
    private String value;
    @Getter @Setter
    @Column(length = 255)
    private String description;
    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
