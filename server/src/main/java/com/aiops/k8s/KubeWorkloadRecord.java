package com.aiops.k8s;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(
        name = "kube_workload",
        uniqueConstraints =
                @UniqueConstraint(columnNames = {"cluster_id", "actor_id", "request_key"}))
public class KubeWorkloadRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false)
    public Long clusterId;

    @Column(nullable = false)
    public Long actorId;

    @Column(nullable = false, length = 80)
    public String requestKey;

    public long binding;

    @Column(nullable = false, length = 63)
    public String namespace;

    @Column(nullable = false, length = 63)
    public String name;

    @Column(nullable = false, length = 16)
    public String kind;

    @Column(nullable = false, columnDefinition = "TEXT")
    public String draft;

    @Column(nullable = false, length = 36)
    public String marker;

    @Column(length = 128)
    public String resourceUid;

    @Column(nullable = false, length = 24)
    public String status = "PENDING";

    @Column(nullable = false, length = 512)
    public String detail = "";

    @Column(nullable = false, length = 64)
    public String operator;

    @Column(length = 64)
    public String approver;

    @Column(nullable = false)
    public Instant createdAt = Instant.now();

    public Instant acceptedAt;
}
