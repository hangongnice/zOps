-- New tables only. Link records by immutable IDs, never by command text or time windows.
CREATE TABLE IF NOT EXISTS team_work_change (
 id BIGINT NOT NULL AUTO_INCREMENT,
 team_id BIGINT NOT NULL,
 host_id BIGINT NOT NULL,
 host_name VARCHAR(128) NOT NULL,
 alert_id BIGINT NULL,
 title VARCHAR(180) NOT NULL,
 owner_id BIGINT NULL,
 owner_name VARCHAR(64) NULL,
 state VARCHAR(16) NOT NULL,
 revision BIGINT NOT NULL,
 created_at DATETIME(6) NOT NULL,
 updated_at DATETIME(6) NOT NULL,
 PRIMARY KEY (id),
 UNIQUE KEY uq_work_alert (alert_id),
 KEY idx_work_team (team_id, state, updated_at),
 KEY idx_work_owner (team_id, owner_id, state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS team_work_event (
 id BIGINT NOT NULL AUTO_INCREMENT,
 change_id BIGINT NOT NULL,
 kind VARCHAR(32) NOT NULL,
 actor_id BIGINT NOT NULL,
 actor_name VARCHAR(64) NOT NULL,
 note VARCHAR(1200) NULL,
 ref_id BIGINT NULL,
 audit_id BIGINT NULL,
 created_at DATETIME(6) NOT NULL,
 PRIMARY KEY (id),
 UNIQUE KEY uq_work_ref (kind, ref_id),
 UNIQUE KEY uq_work_audit (audit_id),
 KEY idx_work_event (change_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS team_knowledge_proposal (
 id BIGINT NOT NULL AUTO_INCREMENT,
 team_id BIGINT NOT NULL,
 change_id BIGINT NULL,
 previous_id BIGINT NULL,
 revision INT NOT NULL,
 author_id BIGINT NOT NULL,
 author_name VARCHAR(64) NOT NULL,
 symptom TEXT NOT NULL,
 root_cause TEXT NOT NULL,
 verification TEXT NOT NULL,
 state VARCHAR(16) NOT NULL,
 reviewer_id BIGINT NULL,
 reviewer_name VARCHAR(64) NULL,
 review_note VARCHAR(1000) NULL,
 memory_id BIGINT NULL,
 created_at DATETIME(6) NOT NULL,
 reviewed_at DATETIME(6) NULL,
 PRIMARY KEY (id),
 UNIQUE KEY uq_proposal_previous (previous_id),
 KEY idx_proposal_queue (team_id, state, created_at),
 KEY idx_proposal_author (team_id, author_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
