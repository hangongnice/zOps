package com.aiops.group;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/** 一个业务对象（主机分组），数据库表 host_group。 */
@Entity
@Table(name = "host_group")
public class HostGroup {

    public static final String TYPE_GROUP = "GROUP";
    public static final String TYPE_CLUSTER = "CLUSTER";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    @Getter @Setter
    @Column(length = 255)
    private String description;

    /** GROUP=业务对象 / CLUSTER=逻辑集群（节点就是主机）。 */
    @Setter
    @Column(nullable = false, length = 16)
    private String type = TYPE_GROUP;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Getter
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "host_group_member", joinColumns = @JoinColumn(name = "group_id"))
    @Column(name = "host_id")
    private Set<Long> hostIds = new LinkedHashSet<>();

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public String getType() {
        return type == null || type.isBlank() ? TYPE_GROUP : type;
    }

    public void setHostIds(Set<Long> hostIds) {
        this.hostIds = hostIds == null ? new LinkedHashSet<>() : hostIds;
    }
}
