package com.aiops.alert;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 一条运维告警（表 ops_alert）。
 *
 * <p>同一条规则在同一台机器上只维持一条未处理记录：每分钟重复越线只累加
 * {@code fireCount} 与刷新 {@code lastAt}，而不是刷屏。这是告警系统的常识，
 * 也是答辩时"为什么不会炸屏"的标准答案。
 *
 * <p>ruleName / hostName 是触发时的快照：规则改名、主机删除后历史仍然可读。
 */
@Entity
@Table(name = "ops_alert", uniqueConstraints = @UniqueConstraint(
    name = "uq_ops_alert_active", columnNames = {"rule_id", "host_id", "active_slot"}))
public class OpsAlert {

    public static final String STATUS_OPEN = "open";
    public static final String STATUS_ACK = "ack";
    public static final String STATUS_RESOLVED = "resolved";
    public static final String SCOPE_PERSONAL = "PERSONAL";
    public static final String SCOPE_OWNER = "OWNER";
    public static final String SCOPE_TEAM = "TEAM";

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Getter @Setter
    @Column(name = "rule_name", nullable = false, length = 64)
    private String ruleName;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    /** 告警发生时的范围；旧记录为空，不从当前规则反推。 */
    @Getter @Setter
    @Column(name = "alert_scope", length = 16)
    private String alertScope;

    @Getter @Setter
    @Column(name = "scope_owner_id")
    private Long scopeOwnerId;

    @Getter @Setter
    @Column(name = "scope_team_id")
    private Long scopeTeamId;

    @Getter @Setter
    @Column(name = "host_name", nullable = false, length = 64)
    private String hostName;

    @Getter @Setter
    @Column(nullable = false, length = 32)
    private String metric;

    /**
     * 列名 value 在 H2/部分 SQL 方言里是保留字，必须显式引用。
     * 用 JPA 标准的双引号标识符写法，由 Hibernate 按方言生成 H2 的
     * {@code "value"} 或 MySQL 的反引号；物理列名仍是 value。
     */
    @Getter @Setter
    @Column(name = "\"value\"")
    private Double value;

    @Getter @Setter
    private Double threshold;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String level;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_OPEN;

    /**
     * 脚本 060 的生成列：未恢复（open/ack）= 1，已恢复 = NULL。
     *
     * <p>由数据库计算，应用绝不能写入（否则 MySQL 会拒绝 GENERATED 列赋值）。
     * 它的唯一索引 (rule_id, host_id, active_slot) 是并发判定的最后一道兜底。
     */
    @Getter
    @Column(name = "active_slot", insertable = false, updatable = false,
        columnDefinition = "TINYINT GENERATED ALWAYS AS "
            + "(CASE WHEN status = 'resolved' THEN NULL ELSE 1 END)")
    private Integer activeSlot;

    @Getter @Setter
    @Column(name = "fire_count", nullable = false)
    private Integer fireCount = 1;

    @Getter @Setter
    @Column(name = "first_at", nullable = false)
    private Instant firstAt;

    @Getter @Setter
    @Column(name = "last_at", nullable = false)
    private Instant lastAt;

    @Getter @Setter
    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Getter @Setter
    @Column(name = "ack_by", length = 64)
    private String ackBy;

    @Getter @Setter
    @Column(name = "ack_at")
    private Instant ackAt;

    @Getter @Setter
    @Column(length = 255)
    private String note;

    @Column(length=2)
    private String priority;
    public String getPriority() { return AlertPriority.of(priority,level).name(); }
    public void setPriority(String value) { this.priority=value; }

    @Getter
    @Column(name="trigger_comparator",length=4)
    private String comparator;
    public void setComparator(String value) { this.comparator=value; }
}
