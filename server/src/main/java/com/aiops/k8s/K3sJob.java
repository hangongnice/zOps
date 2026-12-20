package com.aiops.k8s;

import jakarta.persistence.*;
import java.time.Instant;

@Entity @Table(name="k3s_install_job")
class K3sJob {
    @Id @Column(length=36) String id;
    @Column(nullable=false) Long ownerId;
    Long teamId;
    @Column(nullable=false,length=16) String edition;
    @Column(nullable=false,length=80) String name;
    @Column(nullable=false) Long controllerId;
    @Column(nullable=false) boolean allowServerWorkloads;
    @Column(nullable=false,length=32) String version;
    @Column(nullable=false,length=64) String planHash;
    // Null denotes the original V121 template and receipt. Never infer old topology from SSH.
    Integer networkVersion;
    @Column(length=16) String networkMode;
    @Column(length=128) String joinEndpoint;
    @Column(length=128) String tlsSans;
    @Column(nullable=false,length=1024) String agentSecret;
    @Column(nullable=false) boolean cancelled;
    @Column(nullable=false) Instant createdAt;
}
