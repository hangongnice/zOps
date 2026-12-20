CREATE TABLE IF NOT EXISTS release_website_cluster (
 id CHAR(36) PRIMARY KEY, project_id CHAR(36) NOT NULL, group_id BIGINT NOT NULL, group_name VARCHAR(120) NOT NULL,
 gateway_host_id BIGINT NOT NULL, gateway_name VARCHAR(160) NOT NULL, gateway_address VARCHAR(255) NOT NULL,
 gateway_binding CHAR(64) NOT NULL, listen_port INT NOT NULL, node_port INT NOT NULL, domain VARCHAR(253) NOT NULL,
 gateway_slot VARCHAR(90), current_request CHAR(36), active_request CHAR(36),
 UNIQUE KEY website_project_group (project_id,group_id), UNIQUE KEY website_gateway_slot (gateway_slot),
 FOREIGN KEY (project_id) REFERENCES release_project(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS release_website_request (
 id CHAR(36) PRIMARY KEY, cluster_id CHAR(36) NOT NULL, package_id CHAR(36), operation VARCHAR(10) NOT NULL,
 status VARCHAR(16) NOT NULL, actor_id BIGINT NOT NULL, actor VARCHAR(64) NOT NULL,
 reviewer_id BIGINT, reviewer VARCHAR(64), review_note VARCHAR(240), request_hash CHAR(64) NOT NULL,
 detail VARCHAR(500) NOT NULL, updated_ms BIGINT NOT NULL,
 KEY website_request_status (status,updated_ms), FOREIGN KEY (cluster_id) REFERENCES release_website_cluster(id),
 FOREIGN KEY (package_id) REFERENCES release_package(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS release_website_node (
 request_id CHAR(36) NOT NULL, target_id CHAR(36) NOT NULL, host_id BIGINT NOT NULL, host_name VARCHAR(160) NOT NULL,
 address VARCHAR(45) NOT NULL, port INT NOT NULL, health_path VARCHAR(160) NOT NULL, run_id CHAR(36),
 status VARCHAR(16) NOT NULL, detail VARCHAR(500) NOT NULL, cleanup_request CHAR(36), cleanup_due BIGINT,
 relay_removed BOOLEAN NOT NULL DEFAULT FALSE, PRIMARY KEY (request_id,target_id),
 KEY website_cleanup_due (cleanup_due),
 UNIQUE KEY website_node_host (request_id,host_id), FOREIGN KEY (request_id) REFERENCES release_website_request(id),
 FOREIGN KEY (target_id) REFERENCES release_target(id), FOREIGN KEY (run_id) REFERENCES release_run(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
