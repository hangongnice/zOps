SET @inbox_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='notification' AND column_name='event_code'),
'SELECT 1', 'ALTER TABLE notification ADD event_code VARCHAR(40), ADD ref_type VARCHAR(32), ADD ref_id BIGINT, ADD actor_user_id BIGINT');
PREPARE inbox_upgrade FROM @inbox_ddl;
EXECUTE inbox_upgrade;
DEALLOCATE PREPARE inbox_upgrade;

CREATE TABLE IF NOT EXISTS team_announcement (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 team_id BIGINT NOT NULL,
 author_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL,
 fingerprint CHAR(64) NOT NULL,
 title VARCHAR(120) NOT NULL,
 content TEXT NOT NULL,
 required_ack BOOLEAN NOT NULL,
 created_at DATETIME(6) NOT NULL,
 revoked_at DATETIME(6),
 revoked_by BIGINT,
 UNIQUE KEY uq_post(team_id,author_id,request_id),
 KEY idx_posts(team_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS team_announcement_recipient (
 post_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 opened_at DATETIME(6),
 confirmed_at DATETIME(6),
 PRIMARY KEY(post_id,user_id),
 KEY idx_pending_ack(user_id,confirmed_at,post_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
