package com.aiops.database;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 库的附加信息：描述与平台第一次看到它的时间。
 *
 * <p>MySQL 自身不记录这两项信息，因此由平台在本地库中单独维护一份，
 * 且只存平台侧的元数据，不碰目标库里的任何对象。
 */
@Entity
@Table(name = "db_catalog")
public class DbCatalog {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "instance_id", nullable = false)
    private Long instanceId;

    @Getter @Setter
    @Column(name = "db_name", nullable = false, length = 64)
    private String dbName;

    @Getter @Setter
    @Column(length = 255)
    private String description;

    @Getter @Setter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
