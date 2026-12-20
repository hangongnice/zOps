CREATE TABLE IF NOT EXISTS kube_cluster (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    owner_id BIGINT NOT NULL,
    team_id BIGINT NULL,
    name VARCHAR(64) NOT NULL,
    scope_name VARCHAR(96) NULL UNIQUE,
    endpoint VARCHAR(512) NOT NULL,
    token_enc TEXT NOT NULL,
    ca_pem TEXT NULL,
    policy TEXT NOT NULL,
    node_read BIT(1) NOT NULL,
    write_allowed BIT(1) NOT NULL,
    logs_allowed BIT(1) NOT NULL,
    active BIT(1) NOT NULL,
    binding BIGINT NOT NULL DEFAULT 1,
    INDEX idx_kube_owner(owner_id,active),
    INDEX idx_kube_team(team_id,active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kube_scale (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    cluster_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    request_key VARCHAR(80) NOT NULL,
    namespace VARCHAR(63) NOT NULL,
    name VARCHAR(253) NOT NULL,
    uid VARCHAR(128) NOT NULL,
    resource_version VARCHAR(128) NOT NULL,
    binding BIGINT NOT NULL,
    original_replicas INT NOT NULL,
    desired INT NOT NULL,
    observed_replicas INT NULL,
    previous_id BIGINT NULL,
    reason VARCHAR(320) NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    approver VARCHAR(64) NULL,
    status VARCHAR(24) NOT NULL,
    detail VARCHAR(512) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    accepted_at DATETIME(6) NULL,
    accepted_generation BIGINT NULL,
    UNIQUE KEY uq_kube_scale_request(cluster_id,actor_id,request_key),
    INDEX idx_kube_scale_target(cluster_id,namespace,uid,status),
    INDEX idx_kube_scale_history(cluster_id,namespace,id),
    FOREIGN KEY(cluster_id) REFERENCES kube_cluster(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kube_case_record (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    cluster_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    request_key VARCHAR(80) NOT NULL,
    namespace VARCHAR(63) NOT NULL,
    name VARCHAR(253) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    uid VARCHAR(128) NOT NULL,
    window_start DATETIME(6) NOT NULL,
    binding BIGINT NOT NULL,
    session_id BIGINT NULL,
    UNIQUE KEY uq_kube_case_request(cluster_id,actor_id,request_key),
    UNIQUE KEY uq_kube_case_session(session_id),
    INDEX idx_kube_case_history(cluster_id,namespace,actor_id,binding,id),
    FOREIGN KEY(cluster_id) REFERENCES kube_cluster(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kube_evidence (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    name VARCHAR(253) NOT NULL,
    uid VARCHAR(128) NOT NULL,
    source_label VARCHAR(512) NOT NULL,
    sampled_at DATETIME(6) NOT NULL,
    evidence_text TEXT NOT NULL,
    UNIQUE KEY uq_kube_evidence(case_id,fingerprint),
    FOREIGN KEY(case_id) REFERENCES kube_case_record(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
