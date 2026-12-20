package com.aiops.ops;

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
 * 文件收藏：某个账号在某个主机上收藏的一个路径。
 *
 * <p>按账号隔离，别人的收藏看不到也删不掉；{@code name} 是展示名，
 * 路径改名或文件消失时收藏仍然保留，由使用者自己清理。
 */
@Entity
@Table(name = "file_favorite")
public class FileFavorite {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String username;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 1024)
    private String path;

    @Getter @Setter
    @Column(nullable = false, length = 255)
    private String name;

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
