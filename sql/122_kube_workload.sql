CREATE TABLE IF NOT EXISTS kube_workload (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, cluster_id BIGINT NOT NULL, actor_id BIGINT NOT NULL, request_key VARCHAR(80) NOT NULL,
 binding BIGINT NOT NULL, namespace VARCHAR(63) NOT NULL, name VARCHAR(63) NOT NULL, kind VARCHAR(16) NOT NULL,
 draft TEXT NOT NULL, marker VARCHAR(36) NOT NULL, resource_uid VARCHAR(128) NULL, status VARCHAR(24) NOT NULL,
 detail VARCHAR(512) NOT NULL, operator VARCHAR(64) NOT NULL, approver VARCHAR(64) NULL,
 created_at DATETIME(6) NOT NULL, accepted_at DATETIME(6) NULL,
 UNIQUE KEY uq_kube_workload_request(cluster_id,actor_id,request_key),
 INDEX idx_kube_workload_scope(cluster_id,namespace,id), INDEX idx_kube_workload_status(cluster_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
