package com.aiops.managed.website;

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
 * 平台托管的 Nginx 站点元数据。
 *
 * <p>真实状态以目标机上的文件为准：站点是否存在、是否启用，都看
 * {@code /etc/nginx/conf.d/aiops-{name}.conf} 与 {@code .conf.disabled}。
 * 本表只存平台侧的描述信息（域名、类型、端口、创建人），文件被手工删掉时
 * 本表不会凭空让站点复活。
 */
@Entity
@Table(name = "website")
public class Website {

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

    /** 逗号分隔的域名。 */
    @Getter @Setter
    @Column(nullable = false, length = 255)
    private String domains;

    /** static / proxy。列名 type 在 MySQL 里不是保留字，字段名用 siteType 免歧义。 */
    @Getter @Setter
    @Column(name = "type", nullable = false, length = 16)
    private String siteType;

    @Getter @Setter
    @Column(name = "root_path", length = 255)
    private String rootPath;

    @Getter @Setter
    @Column(length = 128)
    private String upstream;

    @Getter @Setter
    @Column(nullable = false)
    private Integer port = 80;

    @Getter @Setter
    @Column(name = "ssl_enabled", nullable = false)
    private Boolean sslEnabled = false;

    @Getter @Setter
    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Getter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
