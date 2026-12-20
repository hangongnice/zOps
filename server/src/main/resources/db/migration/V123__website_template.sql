CREATE TABLE IF NOT EXISTS website_template (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 owner_id BIGINT NOT NULL,
 name VARCHAR(120) NOT NULL,
 remark VARCHAR(500) NOT NULL,
 html MEDIUMTEXT NOT NULL,
 updated_at DATETIME(6) NOT NULL,
 INDEX idx_website_template_owner (owner_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
