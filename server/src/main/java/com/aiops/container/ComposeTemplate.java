package com.aiops.container;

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
 * 容器编排模板：保存 docker-compose 片段。
 *
 * <p>平台只存文本，不会自动把模板部署到任何主机——部署仍然是人去目标机执行，
 * 或者在「编排」页里对已有项目操作。
 */
@Entity
@Table(name = "compose_template", uniqueConstraints = @jakarta.persistence.UniqueConstraint(name = "uq_compose_template_scope_name", columnNames = {"name_scope", "name"}))
public class ComposeTemplate {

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
    private String content;

    @Getter
    @Column(name = "owner_id")
    private Long ownerId;
    @Getter
    @Column(name = "team_id")
    private Long teamId;
    @org.hibernate.annotations.GeneratedColumn("case when team_id is not null then concat('t:',team_id) else concat('u:',coalesce(owner_id,0)) end")
    @Column(name = "name_scope", length = 32, insertable = false, updatable = false)
    private String nameScope;
    public void setOwnerId(Long id) { ownerId = id; }
    public void setTeamId(Long id) { teamId = id; }

    @Getter @Setter
    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Getter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
