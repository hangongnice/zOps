package com.aiops.vm;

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
 * 虚拟机模板：保存一台虚拟机的 domain XML 作为参照。
 *
 * <p>只存配置，不存磁盘数据——模板不能替代快照，也不承诺「一键还原」。
 */
@Entity
@Table(name = "vm_template")
public class VmTemplate {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 100)
    private String name;

    @Getter @Setter
    @Column(length = 255)
    private String description;

    @Getter @Setter
    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String xml;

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
