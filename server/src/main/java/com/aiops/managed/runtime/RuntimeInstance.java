package com.aiops.managed.runtime;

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
 * 一个运行环境实例（表 runtime_instance）。
 *
 * <p>实例 = 一个解释器版本 + 一组依赖，目录固定在 {@code /opt/aiops/runtimes/{name}}。
 * 这里只登记「谁在哪台主机上建了什么」，类型是否已安装、当前版本是多少属于
 * 每次探测的实时结果，不入库。
 */
@Entity
@Table(name = "runtime_instance")
public class RuntimeInstance {

    @Getter @Setter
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
    @Column(nullable = false, length = 16)
    private String type;

    @Getter @Setter
    @Column(nullable = false, length = 32)
    private String version;

    @Getter @Setter
    @Column(nullable = false, length = 255)
    private String path;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter @Setter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
