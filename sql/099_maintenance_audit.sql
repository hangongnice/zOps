-- 由安装器或部署者显式指定目标库。此表同时作为新装迁移完成标记。
CREATE TABLE IF NOT EXISTS maintenance_audit (
    id BIGINT NOT NULL AUTO_INCREMENT,
    action VARCHAR(32) NOT NULL,
    target VARCHAR(64) NOT NULL,
    edition VARCHAR(16) NOT NULL,
    source VARCHAR(16) NOT NULL DEFAULT 'console',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
