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
 * 一个被登记的数据库实例（表 db_instance）。
 *
 * <p>这里只存"在哪台主机上、用哪个账号连"，真正的连接由平台经 SSH 调用
 * 目标机上的 mysql / psql 客户端建立，平台自身不直接连数据库。
 */
@Entity
@Table(name = "db_instance")
public class DbInstance {

    public static final String ENGINE_MYSQL = "mysql";
    public static final String ENGINE_POSTGRES = "postgres";
    public static final String ENGINE_REDIS = "redis";
    public static final String ENGINE_MONGODB = "mongodb";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String engine = ENGINE_MYSQL;

    @Getter @Setter
    @Column(nullable = false)
    private Integer port = 3306;

    @Getter @Setter
    @Column(name = "db_user", nullable = false, length = 64)
    private String dbUser;

    @Getter @Setter
    @Column(name = "password_enc", nullable = false, columnDefinition = "TEXT")
    private String passwordEnc;

    @Getter @Setter
    @Column(length = 255)
    private String note;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter @Setter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
