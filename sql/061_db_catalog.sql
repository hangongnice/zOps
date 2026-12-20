-- 061: 数据库列表的「描述 / 时间」两列元数据表
-- MySQL 本身不记录库描述与建库时间，这两列由平台自己维护：
-- created_at 是平台第一次看到这个库的时间，description 由用户在页面上编辑。
CREATE TABLE IF NOT EXISTS db_catalog (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  instance_id  BIGINT       NOT NULL,
  db_name      VARCHAR(64)  NOT NULL,
  description  VARCHAR(255) NULL,
  created_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_db_catalog_instance_name (instance_id, db_name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
