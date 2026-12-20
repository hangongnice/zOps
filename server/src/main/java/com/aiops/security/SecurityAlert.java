package com.aiops.security;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一条安全告警（表 security_alert）。 */
@Entity
@Table(name = "security_alert")
public class SecurityAlert {

    public static final String KIND_REPEATED_REJECT = "REPEATED_REJECT";
    public static final String KIND_HARD_BLOCK_PROBE = "HARD_BLOCK_PROBE";
    /** 单条高危操作（危险命令 / 硬底线）被拦下。 */
    public static final String KIND_HIGH_RISK = "HIGH_RISK";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String operator;

    @Column(nullable = false, length = 32)
    private String kind;

    @Column(length = 500)
    private String detail;

    @Column(name = "hit_count", nullable = false)
    private Integer hitCount = 0;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOperator() { return operator; }
    public void setOperator(String operator) { this.operator = operator; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public Integer getHitCount() { return hitCount; }
    public void setHitCount(Integer hitCount) { this.hitCount = hitCount; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
