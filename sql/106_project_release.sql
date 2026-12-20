-- 在当前版别实际使用的数据库执行。

CREATE TABLE IF NOT EXISTS release_project (
 id CHAR(36) PRIMARY KEY, scope_key VARCHAR(100) NOT NULL, name VARCHAR(80) NOT NULL,
 kind VARCHAR(12) NOT NULL, UNIQUE KEY release_project_name (scope_key,name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS release_target (
 id CHAR(36) PRIMARY KEY, project_id CHAR(36) NOT NULL, name VARCHAR(64) NOT NULL,
 host_id BIGINT NOT NULL, host_binding CHAR(64) NOT NULL, port INT NOT NULL, inner_port INT NOT NULL,
 health_path VARCHAR(160) NOT NULL, last_good CHAR(36), UNIQUE KEY release_env (project_id,name),
 UNIQUE KEY release_host_port (host_id,port), FOREIGN KEY (project_id) REFERENCES release_project(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS release_package (
 id CHAR(36) PRIMARY KEY, project_id CHAR(36) NOT NULL, version VARCHAR(64) NOT NULL,
 filename VARCHAR(200) NOT NULL, digest CHAR(64) NOT NULL, size_bytes BIGINT NOT NULL,
 uploader VARCHAR(64) NOT NULL, created_ms BIGINT NOT NULL, available BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE KEY release_version (project_id,version),
 FOREIGN KEY (project_id) REFERENCES release_project(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS release_run (
 id CHAR(36) PRIMARY KEY, target_id CHAR(36) NOT NULL, package_id CHAR(36) NOT NULL,
 actor_id BIGINT NOT NULL, actor VARCHAR(64) NOT NULL, scheduled_ms BIGINT NOT NULL, started_ms BIGINT, ended_ms BIGINT,
 status VARCHAR(12) NOT NULL, stage VARCHAR(24) NOT NULL, detail VARCHAR(500) NOT NULL,
 active_target CHAR(36), recovery BOOLEAN NOT NULL DEFAULT FALSE,
 UNIQUE KEY release_active_target (active_target), KEY release_due (status,scheduled_ms),
 KEY release_history (target_id,scheduled_ms),
 FOREIGN KEY (target_id) REFERENCES release_target(id), FOREIGN KEY (package_id) REFERENCES release_package(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
