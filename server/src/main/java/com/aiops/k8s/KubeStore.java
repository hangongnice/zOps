package com.aiops.k8s;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public final class KubeStore {
    private KubeStore() {}

    @Entity(name = "KubeCluster")
    @Table(name = "kube_cluster")
    public static class Cluster {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Version public long version;
        @Column(nullable=false) public Long ownerId;
        public Long teamId;
        @Column(nullable=false,length=64) public String name;
        @Column(unique=true,length=96) public String scopeName;
        @Column(nullable=false,length=512) public String endpoint;
        @Column(nullable=false,columnDefinition="TEXT") public String tokenEnc;
        @Column(columnDefinition="TEXT") public String caPem;
        @Column(nullable=false,columnDefinition="TEXT") public String policy;
        public boolean nodeRead;
        public boolean writeAllowed;
        public boolean logsAllowed;
        public boolean active = true;
        public long binding = 1;
    }
    public interface Clusters extends JpaRepository<Cluster,Long> {
        List<Cluster> findByActiveTrueAndTeamIdIsNullAndOwnerIdOrderByIdDesc(Long owner);
        List<Cluster> findByActiveTrueAndTeamIdInOrderByIdDesc(List<Long> teams);
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select c from KubeCluster c where c.id=:id")
        Optional<Cluster> lockById(Long id);
    }

    @Entity(name="KubeScale")
    @Table(name="kube_scale",uniqueConstraints=@UniqueConstraint(columnNames={"cluster_id","actor_id","request_key"}))
    public static class Scale {
        @Id @GeneratedValue(strategy=GenerationType.IDENTITY) public Long id;
        @Column(name="cluster_id",nullable=false) public Long clusterId;
        @Column(name="actor_id",nullable=false) public Long actorId;
        @Column(name="request_key",nullable=false,length=80) public String requestKey;
        @Column(nullable=false,length=63) public String namespace;
        @Column(nullable=false,length=253) public String name;
        @Column(nullable=false,length=128) public String uid;
        @Column(nullable=false,length=128) public String resourceVersion;
        public long binding;
        public int originalReplicas;
        public int desired;
        public Integer observedReplicas;
        public Long previousId;
        @Column(nullable=false,length=320) public String reason;
        @Column(nullable=false,length=64) public String operatorName;
        @Column(length=64) public String approver;
        @Column(nullable=false,length=24) public String status;
        @Column(nullable=false,length=512) public String detail="";
        @Column(nullable=false) public Instant createdAt=Instant.now();
        public Instant acceptedAt;
        public Long acceptedGeneration;
    }
    public interface Scales extends JpaRepository<Scale,Long> {
        @org.springframework.data.jpa.repository.Modifying
        @Query("update KubeScale s set s.status='EXPIRED',s.detail='已超过 24 小时审批期限，请按当前状态重新申请' " +
            "where s.clusterId=:clusterId and s.status='PENDING' and s.createdAt<=:cutoff")
        void expirePending(long clusterId, Instant cutoff);
        Optional<Scale> findByClusterIdAndActorIdAndRequestKey(Long cid,Long actor,String key);
        List<Scale> findTop100ByClusterIdAndNamespaceOrderByIdDesc(Long cid,String ns);
        boolean existsByClusterIdAndStatusIn(Long cid,List<String> statuses);
        boolean existsByClusterIdAndNamespaceInAndStatusIn(Long cid,List<String> namespaces,List<String> statuses);
        boolean existsByClusterIdAndNamespaceAndUidAndStatusIn(Long cid,String ns,String uid,List<String> statuses);
    }

    @Entity(name="KubeCase")
    @Table(name="kube_case_record",uniqueConstraints=@UniqueConstraint(columnNames={"cluster_id","actor_id","request_key"}))
    public static class Incident {
        @Id @GeneratedValue(strategy=GenerationType.IDENTITY) public Long id;
        @Column(name="cluster_id",nullable=false) public Long clusterId;
        @Column(name="actor_id",nullable=false) public Long actorId;
        @Column(name="request_key",nullable=false,length=80) public String requestKey;
        @Column(nullable=false,length=63) public String namespace;
        @Column(nullable=false,length=253) public String name;
        @Column(nullable=false,length=32) public String kind;
        @Column(nullable=false,length=128) public String uid;
        @Column(nullable=false) public Instant windowStart;
        public long binding;
        @Column(unique=true) public Long sessionId;
    }
    public interface Cases extends JpaRepository<Incident,Long> {
        Optional<Incident> findByClusterIdAndActorIdAndRequestKey(Long cid,Long actor,String key);
        List<Incident> findTop100ByClusterIdAndNamespaceAndActorIdAndBindingOrderByIdDesc(Long cid,String ns,Long actor,long binding);
        Optional<Incident> findBySessionId(Long sessionId);
        @Query("select c.sessionId from KubeCase c where c.actorId=:actor and c.sessionId is not null")
        List<Long> boundSessions(Long actor);
        Optional<Incident> findFirstByClusterIdAndNamespaceAndActorIdAndBindingAndUidAndWindowStart(Long id,String namespace,Long actorId,long binding,String uid,Instant windowStart);
    }
    @Entity(name="KubeEvidence")
    @Table(name="kube_evidence",uniqueConstraints=@UniqueConstraint(columnNames={"case_id","fingerprint"}))
    public static class Evidence {
        @Id @GeneratedValue(strategy=GenerationType.IDENTITY) public Long id;
        @Column(name="case_id",nullable=false) public Long caseId;
        @Column(nullable=false,length=64) public String fingerprint;
        @Column(nullable=false,length=16) public String kind;
        @Column(nullable=false,length=253) public String name;
        @Column(nullable=false,length=128) public String uid;
        @Column(nullable=false,length=512) public String sourceLabel;
        @Column(nullable=false) public Instant sampledAt;
        @Column(nullable=false,columnDefinition="TEXT") public String evidenceText;
    }
    public interface Proofs extends JpaRepository<Evidence,Long> {
        List<Evidence> findByCaseIdOrderByIdAsc(Long id);
        @Query("select e.id from KubeEvidence e where e.caseId=:caseId and (:logs=true or e.kind<>'log') order by e.id")
        List<Long> visibleIds(long caseId,boolean logs);
        boolean existsByCaseIdAndFingerprint(Long id,String hash);
        long countByCaseId(Long id);
    }
}
