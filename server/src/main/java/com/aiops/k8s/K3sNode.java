package com.aiops.k8s;

import jakarta.persistence.*;
import java.time.Instant;

@Entity @Table(name="k3s_install_node",uniqueConstraints={
    @UniqueConstraint(columnNames={"job_id","host_id"}),
    @UniqueConstraint(columnNames={"job_id","node_name"}),
    @UniqueConstraint(columnNames={"job_id","address"}),
    @UniqueConstraint(columnNames={"job_id","external_address"})})
class K3sNode {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Transient Long teamId;
    @Column(name="job_id",nullable=false,length=36) String jobId;
    @Column(name="host_id",nullable=false) Long hostId;
    @Column(name="claimed_host_id",unique=true) Long claimedHostId;
    @Column(name="node_name",nullable=false,length=63) String nodeName;
    @Column(nullable=false,length=45) String address;
    @Column(name="interface_name",length=15) String interfaceName;
    @Column(name="external_address",length=45) String externalAddress;
    @Column(length=20) String externalSource;
    @Column(length=24) String networkState;
    @Column(nullable=false,length=160) String fingerprint;
    @Column(nullable=false,length=24) String state;
    @Column(nullable=false,length=280) String message;
    @Column(nullable=false) int attempts;
    @Column(nullable=false) Instant changedAt;
}
