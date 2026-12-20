-- ============================================================
-- 001: 系统初版 schema —— 建表
--
-- 初始 admin 账号不在这里插入：
-- BCrypt 哈希无法靠 SQL 生成（每次加盐结果不同），
-- 改由 AdminInitializer 在应用启动时用 BCryptPasswordEncoder 生成，
-- 见 server/src/main/java/com/aiops/auth/AdminInitializer.java
--
-- 执行：mysql -uroot -proot < sql/001_schema_and_seed.sql
-- ============================================================

CREATE DATABASE IF NOT EXISTS aiops
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS sys_user (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    username    VARCHAR(64)  NOT NULL                COMMENT '登录名，全局唯一',
    password    VARCHAR(100) NOT NULL                COMMENT 'BCrypt 哈希，不存明文',
    nickname    VARCHAR(64)  DEFAULT NULL            COMMENT '显示名',
    status      TINYINT      NOT NULL DEFAULT 1      COMMENT '1=启用 0=禁用 2=已删除（用户名保留）',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sys_user_username (username)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '系统用户';
