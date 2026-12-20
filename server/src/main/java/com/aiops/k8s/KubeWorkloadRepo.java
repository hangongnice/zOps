package com.aiops.k8s;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.*;

public interface KubeWorkloadRepo extends JpaRepository<KubeWorkloadRecord, Long> {
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(
            "update KubeWorkloadRecord s set s.status='EXPIRED',s.detail='申请超过24小时，请重新提交' where"
                    + " s.clusterId=:clusterId and s.status='PENDING' and s.createdAt<=:cutoff")
    void expirePending(long clusterId, java.time.Instant cutoff);

    Optional<KubeWorkloadRecord> findByClusterIdAndActorIdAndRequestKey(
            Long clusterId, Long actorId, String key);

    List<KubeWorkloadRecord> findTop100ByClusterIdAndNamespaceOrderByIdDesc(
            Long clusterId, String namespace);

    boolean existsByClusterIdAndNamespaceAndKindAndNameAndStatusIn(
            Long clusterId, String namespace, String kind, String name, List<String> status);

    boolean existsByClusterIdAndStatusIn(Long clusterId, List<String> status);

    boolean existsByClusterIdAndNamespaceInAndStatusIn(
            Long clusterId, List<String> namespaces, List<String> status);
}
