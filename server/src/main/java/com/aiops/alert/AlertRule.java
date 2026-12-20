package com.aiops.alert;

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
 * 一条指标告警规则（表 alert_rule）。
 *
 * <p>规则只描述「哪个指标、怎么比、连续几次」，不描述「怎么修」——
 * 处置是人的事，平台负责把"越线了"这件事说清楚。
 */
@Entity
@Table(name = "alert_rule")
public class AlertRule {

    public static final String METRIC_CPU = "cpu";
    public static final String METRIC_MEM = "mem";
    public static final String METRIC_DISK = "disk";
    public static final String METRIC_LOAD = "load1";

    public static final String OP_GT = "gt";
    public static final String OP_GE = "ge";
    public static final String OP_LT = "lt";
    public static final String OP_LE = "le";

    public static final String LEVEL_WARNING = "warning";
    public static final String LEVEL_CRITICAL = "critical";

    public static final String SCOPE_ALL = "all";
    public static final String SCOPE_HOSTS = "hosts";
    /** 个人规则独立标记，切版后也不能变成全局规则。 */
    public static final String SCOPE_OWNED = "owned";
    public static final String SCOPE_OWNED_HOSTS = "owned_hosts";

    public boolean personalRule() {
        return SCOPE_OWNED.equals(scope) || SCOPE_OWNED_HOSTS.equals(scope);
    }

    public boolean coversHost(com.aiops.host.Host host) {
        return (!personalRule() || (createdBy != null && createdBy.equals(host.getCreatedBy())))
            && covers(host.getId());
    }

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    @Getter @Setter
    @Column(nullable = false, length = 32)
    private String metric;

    /** 字段名避开 SQL 关键字；语义是 gt/ge/lt/le。 */
    @Getter @Setter
    @Column(nullable = false, length = 4)
    private String comparator = OP_GT;

    @Getter @Setter
    @Column(nullable = false)
    private Double threshold;

    /** 连续 N 次越线才触发；1 表示立即。 */
    @Getter @Setter
    @Column(name = "duration_count", nullable = false)
    private Integer durationCount = 3;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String level = LEVEL_WARNING;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String scope = SCOPE_ALL;

    /** scope=hosts 时的 host.id，逗号分隔。 */
    @Getter @Setter
    @Column(name = "target_ids", length = 1024)
    private String targetIds;

    @Getter @Setter
    @Column(nullable = false)
    private Integer enabled = 1;

    @Getter @Setter
    @Column(name = "created_by", length = 64)
    private String createdBy;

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

    @Column(length=2)
    private String priority;
    public String getPriority() { return AlertPriority.of(priority,level).name(); }
    public void setPriority(String value) { this.priority=value; }

    /** 这条规则是否覆盖某台主机。 */
    public boolean covers(Long hostId) {
        if (SCOPE_ALL.equals(scope) || SCOPE_OWNED.equals(scope)) {
            return true;
        }
        if (targetIds == null || targetIds.isBlank() || hostId == null) {
            return false;
        }
        for (String part : targetIds.split(",")) {
            if (part.trim().equals(String.valueOf(hostId))) {
                return true;
            }
        }
        return false;
    }
}
