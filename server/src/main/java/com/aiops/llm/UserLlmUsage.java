package com.aiops.llm;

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
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.LocalDate;

/** 某个用户某一天的平台免费模型用量（数据库表 user_llm_usage）。 */
@Entity
@Table(name = "user_llm_usage",
    uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "usage_date"}))
public class UserLlmUsage {
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(name = "usage_date", nullable = false)
    private LocalDate usageDate;

    @Column(nullable = false)
    private Integer requests = 0;

    @Column(nullable = false)
    private Long tokens = 0L;

    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public int getRequests() {
        return requests == null ? 0 : requests;
    }

    public void setRequests(int requests) {
        this.requests = requests;
    }

    public long getTokens() {
        return tokens == null ? 0L : tokens;
    }

    public void setTokens(long tokens) {
        this.tokens = tokens;
    }
}
