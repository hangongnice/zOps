package com.aiops.punish;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一条用户处罚记录（表 user_punishment）。 */
@Entity
@Table(name = "user_punishment")
public class UserPunishment {

    public static final String KIND_BAN = "BAN";
    public static final String KIND_LIMIT = "LIMIT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 64)
    private String operator;

    @Column(nullable = false, length = 16)
    private String kind;

    @Column(length = 500)
    private String reason;

    @Column(name = "prev_value", length = 64)
    private String prevValue;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "expire_at")
    private Instant expireAt;

    @Column(nullable = false)
    private Integer active = 1;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getOperator() { return operator; }
    public void setOperator(String operator) { this.operator = operator; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getPrevValue() { return prevValue; }
    public void setPrevValue(String prevValue) { this.prevValue = prevValue; }
    public Instant getStartAt() { return startAt; }
    public void setStartAt(Instant startAt) { this.startAt = startAt; }
    public Instant getExpireAt() { return expireAt; }
    public void setExpireAt(Instant expireAt) { this.expireAt = expireAt; }
    public Integer getActive() { return active; }
    public void setActive(Integer active) { this.active = active; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
