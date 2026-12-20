CREATE TABLE IF NOT EXISTS k3s_install_job (
 id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, team_id BIGINT NULL, edition VARCHAR(16) NOT NULL, name VARCHAR(80) NOT NULL,
 controller_id BIGINT NOT NULL, allow_server_workloads BIT(1) NOT NULL, version VARCHAR(32) NOT NULL,
 plan_hash VARCHAR(64) NOT NULL, agent_secret VARCHAR(1024) NOT NULL, cancelled BIT(1) NOT NULL,
 created_at DATETIME(6) NOT NULL, INDEX idx_k3s_owner(owner_id,edition,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS k3s_install_node (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, job_id VARCHAR(36) NOT NULL, host_id BIGINT NOT NULL, claimed_host_id BIGINT NULL,
 node_name VARCHAR(63) NOT NULL, address VARCHAR(45) NOT NULL, fingerprint VARCHAR(160) NOT NULL,
 state VARCHAR(24) NOT NULL, message VARCHAR(280) NOT NULL, attempts INT NOT NULL, changed_at DATETIME(6) NOT NULL,
 UNIQUE KEY uq_k3s_node_host(job_id,host_id), UNIQUE KEY uq_k3s_node_name(job_id,node_name),
 UNIQUE KEY uq_k3s_node_ip(job_id,address), UNIQUE KEY uq_k3s_claim(claimed_host_id),
 INDEX idx_k3s_queue(state,changed_at), FOREIGN KEY(job_id) REFERENCES k3s_install_job(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
