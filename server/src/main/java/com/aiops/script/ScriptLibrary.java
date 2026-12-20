package com.aiops.script;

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
 * 计划任务的脚本片段。
 *
 * <p>只存文本，不执行——真正执行仍走计划任务那条链路（含护栏与审计），
 * 这里加一个「存下来复用」的能力，不新增任何执行入口。
 */
@Entity
@Table(name = "script_library", uniqueConstraints = @jakarta.persistence.UniqueConstraint(name = "uq_script_library_scope_name", columnNames = {"name_scope", "name"}))
public class ScriptLibrary {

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
    @Column(name = "group_name", length = 64)
    private String groupName;

    /** 1 = 平台内置脚本：全平台共享的默认模板。 */
    @Getter @Setter
    @Column(name = "is_system", nullable = false)
    private Integer isSystem = 0;

    @Getter @Setter
    @Column(nullable = false, columnDefinition = "TEXT")
    private String script;

    @Getter
    @Column(name = "owner_id")
    private Long ownerId;
    @Getter
    @Column(name = "team_id")
    private Long teamId;
    @org.hibernate.annotations.GeneratedColumn("case when is_system=1 then 'builtin' when team_id is not null then concat('t:',team_id) else concat('u:',coalesce(owner_id,0)) end")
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

    /** 系统内置脚本。 */
    public boolean isSystem() {
        return Integer.valueOf(1).equals(isSystem);
    }
}
