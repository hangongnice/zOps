-- zOps Flyway V117 Baseline Full Schema (generated from sql/001..117 via MySQL 8.0)
-- Fresh databases run this baseline directly; existing databases use baseline-on-migrate=true (baseline-version=117).

-- MySQL dump 10.13  Distrib 8.0.45, for Win64 (x86_64)
--
-- Host: 127.0.0.1    Database: aiops
-- ------------------------------------------------------
-- Server version	8.0.45

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Table structure for table `agent_attachment`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `agent_attachment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `owner_id` bigint NOT NULL,
  `session_id` bigint DEFAULT NULL,
  `file_name` varchar(200) NOT NULL,
  `content_type` varchar(64) NOT NULL,
  `size` bigint NOT NULL,
  `sha256` varchar(64) DEFAULT NULL,
  `stored_path` varchar(1024) NOT NULL,
  `extracted_path` varchar(1024) DEFAULT NULL,
  `page_index_path` varchar(1024) DEFAULT NULL,
  `char_count` bigint NOT NULL DEFAULT '0',
  `page_count` int NOT NULL DEFAULT '0',
  `parse_status` varchar(16) NOT NULL,
  `created_at` datetime(3) NOT NULL,
  `upload_id` varchar(36) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_attachment_upload` (`upload_id`),
  KEY `idx_attachment_owner` (`owner_id`,`created_at`),
  KEY `idx_attachment_parse` (`parse_status`,`created_at`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `agent_attachment`
--

/*!40000 ALTER TABLE `agent_attachment` DISABLE KEYS */;
/*!40000 ALTER TABLE `agent_attachment` ENABLE KEYS */;

--
-- Table structure for table `agent_message`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `agent_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `session_id` bigint NOT NULL,
  `seq` bigint NOT NULL,
  `role` varchar(32) NOT NULL,
  `message_json` mediumtext NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_agent_message_session_seq` (`session_id`,`seq`),
  KEY `idx_agent_message_session_role_seq` (`session_id`,`role`,`seq`),
  CONSTRAINT `fk_agent_message_session` FOREIGN KEY (`session_id`) REFERENCES `agent_session` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `agent_message`
--

/*!40000 ALTER TABLE `agent_message` DISABLE KEYS */;
/*!40000 ALTER TABLE `agent_message` ENABLE KEYS */;

--
-- Table structure for table `agent_session`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `agent_session` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `title` varchar(120) COLLATE utf8mb4_general_ci NOT NULL COMMENT '会话标题，取自第一句提问',
  `host_id` bigint DEFAULT NULL COMMENT '会话锚定的主机',
  `group_id` bigint DEFAULT NULL COMMENT '所选业务对象 id',
  `workspace_id` bigint DEFAULT NULL COMMENT '所属工作区；NULL 表示未分组',
  `task_mode` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'DIAGNOSE' COMMENT 'DIAGNOSE=排障 / DEPLOY=部署',
  `collab_mode` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'SOLO' COMMENT 'SOLO=单人 / PANEL=专家团',
  `model_used` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '本次会话使用的模型名',
  `transcript` mediumtext COLLATE utf8mb4_general_ci COMMENT '完整对话记录 JSON',
  `status` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
  `round_count` int DEFAULT NULL COMMENT '已进行的对话轮次',
  `created_by` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `active_expert_key` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `message_format` int NOT NULL DEFAULT '0',
  `next_message_seq` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  KEY `idx_session_updated` (`updated_at`),
  KEY `idx_session_user` (`created_by`),
  KEY `idx_session_workspace` (`workspace_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='对话式 Agent 的会话';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `agent_session`
--

/*!40000 ALTER TABLE `agent_session` DISABLE KEYS */;
/*!40000 ALTER TABLE `agent_session` ENABLE KEYS */;

--
-- Table structure for table `agent_session_event`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `agent_session_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `session_id` bigint NOT NULL,
  `event_type` varchar(32) NOT NULL,
  `payload` mediumtext NOT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_session_event` (`session_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `agent_session_event`
--

/*!40000 ALTER TABLE `agent_session_event` DISABLE KEYS */;
/*!40000 ALTER TABLE `agent_session_event` ENABLE KEYS */;

--
-- Table structure for table `alert_diagnosis`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `alert_diagnosis` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `alert_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `status` varchar(16) NOT NULL,
  `session_id` bigint DEFAULT NULL,
  `summary` varchar(1000) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_alert_diagnosis_user` (`user_id`,`alert_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `alert_diagnosis`
--

/*!40000 ALTER TABLE `alert_diagnosis` DISABLE KEYS */;
/*!40000 ALTER TABLE `alert_diagnosis` ENABLE KEYS */;

--
-- Table structure for table `alert_push_delivery`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `alert_push_delivery` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `alert_id` bigint NOT NULL,
  `owner_id` bigint NOT NULL,
  `priority` varchar(2) NOT NULL,
  `channel_id` varchar(36) NOT NULL,
  `provider` varchar(12) NOT NULL,
  `recipient` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `generation` bigint NOT NULL,
  `content` varchar(650) NOT NULL,
  `state` varchar(12) NOT NULL,
  `reason` varchar(160) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `next_attempt_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_alert_push_event` (`alert_id`,`channel_id`,`recipient`),
  KEY `ix_alert_dispatch` (`state`,`priority`,`id`),
  KEY `ix_alert_receipts` (`owner_id`,`id`),
  CONSTRAINT `fk_alert_push_owner` FOREIGN KEY (`owner_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `alert_push_delivery`
--

/*!40000 ALTER TABLE `alert_push_delivery` DISABLE KEYS */;
/*!40000 ALTER TABLE `alert_push_delivery` ENABLE KEYS */;

--
-- Table structure for table `alert_push_route`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `alert_push_route` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `owner_id` bigint NOT NULL,
  `priority` varchar(2) NOT NULL,
  `channel_id` varchar(36) NOT NULL,
  `provider` varchar(12) NOT NULL,
  `recipient` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `generation` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_alert_push_route` (`owner_id`,`priority`,`channel_id`,`recipient`),
  KEY `ix_alert_routes_priority` (`priority`),
  KEY `fk_alert_route_channel` (`channel_id`),
  CONSTRAINT `fk_alert_route_channel` FOREIGN KEY (`channel_id`) REFERENCES `message_gateway_channel` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `alert_push_route`
--

/*!40000 ALTER TABLE `alert_push_route` DISABLE KEYS */;
/*!40000 ALTER TABLE `alert_push_route` ENABLE KEYS */;

--
-- Table structure for table `alert_rule`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `alert_rule` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(64) NOT NULL,
  `metric` varchar(32) NOT NULL COMMENT 'cpu / mem / disk / load1',
  `comparator` varchar(4) NOT NULL DEFAULT 'gt' COMMENT 'gt / ge / lt / le',
  `threshold` decimal(10,2) NOT NULL,
  `duration_count` int NOT NULL DEFAULT '3' COMMENT '连续 N 次越线才触发，1=立即',
  `level` varchar(16) NOT NULL DEFAULT 'warning' COMMENT 'warning / critical',
  `scope` varchar(16) NOT NULL DEFAULT 'all' COMMENT 'all / hosts',
  `target_ids` varchar(1024) DEFAULT NULL COMMENT 'scope=hosts 时的 host.id，逗号分隔',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `created_by` varchar(64) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `updated_at` datetime(3) NOT NULL,
  `priority` varchar(2) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_alert_rule_enabled` (`enabled`,`metric`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='指标告警规则';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `alert_rule`
--

/*!40000 ALTER TABLE `alert_rule` DISABLE KEYS */;
INSERT INTO `alert_rule` (`id`, `name`, `metric`, `comparator`, `threshold`, `duration_count`, `level`, `scope`, `target_ids`, `enabled`, `created_by`, `created_at`, `updated_at`, `priority`) VALUES (1,'CPU 使用率过高','cpu','gt',85.00,3,'warning','all',NULL,1,'system','2026-12-02 18:00:25.698','2026-12-02 18:00:25.698',NULL),(2,'内存使用率过高','mem','gt',90.00,3,'warning','all',NULL,1,'system','2026-12-02 18:00:25.702','2026-12-02 18:00:25.702',NULL),(3,'磁盘使用率过高','disk','gt',90.00,1,'critical','all',NULL,1,'system','2026-12-02 18:00:25.706','2026-12-02 18:00:25.706',NULL);
/*!40000 ALTER TABLE `alert_rule` ENABLE KEYS */;

--
-- Table structure for table `batch_host_result`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `batch_host_result` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `batch_id` bigint NOT NULL,
  `host_id` bigint DEFAULT NULL COMMENT '主机删除后置空，历史仍保留',
  `host_name` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '当时的显示名',
  `host_addr` varchar(160) COLLATE utf8mb4_general_ci NOT NULL COMMENT '当时的地址，便于事后追溯',
  `ok` tinyint NOT NULL DEFAULT '0' COMMENT '是否执行成功（连接成功且退出码为0）',
  `exit_code` int DEFAULT NULL,
  `stdout` mediumtext COLLATE utf8mb4_general_ci,
  `stderr` mediumtext COLLATE utf8mb4_general_ci,
  `exec_ms` int DEFAULT NULL,
  `error_message` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '连接/执行层面的错误',
  `created_at` datetime NOT NULL,
  `run_state` varchar(12) COLLATE utf8mb4_general_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_bhr_batch_host` (`batch_id`,`host_id`),
  KEY `idx_bhr_batch` (`batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='批量执行中每台主机的单独结果';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `batch_host_result`
--

/*!40000 ALTER TABLE `batch_host_result` DISABLE KEYS */;
/*!40000 ALTER TABLE `batch_host_result` ENABLE KEYS */;

--
-- Table structure for table `batch_task`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `batch_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `question` varchar(500) COLLATE utf8mb4_general_ci NOT NULL COMMENT '用户原始提问',
  `command` varchar(2000) COLLATE utf8mb4_general_ci NOT NULL COMMENT '实际在所有主机上执行的命令',
  `mode` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'AI=模型选命令 / DIRECT=用户直接给命令',
  `host_count` int NOT NULL COMMENT '目标主机数',
  `ok_count` int DEFAULT NULL COMMENT '执行成功的主机数',
  `status` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'RUNNING/SUCCESS/FAILED',
  `ai_summary` mediumtext COLLATE utf8mb4_general_ci COMMENT '模型对全部结果的汇总',
  `error_message` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `model_used` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `total_ms` int DEFAULT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `created_at` datetime NOT NULL,
  `finished_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_batch_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='一次批量执行';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `batch_task`
--

/*!40000 ALTER TABLE `batch_task` DISABLE KEYS */;
/*!40000 ALTER TABLE `batch_task` ENABLE KEYS */;

--
-- Table structure for table `command_audit`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `command_audit` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `host_id` bigint DEFAULT NULL COMMENT '主机被删后仍保留审计，故不设外键约束',
  `operator` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '触发者：登录用户名',
  `command` text COLLATE utf8mb4_general_ci NOT NULL COMMENT '原始命令全文',
  `source` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'MANUAL=人工输入 / AGENT=AI 自动',
  `allowed` tinyint NOT NULL DEFAULT '1' COMMENT '是否通过 CommandGuard',
  `reject_reason` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `exit_code` int DEFAULT NULL,
  `stdout` mediumtext COLLATE utf8mb4_general_ci,
  `stderr` mediumtext COLLATE utf8mb4_general_ci,
  `duration_ms` int DEFAULT NULL,
  `created_at` datetime NOT NULL,
  `prev_hash` char(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '上一条的 entry_hash；链首为 NULL',
  `entry_hash` char(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '本条记录的 SHA-256',
  `team_id` bigint DEFAULT NULL COMMENT '所属团队 ID（NULL=个人操作）',
  `hash_version` int DEFAULT NULL COMMENT '哈希算法版本，NULL 为旧版',
  PRIMARY KEY (`id`),
  KEY `idx_audit_host_created` (`host_id`,`created_at`),
  KEY `idx_audit_operator` (`operator`),
  KEY `idx_audit_created` (`created_at`),
  KEY `idx_audit_source_created` (`source`,`created_at`),
  KEY `idx_audit_op_result_created` (`operator`,`allowed`,`created_at`),
  KEY `idx_audit_team` (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='命令执行审计（只增不改不删）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `command_audit`
--

/*!40000 ALTER TABLE `command_audit` DISABLE KEYS */;
/*!40000 ALTER TABLE `command_audit` ENABLE KEYS */;

--
-- Table structure for table `compose_template`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `compose_template` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `content` mediumtext COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `owner_id` bigint DEFAULT NULL,
  `team_id` bigint DEFAULT NULL,
  `name_scope` varchar(32) COLLATE utf8mb4_unicode_ci GENERATED ALWAYS AS ((case when (`team_id` is not null) then concat(_utf8mb4't:',`team_id`) else concat(_utf8mb4'u:',coalesce(`owner_id`,0)) end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_compose_template_scope_name` (`name_scope`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `compose_template`
--

/*!40000 ALTER TABLE `compose_template` DISABLE KEYS */;
/*!40000 ALTER TABLE `compose_template` ENABLE KEYS */;

--
-- Table structure for table `container_record`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `container_record` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  `host_id` bigint NOT NULL COMMENT '目标主机',
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '容器名（docker run --name）',
  `image` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '镜像名 [registry/]repo[:tag]',
  `ports` text COLLATE utf8mb4_unicode_ci COMMENT '端口映射，一行一条 hostPort:containerPort',
  `volumes` text COLLATE utf8mb4_unicode_ci COMMENT '挂载，一行一条 hostPath:containerPath',
  `env` text COLLATE utf8mb4_unicode_ci COMMENT '环境变量，一行一条 KEY=VALUE',
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '创建人账号（冗余保存，账号删除后仍可追溯）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `note` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`id`),
  KEY `idx_container_record_host` (`host_id`,`created_at`),
  KEY `idx_container_record_creator` (`created_by`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台创建的容器记录（状态以 docker 为准）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `container_record`
--

/*!40000 ALTER TABLE `container_record` DISABLE KEYS */;
/*!40000 ALTER TABLE `container_record` ENABLE KEYS */;

--
-- Table structure for table `db_catalog`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `db_catalog` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `instance_id` bigint NOT NULL,
  `db_name` varchar(64) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_db_catalog_instance_name` (`instance_id`,`db_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `db_catalog`
--

/*!40000 ALTER TABLE `db_catalog` DISABLE KEYS */;
/*!40000 ALTER TABLE `db_catalog` ENABLE KEYS */;

--
-- Table structure for table `db_instance`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `db_instance` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(64) NOT NULL COMMENT '展示名称',
  `host_id` bigint NOT NULL COMMENT 'host.id，数据库所在主机',
  `engine` varchar(16) NOT NULL COMMENT 'mysql / postgres',
  `port` int NOT NULL COMMENT '监听端口',
  `db_user` varchar(64) NOT NULL COMMENT '登录账号',
  `password_enc` text NOT NULL COMMENT 'AES-GCM 加密后的口令',
  `note` varchar(255) DEFAULT NULL COMMENT '备注',
  `created_by` varchar(64) NOT NULL COMMENT '登记人用户名',
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_db_instance_host` (`host_id`),
  KEY `idx_db_instance_owner` (`created_by`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数据库实例登记';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `db_instance`
--

/*!40000 ALTER TABLE `db_instance` DISABLE KEYS */;
/*!40000 ALTER TABLE `db_instance` ENABLE KEYS */;

--
-- Table structure for table `deploy_grant`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `deploy_grant` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '申请人',
  `status` varchar(16) NOT NULL COMMENT 'PENDING/APPROVED/REJECTED/EXPIRED/REVOKED',
  `purpose` varchar(500) NOT NULL COMMENT '申请用途',
  `requested_start` datetime DEFAULT NULL COMMENT '期望开始时间，NULL=尽快',
  `requested_hours` int DEFAULT NULL COMMENT '期望时长（小时），NULL 或 0=由管理员决定',
  `plan_text` text COMMENT '施工计划（Markdown）',
  `requested_at` datetime NOT NULL COMMENT '申请时间',
  `reviewed_by` varchar(64) DEFAULT NULL COMMENT '审批人',
  `reviewed_at` datetime DEFAULT NULL COMMENT '审批时间',
  `review_note` varchar(500) DEFAULT NULL COMMENT '拒绝理由 / 审批备注',
  `expires_at` datetime DEFAULT NULL COMMENT '到期时间，NULL 表示永久',
  `scope` varchar(16) NOT NULL DEFAULT 'ALL' COMMENT 'ALL=全部主机 / HOSTS=指定主机',
  `host_ids` text COMMENT 'scope=HOSTS 时的主机 id，逗号分隔',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_user_status` (`user_id`,`status`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='部署权限申请与授权';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `deploy_grant`
--

/*!40000 ALTER TABLE `deploy_grant` DISABLE KEYS */;
/*!40000 ALTER TABLE `deploy_grant` ENABLE KEYS */;

--
-- Table structure for table `diagnosis_report`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `diagnosis_report` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` bigint NOT NULL,
  `severity` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT '高危/中危/低危',
  `root_cause` text COLLATE utf8mb4_general_ci NOT NULL,
  `evidence` mediumtext COLLATE utf8mb4_general_ci,
  `fix_command` text COLLATE utf8mb4_general_ci COMMENT '模型给的修复命令，NULL=不认为需要修',
  `confidence` varchar(8) COLLATE utf8mb4_general_ci NOT NULL COMMENT '高/中/低',
  `fix_status` varchar(16) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT 'NOT_APPLIED/APPLIED/FAILED/VERIFIED',
  `fix_verify` mediumtext COLLATE utf8mb4_general_ci COMMENT '修复后的自动复查结果',
  `created_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_report_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='诊断报告';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `diagnosis_report`
--

/*!40000 ALTER TABLE `diagnosis_report` DISABLE KEYS */;
/*!40000 ALTER TABLE `diagnosis_report` ENABLE KEYS */;

--
-- Table structure for table `diagnosis_step`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `diagnosis_step` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_id` bigint NOT NULL,
  `step_no` int NOT NULL COMMENT '第几步',
  `step_name` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `command` text COLLATE utf8mb4_general_ci NOT NULL COMMENT '变量替换后、实际执行的命令',
  `raw_command` varchar(2000) COLLATE utf8mb4_general_ci NOT NULL COMMENT '替换前的原始命令模板，便于复现',
  `stdout` mediumtext COLLATE utf8mb4_general_ci,
  `stderr` mediumtext COLLATE utf8mb4_general_ci,
  `exit_code` int DEFAULT NULL,
  `interpretation` varchar(4000) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '模型对这一步输出的解读',
  `llm_ms` int DEFAULT NULL COMMENT '这一步的模型耗时',
  `exec_ms` int DEFAULT NULL COMMENT '这一步的命令执行耗时',
  `created_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_step_task_no` (`task_id`,`step_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='诊断的每一步（推理过程留痕）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `diagnosis_step`
--

/*!40000 ALTER TABLE `diagnosis_step` DISABLE KEYS */;
/*!40000 ALTER TABLE `diagnosis_step` ENABLE KEYS */;

--
-- Table structure for table `diagnosis_task`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `diagnosis_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `host_id` bigint NOT NULL,
  `fault_type` varchar(32) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'SERVICE_DOWN 等，对应剧本标识',
  `question` varchar(500) COLLATE utf8mb4_general_ci NOT NULL COMMENT '用户原始提问',
  `params_json` varchar(1000) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '剧本变量，如 {"service":"nginx"}',
  `status` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'RUNNING/SUCCESS/FAILED/ABORTED',
  `error_message` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `model_used` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '实际使用的模型名',
  `provider_used` varchar(32) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `total_ms` int DEFAULT NULL,
  `step_count` int DEFAULT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `created_at` datetime NOT NULL,
  `finished_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_task_host_created` (`host_id`,`created_at`),
  KEY `idx_task_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='一次诊断任务';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `diagnosis_task`
--

/*!40000 ALTER TABLE `diagnosis_task` DISABLE KEYS */;
/*!40000 ALTER TABLE `diagnosis_task` ENABLE KEYS */;

--
-- Table structure for table `fault_memory`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `fault_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `symptom` text NOT NULL COMMENT '症状描述（检索用）',
  `root_cause` text NOT NULL COMMENT '根因',
  `fix_command` text COMMENT '建议修复命令',
  `verify_command` text COMMENT '复查命令',
  `source_session_id` bigint DEFAULT NULL,
  `host_id` bigint DEFAULT NULL,
  `fingerprint` char(64) NOT NULL COMMENT '症状+根因的 SHA-256',
  `hit_count` int NOT NULL DEFAULT '0',
  `success_count` int NOT NULL DEFAULT '0',
  `failure_count` int NOT NULL DEFAULT '0',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `owner_id` bigint DEFAULT NULL,
  `verified` int NOT NULL DEFAULT '0',
  `verification_note` varchar(1000) DEFAULT NULL,
  `team_id` bigint DEFAULT NULL COMMENT '所属运维组，NULL 为个人记忆',
  `applicability` text,
  `learning_steps` text,
  `evidence` text,
  `revision` int NOT NULL DEFAULT '1',
  `row_version` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_fault_fingerprint` (`fingerprint`),
  KEY `idx_fault_enabled` (`enabled`,`updated_at`),
  KEY `idx_fault_owner_updated_id` (`owner_id`,`updated_at`,`id`),
  KEY `idx_fault_memory_team` (`team_id`,`updated_at`),
  FULLTEXT KEY `ft_fault_symptom` (`symptom`) /*!50100 WITH PARSER `ngram` */ 
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='故障经验库';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `fault_memory`
--

/*!40000 ALTER TABLE `fault_memory` DISABLE KEYS */;
/*!40000 ALTER TABLE `fault_memory` ENABLE KEYS */;

--
-- Table structure for table `file_favorite`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `file_favorite` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  `username` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '收藏人（按账号隔离）',
  `host_id` bigint NOT NULL COMMENT '所属主机',
  `path` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '目标机上的绝对路径',
  `name` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '展示名称',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收藏时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_favorite_path` (`username`,`host_id`,`path`(700)),
  KEY `idx_file_favorite_user` (`username`,`host_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文件收藏夹（按账号隔离）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `file_favorite`
--

/*!40000 ALTER TABLE `file_favorite` DISABLE KEYS */;
/*!40000 ALTER TABLE `file_favorite` ENABLE KEYS */;

--
-- Table structure for table `file_remark`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `file_remark` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  `host_id` bigint NOT NULL COMMENT '所属主机',
  `path` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '目标机上的绝对路径',
  `remark` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '备注内容',
  `updated_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '最后修改人',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最后修改时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_remark_path` (`host_id`,`path`(700))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文件备注（按主机共享）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `file_remark`
--

/*!40000 ALTER TABLE `file_remark` DISABLE KEYS */;
/*!40000 ALTER TABLE `file_remark` ENABLE KEYS */;

--
-- Table structure for table `file_share`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `file_share` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '共享项 ID',
  `host_id` bigint NOT NULL COMMENT '目标主机',
  `kind` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'SMB / WEBDAV / FTP',
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '共享名（SMB 的 [name]）',
  `path` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '共享目录（绝对路径）',
  `readonly` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1=只读 0=可写',
  `account` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '允许访问的账号（SMB 的 valid users）',
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '创建人账号',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_share_host_kind_name` (`host_id`,`kind`,`name`),
  KEY `idx_file_share_host` (`host_id`,`kind`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台托管的文件共享项';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `file_share`
--

/*!40000 ALTER TABLE `file_share` DISABLE KEYS */;
/*!40000 ALTER TABLE `file_share` ENABLE KEYS */;

--
-- Table structure for table `full_auto_access_request`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `full_auto_access_request` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `username` varchar(64) NOT NULL,
  `reason` varchar(500) NOT NULL,
  `requested_hours` int DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `reviewer_id` bigint DEFAULT NULL,
  `reviewer_name` varchar(64) DEFAULT NULL,
  `review_note` varchar(500) DEFAULT NULL,
  `reviewed_at` datetime DEFAULT NULL,
  `expires_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_full_auto_req_status` (`status`,`created_at`),
  KEY `idx_full_auto_req_user` (`user_id`,`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `full_auto_access_request`
--

/*!40000 ALTER TABLE `full_auto_access_request` DISABLE KEYS */;
/*!40000 ALTER TABLE `full_auto_access_request` ENABLE KEYS */;

--
-- Table structure for table `host`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `host` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '显示名',
  `host` varchar(128) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'IP 或域名',
  `port` int NOT NULL DEFAULT '22',
  `username` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `password_enc` varbinary(512) NOT NULL COMMENT 'AES-256-GCM 密文：[12B IV][密文+16B tag] 的 Base64',
  `os_desc` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '连通后自动探测填写',
  `host_key_type` varchar(32) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '如 ssh-ed25519',
  `host_key_fp` varchar(160) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '首次连接时记录，之后每次比对',
  `note` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '创建人用户名；为空表示历史数据',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `env` varchar(32) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '环境：prod/pre/test/dev 或自定义',
  `room` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '机房 / 区域',
  `tags` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '标签，逗号分隔',
  `owner` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '负责人（用户名或姓名）',
  `spec_cpu` int DEFAULT NULL COMMENT 'CPU 核数',
  `spec_mem_mb` int DEFAULT NULL COMMENT '内存 MB',
  `spec_disk_gb` int DEFAULT NULL COMMENT '磁盘 GB',
  `expire_at` date DEFAULT NULL COMMENT '到期日，NULL 表示长期',
  `status` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'unknown' COMMENT 'online/offline/unknown',
  `last_check_at` datetime(3) DEFAULT NULL COMMENT '最近一次可达性探测时间',
  `last_check_error` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '最近一次探测失败原因',
  `team_id` bigint DEFAULT NULL COMMENT '所属团队 ID（NULL=个人主机）',
  `probe_failures` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_host_host_port_username` (`host`,`port`,`username`),
  KEY `idx_host_owner` (`created_by`,`id`),
  KEY `idx_host_env_status` (`env`,`status`),
  KEY `idx_host_team` (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='被诊断主机';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `host`
--

/*!40000 ALTER TABLE `host` DISABLE KEYS */;
/*!40000 ALTER TABLE `host` ENABLE KEYS */;

--
-- Table structure for table `host_group`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `host_group` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '对象名称，如「官网系统」',
  `description` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '用途说明',
  `type` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'GROUP' COMMENT 'GROUP=业务对象 / CLUSTER=逻辑集群',
  `created_by` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '创建人用户名',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_host_group_owner` (`created_by`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='业务对象（主机分组）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `host_group`
--

/*!40000 ALTER TABLE `host_group` DISABLE KEYS */;
/*!40000 ALTER TABLE `host_group` ENABLE KEYS */;

--
-- Table structure for table `host_group_member`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `host_group_member` (
  `group_id` bigint NOT NULL,
  `host_id` bigint NOT NULL,
  PRIMARY KEY (`group_id`,`host_id`),
  KEY `idx_host_group_member_host` (`host_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='业务对象与主机的关联';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `host_group_member`
--

/*!40000 ALTER TABLE `host_group_member` DISABLE KEYS */;
/*!40000 ALTER TABLE `host_group_member` ENABLE KEYS */;

--
-- Table structure for table `host_metric`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `host_metric` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `host_id` bigint NOT NULL COMMENT 'host.id',
  `collected_at` datetime(3) NOT NULL COMMENT '采样时刻',
  `cpu_pct` decimal(5,2) DEFAULT NULL COMMENT 'CPU 使用率 %',
  `mem_pct` decimal(5,2) DEFAULT NULL COMMENT '内存使用率 %',
  `disk_pct` decimal(5,2) DEFAULT NULL COMMENT '根分区使用率 %',
  `load1` decimal(7,2) DEFAULT NULL COMMENT '1 分钟负载',
  `net_rx_bytes` bigint DEFAULT NULL COMMENT '累计接收字节',
  `net_tx_bytes` bigint DEFAULT NULL COMMENT '累计发送字节',
  `disk_read_bytes` bigint DEFAULT NULL COMMENT '整盘累计读字节',
  `disk_write_bytes` bigint DEFAULT NULL COMMENT '整盘累计写字节',
  `disk_reads` bigint DEFAULT NULL COMMENT '整盘累计读次数',
  `disk_writes` bigint DEFAULT NULL COMMENT '整盘累计写次数',
  `load5` decimal(7,2) DEFAULT NULL COMMENT '5 分钟负载',
  `load15` decimal(7,2) DEFAULT NULL COMMENT '15 分钟负载',
  `mem_total_bytes` bigint DEFAULT NULL COMMENT '内存总量字节',
  `mem_used_bytes` bigint DEFAULT NULL COMMENT '已用内存字节',
  `mem_available_bytes` bigint DEFAULT NULL COMMENT '可用内存字节',
  `swap_total_bytes` bigint DEFAULT NULL COMMENT 'Swap 总量字节',
  `swap_used_bytes` bigint DEFAULT NULL COMMENT 'Swap 已用字节',
  `disk_total_bytes` bigint DEFAULT NULL COMMENT '根分区总量字节',
  `disk_used_bytes` bigint DEFAULT NULL COMMENT '根分区已用字节',
  `cpu_model` varchar(128) DEFAULT NULL COMMENT 'CPU 型号',
  `cpu_cores` int DEFAULT NULL COMMENT '逻辑核心数',
  `net_json` text COMMENT '按网卡的累计收发字节 JSON',
  `disk_json` text COMMENT '按整盘的累计读写计数 JSON',
  PRIMARY KEY (`id`),
  KEY `idx_host_metric_time` (`host_id`,`collected_at`),
  KEY `idx_host_metric_cleanup_time` (`collected_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='主机指标时序采样';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `host_metric`
--

/*!40000 ALTER TABLE `host_metric` DISABLE KEYS */;
/*!40000 ALTER TABLE `host_metric` ENABLE KEYS */;

--
-- Table structure for table `inspection_policy`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `inspection_policy` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(120) NOT NULL COMMENT '策略名',
  `host_ids` text NOT NULL COMMENT '逗号分隔的主机 ID',
  `focus` text NOT NULL COMMENT '自然语言关注点',
  `cron_expr` varchar(64) NOT NULL COMMENT '归一后的 6 段 cron',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `mail_notify` tinyint NOT NULL DEFAULT '1' COMMENT '异常时发送邮件',
  `created_by` varchar(64) NOT NULL,
  `last_run_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `creation_key` varchar(36) DEFAULT NULL,
  `creation_fingerprint` char(64) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_inspection_policy_owner_request` (`created_by`,`creation_key`),
  KEY `idx_policy_enabled` (`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 巡检策略';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `inspection_policy`
--

/*!40000 ALTER TABLE `inspection_policy` DISABLE KEYS */;
/*!40000 ALTER TABLE `inspection_policy` ENABLE KEYS */;

--
-- Table structure for table `inspection_run`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `inspection_run` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `policy_id` bigint NOT NULL,
  `host_id` bigint NOT NULL,
  `session_id` bigint DEFAULT NULL COMMENT '对应的诊断会话',
  `started_at` datetime NOT NULL,
  `finished_at` datetime DEFAULT NULL,
  `status` varchar(16) NOT NULL COMMENT 'NORMAL / ABNORMAL / FAILED',
  `severity` varchar(16) DEFAULT NULL COMMENT 'high / medium / low / none',
  `summary` varchar(1000) DEFAULT NULL,
  `notified_at` datetime DEFAULT NULL,
  `problem_key` varchar(1000) DEFAULT NULL,
  `recovery_pending` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  KEY `idx_run_host_started` (`host_id`,`started_at`),
  KEY `idx_run_policy_started` (`policy_id`,`started_at`),
  KEY `idx_run_dedup` (`host_id`,`policy_id`,`started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI 巡检执行记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `inspection_run`
--

/*!40000 ALTER TABLE `inspection_run` DISABLE KEYS */;
/*!40000 ALTER TABLE `inspection_run` ENABLE KEYS */;

--
-- Table structure for table `login_log`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `login_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `ip` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `user_agent` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '原始 UA 串',
  `ua_name` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '解析后的设备/浏览器名',
  `address` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'IP 归属地（预留，暂为空）',
  `success` tinyint NOT NULL,
  `reason` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_login_log_created` (`created_at`),
  KEY `idx_login_log_username` (`username`),
  KEY `idx_login_log_user_time` (`username`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `login_log`
--

/*!40000 ALTER TABLE `login_log` DISABLE KEYS */;
/*!40000 ALTER TABLE `login_log` ENABLE KEYS */;

--
-- Table structure for table `mail_outbox`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_outbox` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `event_type` varchar(16) DEFAULT NULL,
  `subject_enc` text NOT NULL,
  `body_enc` mediumtext NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `attempts` int NOT NULL DEFAULT '0',
  `next_attempt_at` datetime(6) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `finished_at` datetime(6) DEFAULT NULL,
  `source_type` varchar(16) DEFAULT NULL,
  `source_id` bigint DEFAULT NULL,
  `source_host_id` bigint DEFAULT NULL,
  `source_team_id` bigint DEFAULT NULL,
  `source_host_owner` varchar(64) DEFAULT NULL,
  `cancel_reason` varchar(128) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_mail_outbox_due` (`status`,`next_attempt_at`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `mail_outbox`
--

/*!40000 ALTER TABLE `mail_outbox` DISABLE KEYS */;
/*!40000 ALTER TABLE `mail_outbox` ENABLE KEYS */;

--
-- Table structure for table `maintenance_audit`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `maintenance_audit` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `action` varchar(32) NOT NULL,
  `target` varchar(64) NOT NULL,
  `edition` varchar(16) NOT NULL,
  `source` varchar(16) NOT NULL DEFAULT 'console',
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `maintenance_audit`
--

/*!40000 ALTER TABLE `maintenance_audit` DISABLE KEYS */;
/*!40000 ALTER TABLE `maintenance_audit` ENABLE KEYS */;

--
-- Table structure for table `memory_event`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `memory_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `memory_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `team_id` bigint DEFAULT NULL,
  `session_id` bigint DEFAULT NULL,
  `revision` int NOT NULL,
  `action` varchar(24) NOT NULL,
  `note` varchar(1000) NOT NULL,
  `snapshot` text NOT NULL,
  `event_key` varchar(64) NOT NULL,
  `created_at` timestamp(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_memory_event_key` (`event_key`),
  KEY `idx_memory_event_memory` (`memory_id`,`id`),
  KEY `idx_memory_event_user` (`user_id`,`team_id`,`id`),
  KEY `idx_memory_event_team` (`team_id`,`id`),
  KEY `idx_memory_event_session` (`session_id`,`action`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `memory_event`
--

/*!40000 ALTER TABLE `memory_event` DISABLE KEYS */;
/*!40000 ALTER TABLE `memory_event` ENABLE KEYS */;

--
-- Table structure for table `message_gateway_channel`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_gateway_channel` (
  `id` varchar(36) NOT NULL,
  `owner_id` bigint NOT NULL,
  `provider` varchar(12) NOT NULL,
  `app_id` varchar(255) NOT NULL DEFAULT '',
  `app_slot` varchar(64) DEFAULT NULL,
  `secret_data` text,
  `verification_data` text,
  `encrypt_key_data` text,
  `allowed_sender` text NOT NULL,
  `enabled` tinyint(1) NOT NULL DEFAULT '0',
  `generation` bigint NOT NULL DEFAULT '0',
  `poll_cursor` mediumtext,
  `status` varchar(255) NOT NULL,
  `transport_mode` varchar(16) NOT NULL DEFAULT 'webhook',
  `notify_events` varchar(64) NOT NULL DEFAULT 'alert',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_message_gateway_owner` (`owner_id`,`provider`),
  UNIQUE KEY `app_slot` (`app_slot`),
  CONSTRAINT `fk_gateway_owner` FOREIGN KEY (`owner_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `message_gateway_channel`
--

/*!40000 ALTER TABLE `message_gateway_channel` DISABLE KEYS */;
/*!40000 ALTER TABLE `message_gateway_channel` ENABLE KEYS */;

--
-- Table structure for table `message_gateway_delivery`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_gateway_delivery` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `owner_id` bigint NOT NULL,
  `channel_id` varchar(36) NOT NULL,
  `generation` bigint NOT NULL,
  `provider` varchar(12) NOT NULL,
  `recipient` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `category` varchar(16) NOT NULL,
  `event_key` varchar(100) NOT NULL,
  `host_id` bigint NOT NULL,
  `approval_id` bigint DEFAULT NULL,
  `content` text NOT NULL,
  `state` varchar(12) NOT NULL,
  `reason` varchar(160) NOT NULL,
  `attempts` int NOT NULL,
  `created_ms` bigint NOT NULL,
  `updated_ms` bigint NOT NULL,
  `next_ms` bigint NOT NULL,
  `expires_ms` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_home_event` (`channel_id`,`category`,`event_key`,`recipient`),
  KEY `ix_home_due` (`state`,`next_ms`,`id`),
  KEY `ix_home_receipt` (`owner_id`,`id`),
  CONSTRAINT `fk_home_delivery_owner` FOREIGN KEY (`owner_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `message_gateway_delivery`
--

/*!40000 ALTER TABLE `message_gateway_delivery` DISABLE KEYS */;
/*!40000 ALTER TABLE `message_gateway_delivery` ENABLE KEYS */;

--
-- Table structure for table `message_gateway_message`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_gateway_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `channel_id` varchar(36) NOT NULL,
  `event_key` varchar(64) NOT NULL,
  `generation` bigint NOT NULL,
  `inbound_id` varchar(255) NOT NULL,
  `sender` varchar(255) NOT NULL,
  `thread_id` varchar(255) NOT NULL,
  `reply_context` text,
  `text_data` text NOT NULL,
  `answer_data` text,
  `state` varchar(16) NOT NULL,
  `created_ms` bigint NOT NULL,
  `updated_ms` bigint NOT NULL,
  `media_json` mediumtext,
  `urgent` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_gateway_event` (`channel_id`,`event_key`),
  KEY `ix_gateway_queue` (`state`,`id`),
  KEY `ix_gateway_channel_history` (`channel_id`,`generation`,`id`),
  KEY `ix_gateway_recent` (`channel_id`,`created_ms`),
  CONSTRAINT `fk_gateway_channel` FOREIGN KEY (`channel_id`) REFERENCES `message_gateway_channel` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `message_gateway_message`
--

/*!40000 ALTER TABLE `message_gateway_message` DISABLE KEYS */;
/*!40000 ALTER TABLE `message_gateway_message` ENABLE KEYS */;

--
-- Table structure for table `message_gateway_thread`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `message_gateway_thread` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `channel_id` varchar(36) NOT NULL,
  `generation` bigint NOT NULL,
  `sender` varchar(255) NOT NULL,
  `thread_id` varchar(255) NOT NULL,
  `agent_session_id` bigint DEFAULT NULL,
  `host_id` bigint DEFAULT NULL,
  `group_id` bigint DEFAULT NULL,
  `task_mode` varchar(16) NOT NULL DEFAULT 'DIAGNOSE',
  `last_alert_id` bigint DEFAULT NULL,
  `last_alert_host_id` bigint DEFAULT NULL,
  `last_alert_summary` text,
  `last_alert_ms` bigint NOT NULL DEFAULT '0',
  `updated_ms` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_gw_thread` (`channel_id`,`generation`,`sender`,`thread_id`),
  KEY `ix_gw_thread_session` (`agent_session_id`),
  CONSTRAINT `fk_gw_thread_channel` FOREIGN KEY (`channel_id`) REFERENCES `message_gateway_channel` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `message_gateway_thread`
--

/*!40000 ALTER TABLE `message_gateway_thread` DISABLE KEYS */;
/*!40000 ALTER TABLE `message_gateway_thread` ENABLE KEYS */;

--
-- Table structure for table `notification`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `notification` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '接收人',
  `title` varchar(120) NOT NULL,
  `content` mediumtext COMMENT '正文（富文本 HTML）',
  `type` varchar(32) NOT NULL DEFAULT 'SYSTEM' COMMENT 'DEPLOY_GRANT / SYSTEM',
  `is_read` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL,
  `announcement_id` varchar(36) DEFAULT NULL,
  `team_id` bigint DEFAULT NULL COMMENT '所属团队 ID（NULL=个人通知）',
  `scope` enum('PERSONAL','TEAM') NOT NULL DEFAULT 'PERSONAL' COMMENT '通知范围',
  `content_format` varchar(16) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_user_read` (`user_id`,`is_read`),
  KEY `idx_notice_announcement` (`announcement_id`),
  KEY `idx_notice_user_id` (`user_id`,`id`),
  KEY `idx_notification_team` (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='站内通知';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `notification`
--

/*!40000 ALTER TABLE `notification` DISABLE KEYS */;
/*!40000 ALTER TABLE `notification` ENABLE KEYS */;

--
-- Table structure for table `ops_alert`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ops_alert` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `rule_id` bigint NOT NULL,
  `rule_name` varchar(64) NOT NULL COMMENT '触发时的规则名快照',
  `host_id` bigint NOT NULL,
  `host_name` varchar(64) NOT NULL COMMENT '触发时的主机名快照',
  `metric` varchar(32) NOT NULL,
  `value` decimal(10,2) DEFAULT NULL COMMENT '触发时的值',
  `threshold` decimal(10,2) DEFAULT NULL,
  `level` varchar(16) NOT NULL COMMENT 'warning / critical',
  `status` varchar(16) NOT NULL DEFAULT 'open' COMMENT 'open / ack / resolved',
  `fire_count` int NOT NULL DEFAULT '1' COMMENT '同一条告警累加次数',
  `first_at` datetime(3) NOT NULL,
  `last_at` datetime(3) NOT NULL,
  `resolved_at` datetime(3) DEFAULT NULL,
  `ack_by` varchar(64) DEFAULT NULL,
  `ack_at` datetime(3) DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  `active_slot` tinyint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'resolved') then NULL else 1 end)) STORED COMMENT '活动告警槽位：未恢复=1，已恢复=NULL',
  `alert_scope` varchar(16) DEFAULT NULL COMMENT 'PERSONAL/OWNER/TEAM',
  `scope_owner_id` bigint DEFAULT NULL COMMENT '个人范围的账号 ID 快照',
  `scope_team_id` bigint DEFAULT NULL COMMENT '团队范围的团队 ID 快照',
  `priority` varchar(2) DEFAULT NULL,
  `trigger_comparator` varchar(4) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_ops_alert_active` (`rule_id`,`host_id`,`active_slot`),
  KEY `idx_alert_status` (`status`,`last_at`),
  KEY `idx_alert_rule_host` (`rule_id`,`host_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='运维告警记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ops_alert`
--

/*!40000 ALTER TABLE `ops_alert` DISABLE KEYS */;
/*!40000 ALTER TABLE `ops_alert` ENABLE KEYS */;

--
-- Table structure for table `registration_invitation`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `registration_invitation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code_hash` varchar(64) NOT NULL,
  `code_suffix` varchar(4) NOT NULL,
  `created_by` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `used_by` bigint DEFAULT NULL,
  `used_at` datetime(6) DEFAULT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_registration_invitation_code` (`code_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `registration_invitation`
--

/*!40000 ALTER TABLE `registration_invitation` DISABLE KEYS */;
/*!40000 ALTER TABLE `registration_invitation` ENABLE KEYS */;

--
-- Table structure for table `release_package`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_package` (
  `id` char(36) NOT NULL,
  `project_id` char(36) NOT NULL,
  `version` varchar(64) NOT NULL,
  `filename` varchar(200) NOT NULL,
  `digest` char(64) NOT NULL,
  `size_bytes` bigint NOT NULL,
  `uploader` varchar(64) NOT NULL,
  `created_ms` bigint NOT NULL,
  `available` tinyint(1) NOT NULL DEFAULT '1',
  PRIMARY KEY (`id`),
  UNIQUE KEY `release_version` (`project_id`,`version`),
  CONSTRAINT `release_package_ibfk_1` FOREIGN KEY (`project_id`) REFERENCES `release_project` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_package`
--

/*!40000 ALTER TABLE `release_package` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_package` ENABLE KEYS */;

--
-- Table structure for table `release_project`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_project` (
  `id` char(36) NOT NULL,
  `scope_key` varchar(100) NOT NULL,
  `name` varchar(80) NOT NULL,
  `kind` varchar(12) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `release_project_name` (`scope_key`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_project`
--

/*!40000 ALTER TABLE `release_project` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_project` ENABLE KEYS */;

--
-- Table structure for table `release_review`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_review` (
  `run_id` char(36) NOT NULL,
  `immediate_request` tinyint(1) NOT NULL,
  `reviewer_id` bigint DEFAULT NULL,
  `reviewer` varchar(64) DEFAULT NULL,
  `reviewed_ms` bigint DEFAULT NULL,
  `note` varchar(240) DEFAULT NULL,
  PRIMARY KEY (`run_id`),
  CONSTRAINT `release_review_ibfk_1` FOREIGN KEY (`run_id`) REFERENCES `release_run` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_review`
--

/*!40000 ALTER TABLE `release_review` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_review` ENABLE KEYS */;

--
-- Table structure for table `release_run`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_run` (
  `id` char(36) NOT NULL,
  `target_id` char(36) NOT NULL,
  `package_id` char(36) NOT NULL,
  `actor_id` bigint NOT NULL,
  `actor` varchar(64) NOT NULL,
  `scheduled_ms` bigint NOT NULL,
  `started_ms` bigint DEFAULT NULL,
  `ended_ms` bigint DEFAULT NULL,
  `status` varchar(12) NOT NULL,
  `stage` varchar(24) NOT NULL,
  `detail` varchar(500) NOT NULL,
  `active_target` char(36) DEFAULT NULL,
  `recovery` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `release_active_target` (`active_target`),
  KEY `release_due` (`status`,`scheduled_ms`),
  KEY `release_history` (`target_id`,`scheduled_ms`),
  KEY `package_id` (`package_id`),
  CONSTRAINT `release_run_ibfk_1` FOREIGN KEY (`target_id`) REFERENCES `release_target` (`id`),
  CONSTRAINT `release_run_ibfk_2` FOREIGN KEY (`package_id`) REFERENCES `release_package` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_run`
--

/*!40000 ALTER TABLE `release_run` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_run` ENABLE KEYS */;

--
-- Table structure for table `release_target`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_target` (
  `id` char(36) NOT NULL,
  `project_id` char(36) NOT NULL,
  `name` varchar(64) NOT NULL,
  `host_id` bigint NOT NULL,
  `host_binding` char(64) NOT NULL,
  `port` int NOT NULL,
  `inner_port` int NOT NULL,
  `health_path` varchar(160) NOT NULL,
  `last_good` char(36) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `release_env` (`project_id`,`name`),
  UNIQUE KEY `release_host_port` (`host_id`,`port`),
  CONSTRAINT `release_target_ibfk_1` FOREIGN KEY (`project_id`) REFERENCES `release_project` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_target`
--

/*!40000 ALTER TABLE `release_target` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_target` ENABLE KEYS */;

--
-- Table structure for table `release_website_cluster`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_website_cluster` (
  `id` char(36) NOT NULL,
  `project_id` char(36) NOT NULL,
  `group_id` bigint NOT NULL,
  `group_name` varchar(120) NOT NULL,
  `gateway_host_id` bigint NOT NULL,
  `gateway_name` varchar(160) NOT NULL,
  `gateway_address` varchar(255) NOT NULL,
  `gateway_binding` char(64) NOT NULL,
  `listen_port` int NOT NULL,
  `node_port` int NOT NULL,
  `domain` varchar(253) NOT NULL,
  `gateway_slot` varchar(90) DEFAULT NULL,
  `current_request` char(36) DEFAULT NULL,
  `active_request` char(36) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `website_project_group` (`project_id`,`group_id`),
  UNIQUE KEY `website_gateway_slot` (`gateway_slot`),
  CONSTRAINT `release_website_cluster_ibfk_1` FOREIGN KEY (`project_id`) REFERENCES `release_project` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_website_cluster`
--

/*!40000 ALTER TABLE `release_website_cluster` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_website_cluster` ENABLE KEYS */;

--
-- Table structure for table `release_website_node`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_website_node` (
  `request_id` char(36) NOT NULL,
  `target_id` char(36) NOT NULL,
  `host_id` bigint NOT NULL,
  `host_name` varchar(160) NOT NULL,
  `address` varchar(45) NOT NULL,
  `port` int NOT NULL,
  `health_path` varchar(160) NOT NULL,
  `run_id` char(36) DEFAULT NULL,
  `status` varchar(16) NOT NULL,
  `detail` varchar(500) NOT NULL,
  `cleanup_request` char(36) DEFAULT NULL,
  `cleanup_due` bigint DEFAULT NULL,
  `relay_removed` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`request_id`,`target_id`),
  UNIQUE KEY `website_node_host` (`request_id`,`host_id`),
  KEY `website_cleanup_due` (`cleanup_due`),
  KEY `target_id` (`target_id`),
  KEY `run_id` (`run_id`),
  CONSTRAINT `release_website_node_ibfk_1` FOREIGN KEY (`request_id`) REFERENCES `release_website_request` (`id`),
  CONSTRAINT `release_website_node_ibfk_2` FOREIGN KEY (`target_id`) REFERENCES `release_target` (`id`),
  CONSTRAINT `release_website_node_ibfk_3` FOREIGN KEY (`run_id`) REFERENCES `release_run` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_website_node`
--

/*!40000 ALTER TABLE `release_website_node` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_website_node` ENABLE KEYS */;

--
-- Table structure for table `release_website_request`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `release_website_request` (
  `id` char(36) NOT NULL,
  `cluster_id` char(36) NOT NULL,
  `package_id` char(36) DEFAULT NULL,
  `operation` varchar(10) NOT NULL,
  `status` varchar(16) NOT NULL,
  `actor_id` bigint NOT NULL,
  `actor` varchar(64) NOT NULL,
  `reviewer_id` bigint DEFAULT NULL,
  `reviewer` varchar(64) DEFAULT NULL,
  `review_note` varchar(240) DEFAULT NULL,
  `request_hash` char(64) NOT NULL,
  `detail` varchar(500) NOT NULL,
  `updated_ms` bigint NOT NULL,
  PRIMARY KEY (`id`),
  KEY `website_request_status` (`status`,`updated_ms`),
  KEY `cluster_id` (`cluster_id`),
  KEY `package_id` (`package_id`),
  CONSTRAINT `release_website_request_ibfk_1` FOREIGN KEY (`cluster_id`) REFERENCES `release_website_cluster` (`id`),
  CONSTRAINT `release_website_request_ibfk_2` FOREIGN KEY (`package_id`) REFERENCES `release_package` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `release_website_request`
--

/*!40000 ALTER TABLE `release_website_request` DISABLE KEYS */;
/*!40000 ALTER TABLE `release_website_request` ENABLE KEYS */;

--
-- Table structure for table `remediation_task`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `remediation_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `session_id` bigint NOT NULL,
  `report_id` bigint NOT NULL,
  `host_id` bigint NOT NULL,
  `owner_id` bigint NOT NULL,
  `stage` varchar(32) NOT NULL,
  `fix_result` mediumtext,
  `verify_result` mediumtext,
  `message` text,
  `created_at` datetime(6) NOT NULL,
  `finished_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_remediation_report` (`report_id`),
  KEY `idx_remediation_session` (`session_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `remediation_task`
--

/*!40000 ALTER TABLE `remediation_task` DISABLE KEYS */;
/*!40000 ALTER TABLE `remediation_task` ENABLE KEYS */;

--
-- Table structure for table `resource_lock`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `resource_lock` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '锁 ID',
  `resource_type` enum('HOST','INSPECTION','SCHEDULE','GROUP') COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '资源类型',
  `resource_id` bigint NOT NULL COMMENT '资源 ID',
  `user_id` bigint NOT NULL COMMENT '持锁用户 ID',
  `username` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '持锁用户名（冗余，方便显示）',
  `action` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '当前操作描述',
  `locked_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '加锁时间',
  `expires_at` datetime NOT NULL COMMENT '过期时间（自动释放）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_resource` (`resource_type`,`resource_id`),
  KEY `idx_lock_user` (`user_id`),
  KEY `idx_lock_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资源锁表（协作冲突提示）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `resource_lock`
--

/*!40000 ALTER TABLE `resource_lock` DISABLE KEYS */;
/*!40000 ALTER TABLE `resource_lock` ENABLE KEYS */;

--
-- Table structure for table `revoked_token`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `revoked_token` (
  `token_hash` char(64) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  PRIMARY KEY (`token_hash`),
  KEY `idx_revoked_token_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `revoked_token`
--

/*!40000 ALTER TABLE `revoked_token` DISABLE KEYS */;
/*!40000 ALTER TABLE `revoked_token` ENABLE KEYS */;

--
-- Table structure for table `runtime_instance`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `runtime_instance` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `host_id` bigint NOT NULL COMMENT 'host.id，实例所在主机',
  `name` varchar(64) NOT NULL COMMENT '实例名，也是目录名',
  `type` varchar(16) NOT NULL COMMENT 'node / python / java / go / php',
  `version` varchar(32) NOT NULL COMMENT '平台白名单里的版本号',
  `path` varchar(255) NOT NULL COMMENT '实例目录，固定为 /opt/aiops/runtimes/{name}',
  `created_by` varchar(64) NOT NULL COMMENT '创建人用户名',
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_runtime_instance_name` (`host_id`,`name`),
  KEY `idx_runtime_instance_owner` (`created_by`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='运行环境实例登记';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `runtime_instance`
--

/*!40000 ALTER TABLE `runtime_instance` DISABLE KEYS */;
/*!40000 ALTER TABLE `runtime_instance` ENABLE KEYS */;

--
-- Table structure for table `schedule_run`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `schedule_run` (
  `id` varchar(36) NOT NULL,
  `task_id` bigint NOT NULL,
  `started_at` datetime(3) NOT NULL,
  `finished_at` datetime(3) DEFAULT NULL,
  `trigger_type` varchar(12) NOT NULL,
  `state` varchar(12) NOT NULL,
  `result` text,
  PRIMARY KEY (`id`),
  KEY `idx_schedule_run_history` (`task_id`,`started_at`,`id`),
  KEY `idx_schedule_run_state` (`state`,`started_at`),
  KEY `idx_schedule_run_cleanup` (`finished_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `schedule_run`
--

/*!40000 ALTER TABLE `schedule_run` DISABLE KEYS */;
/*!40000 ALTER TABLE `schedule_run` ENABLE KEYS */;

--
-- Table structure for table `scheduled_task`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `scheduled_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(120) NOT NULL COMMENT '任务名',
  `group_name` varchar(64) DEFAULT NULL COMMENT '分组名',
  `cron_expr` varchar(64) NOT NULL COMMENT 'cron 表达式',
  `host_id` bigint NOT NULL COMMENT '目标主机',
  `command` varchar(1000) NOT NULL COMMENT '执行的只读命令',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `created_by` varchar(64) NOT NULL,
  `last_run_at` datetime DEFAULT NULL,
  `last_success` tinyint DEFAULT NULL,
  `last_result` text,
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `active_run_id` varchar(36) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_enabled` (`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='定时任务';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `scheduled_task`
--

/*!40000 ALTER TABLE `scheduled_task` DISABLE KEYS */;
/*!40000 ALTER TABLE `scheduled_task` ENABLE KEYS */;

--
-- Table structure for table `script_library`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `script_library` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `group_name` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '分组名',
  `is_system` tinyint NOT NULL DEFAULT '0' COMMENT '1=内置脚本，不可改删',
  `script` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `owner_id` bigint DEFAULT NULL,
  `team_id` bigint DEFAULT NULL,
  `name_scope` varchar(32) COLLATE utf8mb4_unicode_ci GENERATED ALWAYS AS ((case when (`is_system` = 1) then _utf8mb4'builtin' when (`team_id` is not null) then concat(_utf8mb4't:',`team_id`) else concat(_utf8mb4'u:',coalesce(`owner_id`,0)) end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_script_library_scope_name` (`name_scope`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `script_library`
--

/*!40000 ALTER TABLE `script_library` DISABLE KEYS */;
/*!40000 ALTER TABLE `script_library` ENABLE KEYS */;

--
-- Table structure for table `security_alert`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `security_alert` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `operator` varchar(64) NOT NULL COMMENT '触发者用户名',
  `kind` varchar(32) NOT NULL COMMENT 'REPEATED_REJECT / HARD_BLOCK_PROBE',
  `detail` varchar(500) DEFAULT NULL,
  `hit_count` int NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_alert_operator_time` (`operator`,`created_at`),
  KEY `idx_alert_time` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='安全告警';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `security_alert`
--

/*!40000 ALTER TABLE `security_alert` DISABLE KEYS */;
/*!40000 ALTER TABLE `security_alert` ENABLE KEYS */;

--
-- Table structure for table `sys_config`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_config` (
  `config_key` varchar(64) COLLATE utf8mb4_general_ci NOT NULL,
  `config_value` varchar(2000) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `description` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `updated_at` datetime NOT NULL,
  PRIMARY KEY (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='系统设置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_config`
--

/*!40000 ALTER TABLE `sys_config` DISABLE KEYS */;
INSERT INTO `sys_config` (`config_key`, `config_value`, `description`, `updated_at`) VALUES ('system.logo_emoji','','留空使用内置品牌图标','2026-12-02 18:00:19'),('system.name','zOps · 智维 AI 服务器运维平台','系统名称，显示在登录页与侧栏','2026-12-02 18:00:19'),('system.short_name','智维','短名称，显示在侧栏 logo 位置','2026-12-02 18:00:19');
/*!40000 ALTER TABLE `sys_config` ENABLE KEYS */;

--
-- Table structure for table `sys_user`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '登录名，全局唯一',
  `password` varchar(100) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'BCrypt 哈希，不存明文',
  `nickname` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '显示名',
  `email` varchar(120) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '绑定邮箱',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1=启用 0=禁用 2=已删除（用户名保留）',
  `role` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'USER' COMMENT 'ADMIN=管理员 USER=普通用户',
  `max_permission_mode` varchar(24) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'auto' COMMENT '执行模式天花板；默认不限制，管理员按需收紧',
  `file_access` tinyint(1) NOT NULL DEFAULT '1' COMMENT '是否允许使用文件管理（浏览/上传/下载/压缩/解压）',
  `file_perms` varchar(128) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'list,upload,download,compress,extract' COMMENT '文件管理权限集，逗号分隔',
  `last_login_at` datetime DEFAULT NULL COMMENT '最后登录时间',
  `must_change_password` tinyint NOT NULL DEFAULT '0' COMMENT '1=管理员重置过密码，用户下次登录需自行修改',
  `pwd_version` int NOT NULL DEFAULT '0' COMMENT '密码版本号：改密/重置时递增，旧 JWT 全部作废',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `default_team_id` bigint DEFAULT NULL COMMENT '默认团队 ID',
  `team_selection_required` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sys_user_username` (`username`),
  UNIQUE KEY `uk_sys_user_email` (`email`),
  KEY `idx_user_team` (`default_team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='系统用户';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user`
--

/*!40000 ALTER TABLE `sys_user` DISABLE KEYS */;
/*!40000 ALTER TABLE `sys_user` ENABLE KEYS */;

--
-- Table structure for table `team`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '团队 ID',
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '团队名称',
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '团队描述',
  `owner_id` bigint NOT NULL COMMENT '创建者/所有者 ID',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `dissolved_at` datetime(3) DEFAULT NULL COMMENT '解散时间，NULL 表示有效团队',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_name` (`name`),
  KEY `idx_team_owner` (`owner_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team`
--

/*!40000 ALTER TABLE `team` DISABLE KEYS */;
/*!40000 ALTER TABLE `team` ENABLE KEYS */;

--
-- Table structure for table `team_approval`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_approval` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '审批 ID',
  `team_id` bigint NOT NULL COMMENT '所属团队',
  `applicant_id` bigint NOT NULL COMMENT '申请人用户 ID',
  `applicant_name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '申请人账号（冗余保存，成员退出后仍可追溯）',
  `host_id` bigint NOT NULL COMMENT '目标主机',
  `host_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '目标主机名（冗余，主机删除后仍可追溯）',
  `command` text COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '申请执行的具体命令',
  `reason` varchar(500) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '申请理由（执行原因）',
  `risk` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'MEDIUM' COMMENT 'LOW / MEDIUM / HIGH，由护栏判定',
  `risk_reason` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '风险判定依据（引用了护栏的哪条规则）',
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED/EXPIRED/CANCELED',
  `reviewer_id` bigint DEFAULT NULL COMMENT '审批人用户 ID',
  `reviewer_name` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '审批人账号',
  `reviewed_at` datetime DEFAULT NULL COMMENT '审批时间',
  `review_note` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '审批意见',
  `executed_at` datetime DEFAULT NULL COMMENT '实际执行时间',
  `exit_code` int DEFAULT NULL COMMENT '执行退出码',
  `exec_output` mediumtext COLLATE utf8mb4_unicode_ci COMMENT '执行输出（脱敏、截断后保存）',
  `exec_error` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '执行失败原因',
  `expires_at` datetime DEFAULT NULL COMMENT '审批截止时间，过期作废',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_approval_team_status` (`team_id`,`status`,`created_at`),
  KEY `idx_approval_applicant` (`applicant_id`,`created_at`),
  KEY `idx_approval_host` (`host_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队高危操作审批';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_approval`
--

/*!40000 ALTER TABLE `team_approval` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_approval` ENABLE KEYS */;

--
-- Table structure for table `team_approval_ai_policy`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_approval_ai_policy` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL COMMENT '所属团队 ID',
  `enabled` tinyint NOT NULL DEFAULT '0' COMMENT '是否启用自动化定时 AI 审批',
  `evaluation_mode` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'AI_WITH_POLICY' COMMENT 'AI_WITH_POLICY / RULE_ONLY',
  `action_mode` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'AUTO_APPROVE_AND_ESCALATE' COMMENT 'AUTO_APPROVE_AND_ESCALATE / ADVISORY_ONLY',
  `schedule_cron` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '0 */5 * * * *' COMMENT '定时巡检审批 Cron 表达式',
  `active_hours` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '0-24' COMMENT '自动放行生效时段（如 0-24、9-18、22-6）',
  `max_auto_risk` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'MEDIUM' COMMENT '允许自动放行的最高护栏风险等级：LOW / MEDIUM / HIGH',
  `policy_prompt` text COLLATE utf8mb4_unicode_ci COMMENT '组长与管理员的自然语言放行规定',
  `allow_patterns` text COLLATE utf8mb4_unicode_ci COMMENT '自动放行命令规则（每行一条）',
  `block_patterns` text COLLATE utf8mb4_unicode_ci COMMENT '强制暂停反馈组长的命令规则（每行一条）',
  `allowed_host_ids` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '限定自动放行的主机 ID 列表（逗号分隔，空=全部团队主机）',
  `auto_approve_vm_quota` tinyint NOT NULL DEFAULT '0' COMMENT '是否启用虚拟机额度申请 AI 自动审批',
  `vm_quota_rules` text COLLATE utf8mb4_unicode_ci COMMENT '虚拟机额度自动放行规定',
  `notify_on_auto_approve` tinyint NOT NULL DEFAULT '1' COMMENT 'AI 自动放行执行后是否通知组长',
  `notify_on_escalate` tinyint NOT NULL DEFAULT '1' COMMENT '发现问题暂停时是否立即通知组长反馈',
  `delegate_admin_id` bigint DEFAULT NULL COMMENT '授权配置该策略的团队管理员用户 ID',
  `delegate_admin_name` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '授权团队管理员账号',
  `last_run_at` datetime DEFAULT NULL COMMENT '上次定时/批量扫描时间',
  `last_run_summary` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '上次运行摘要',
  `total_auto_approved` int NOT NULL DEFAULT '0' COMMENT '累计 AI 自动放行次数',
  `total_escalated` int NOT NULL DEFAULT '0' COMMENT '累计暂停反馈组长次数',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `policy_revision` bigint NOT NULL DEFAULT '1',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_ai_policy_team` (`team_id`),
  KEY `idx_approval_ai_policy_enabled` (`enabled`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队审批中心 AI 自动审批与放行规定';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_approval_ai_policy`
--

/*!40000 ALTER TABLE `team_approval_ai_policy` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_approval_ai_policy` ENABLE KEYS */;

--
-- Table structure for table `team_approval_ai_review`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_approval_ai_review` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL COMMENT '所属团队 ID',
  `target_type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'COMMAND' COMMENT 'COMMAND / VM_QUOTA',
  `target_id` bigint NOT NULL COMMENT 'team_approval.id 或 team_vm_quota_request.id',
  `trigger_mode` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'MANUAL_EVAL' COMMENT 'MANUAL_EVAL / MANUAL_AUTO_APPROVE / SCHEDULED / BATCH_RUN',
  `decision` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'APPROVE / ESCALATE / REJECT',
  `action_taken` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'AUTO_APPROVED / ESCALATED_TO_LEADER / ADVISORY_ONLY / FAILED',
  `ai_risk` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'MEDIUM' COMMENT 'LOW / MEDIUM / HIGH / UNKNOWN',
  `matched_rule` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '命中的放行或拦截规定',
  `reason` varchar(1000) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'AI 评估依据或暂停反馈原因',
  `suggestion` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '给组长的处置建议或回滚提醒',
  `policy_version_at` datetime DEFAULT NULL COMMENT '评估时使用的策略更新时间',
  `operator_id` bigint DEFAULT NULL COMMENT '触发或代理审批的组长 ID',
  `operator_name` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '触发或代理审批的组长账号',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `policy_revision` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_approval_ai_review_team` (`team_id`,`created_at`),
  KEY `idx_approval_ai_review_target` (`target_type`,`target_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队审批中心 AI 审阅与反馈记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_approval_ai_review`
--

/*!40000 ALTER TABLE `team_approval_ai_review` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_approval_ai_review` ENABLE KEYS */;

--
-- Table structure for table `team_handoff`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_handoff` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL,
  `host_id` bigint NOT NULL,
  `host_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL,
  `sender_id` bigint NOT NULL,
  `sender_name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `recipient_id` bigint NOT NULL,
  `recipient_name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `session_id` bigint NOT NULL,
  `report_id` bigint NOT NULL,
  `root_cause` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `evidence_json` mediumtext COLLATE utf8mb4_unicode_ci NOT NULL,
  `next_step` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING',
  `created_at` datetime(3) NOT NULL,
  `accepted_at` datetime(3) DEFAULT NULL,
  `reviewed_at` datetime(3) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_team_handoff_time` (`team_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_handoff`
--

/*!40000 ALTER TABLE `team_handoff` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_handoff` ENABLE KEYS */;

--
-- Table structure for table `team_handoff_change`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_handoff_change` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handoff_id` bigint NOT NULL,
  `old_recipient_id` bigint NOT NULL,
  `old_recipient_name` varchar(64) NOT NULL,
  `old_status` varchar(16) NOT NULL,
  `old_accepted_at` datetime(3) DEFAULT NULL,
  `new_recipient_id` bigint DEFAULT NULL,
  `new_recipient_name` varchar(64) DEFAULT NULL,
  `operator_id` bigint DEFAULT NULL,
  `changed_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_handoff_change_history` (`handoff_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_handoff_change`
--

/*!40000 ALTER TABLE `team_handoff_change` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_handoff_change` ENABLE KEYS */;

--
-- Table structure for table `team_invitation`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_invitation` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '邀请 ID',
  `team_id` bigint NOT NULL COMMENT '团队 ID',
  `inviter_id` bigint NOT NULL COMMENT '邀请人用户 ID',
  `invitee_id` bigint NOT NULL COMMENT '被邀请人用户 ID',
  `role` enum('ADMIN','OPERATOR','READONLY') COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OPERATOR' COMMENT '加入后的角色',
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACCEPTED/REJECTED/CANCELED',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '邀请时间',
  `responded_at` datetime DEFAULT NULL COMMENT '接受/拒绝时间',
  `pending_slot` tinyint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'PENDING') then 1 else NULL end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_pending_invitation` (`team_id`,`invitee_id`,`pending_slot`),
  KEY `idx_invitation_invitee` (`invitee_id`,`status`),
  KEY `idx_invitation_team` (`team_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队邀请表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_invitation`
--

/*!40000 ALTER TABLE `team_invitation` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_invitation` ENABLE KEYS */;

--
-- Table structure for table `team_join_request`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_join_request` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `created_at` datetime(6) NOT NULL,
  `reviewed_by` bigint DEFAULT NULL,
  `reviewed_at` datetime(6) DEFAULT NULL,
  `pending_slot` tinyint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'PENDING') then 1 else NULL end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_team_join_pending` (`team_id`,`user_id`,`pending_slot`),
  KEY `idx_team_join_user` (`user_id`,`status`),
  KEY `idx_team_join_team` (`team_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_join_request`
--

/*!40000 ALTER TABLE `team_join_request` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_join_request` ENABLE KEYS */;

--
-- Table structure for table `team_member`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_member` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  `team_id` bigint NOT NULL COMMENT '团队 ID',
  `user_id` bigint NOT NULL COMMENT '用户 ID',
  `role` enum('ADMIN','OPERATOR','READONLY') COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OPERATOR' COMMENT '角色：管理员/运维/只读',
  `joined_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '加入时间',
  `invited_by` bigint DEFAULT NULL COMMENT '邀请人 ID',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_user` (`team_id`,`user_id`),
  KEY `idx_member_user` (`user_id`),
  KEY `idx_member_team` (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队成员表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_member`
--

/*!40000 ALTER TABLE `team_member` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_member` ENABLE KEYS */;

--
-- Table structure for table `team_vm_allocation`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_vm_allocation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL,
  `host_id` bigint NOT NULL,
  `vm_name` varchar(64) NOT NULL,
  `vm_uuid` varchar(64) DEFAULT NULL,
  `owner_user_id` bigint DEFAULT NULL,
  `owner_username` varchar(64) DEFAULT NULL,
  `vcpus` int NOT NULL DEFAULT '1',
  `memory_mb` int NOT NULL DEFAULT '512',
  `disk_gb` int NOT NULL DEFAULT '0',
  `state` varchar(16) NOT NULL DEFAULT 'ACTIVE',
  `assigned_by` varchar(64) DEFAULT NULL,
  `assigned_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_vm_alloc_host_vm` (`host_id`,`vm_name`),
  KEY `idx_team_vm_alloc_team_owner` (`team_id`,`owner_user_id`),
  KEY `idx_team_vm_alloc_state_updated` (`state`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_vm_allocation`
--

/*!40000 ALTER TABLE `team_vm_allocation` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_vm_allocation` ENABLE KEYS */;

--
-- Table structure for table `team_vm_quota`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_vm_quota` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `max_vms` int NOT NULL DEFAULT '0',
  `max_vcpus` int NOT NULL DEFAULT '0',
  `max_memory_mb` int NOT NULL DEFAULT '0',
  `max_disk_gb` int NOT NULL DEFAULT '0',
  `updated_by` varchar(64) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_vm_quota_member` (`team_id`,`user_id`),
  KEY `idx_team_vm_quota_team` (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_vm_quota`
--

/*!40000 ALTER TABLE `team_vm_quota` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_vm_quota` ENABLE KEYS */;

--
-- Table structure for table `team_vm_quota_request`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_vm_quota_request` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_id` bigint NOT NULL,
  `applicant_id` bigint NOT NULL,
  `applicant_name` varchar(64) NOT NULL,
  `current_vms` int NOT NULL DEFAULT '0',
  `current_vcpus` int NOT NULL DEFAULT '0',
  `current_memory_mb` int NOT NULL DEFAULT '0',
  `current_disk_gb` int NOT NULL DEFAULT '0',
  `requested_vms` int NOT NULL,
  `requested_vcpus` int NOT NULL,
  `requested_memory_mb` int NOT NULL,
  `requested_disk_gb` int NOT NULL,
  `reason` varchar(500) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `reviewer_id` bigint DEFAULT NULL,
  `reviewer_name` varchar(64) DEFAULT NULL,
  `reviewed_at` datetime DEFAULT NULL,
  `review_note` varchar(500) DEFAULT NULL,
  `expires_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_vm_qr_team_status` (`team_id`,`status`,`created_at`),
  KEY `idx_vm_qr_applicant` (`applicant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `team_vm_quota_request`
--

/*!40000 ALTER TABLE `team_vm_quota_request` DISABLE KEYS */;
/*!40000 ALTER TABLE `team_vm_quota_request` ENABLE KEYS */;

--
-- Table structure for table `terminal_recording`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `terminal_recording` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `session_id` varchar(64) NOT NULL COMMENT 'WebSocket 会话 id',
  `username` varchar(64) NOT NULL COMMENT '操作者',
  `host_id` bigint NOT NULL COMMENT '目标主机 id',
  `host_name` varchar(128) DEFAULT NULL,
  `client_ip` varchar(64) DEFAULT NULL COMMENT '来源 IP',
  `started_at` datetime NOT NULL,
  `ended_at` datetime DEFAULT NULL,
  `duration_ms` bigint NOT NULL DEFAULT '0',
  `size_bytes` bigint NOT NULL DEFAULT '0',
  `event_count` int NOT NULL DEFAULT '0',
  `cols` int NOT NULL DEFAULT '80',
  `term_rows` int NOT NULL DEFAULT '24' COMMENT '行数；rows 是 MySQL 保留字',
  `status` varchar(16) NOT NULL COMMENT 'RUNNING / COMPLETED / FORCE_CLOSED / TRUNCATED',
  `closed_by` varchar(64) DEFAULT NULL COMMENT '强制断开它的管理员',
  `file_path` varchar(255) NOT NULL COMMENT '相对录像目录的路径',
  PRIMARY KEY (`id`),
  KEY `idx_rec_time` (`started_at`),
  KEY `idx_rec_user_time` (`username`,`started_at`),
  KEY `idx_rec_host_time` (`host_id`,`started_at`),
  KEY `idx_rec_session` (`session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='终端会话录像索引';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `terminal_recording`
--

/*!40000 ALTER TABLE `terminal_recording` DISABLE KEYS */;
/*!40000 ALTER TABLE `terminal_recording` ENABLE KEYS */;

--
-- Table structure for table `upload_session`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `upload_session` (
  `id` varchar(36) NOT NULL,
  `owner_id` bigint NOT NULL,
  `purpose` varchar(24) NOT NULL COMMENT 'ATTACHMENT / FILE_TRANSFER',
  `file_name` varchar(200) NOT NULL,
  `file_size` bigint NOT NULL,
  `chunk_size` bigint NOT NULL,
  `total_chunks` int NOT NULL,
  `received_bitmap` varchar(8000) NOT NULL DEFAULT '' COMMENT '已收分片序号，逗号分隔',
  `target_host_id` bigint DEFAULT NULL,
  `remote_path` varchar(1024) DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'UPLOADING',
  `created_at` datetime(3) NOT NULL,
  `updated_at` datetime(3) NOT NULL,
  `expires_at` datetime(3) NOT NULL,
  `content_hash` varchar(64) DEFAULT NULL,
  `result_json` mediumtext,
  PRIMARY KEY (`id`),
  KEY `idx_upload_owner` (`owner_id`,`status`),
  KEY `idx_upload_expire` (`status`,`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `upload_session`
--

/*!40000 ALTER TABLE `upload_session` DISABLE KEYS */;
/*!40000 ALTER TABLE `upload_session` ENABLE KEYS */;

--
-- Table structure for table `user_avatar`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_avatar` (
  `user_id` bigint NOT NULL,
  `image_png` mediumblob NOT NULL,
  PRIMARY KEY (`user_id`),
  CONSTRAINT `fk_avatar_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_avatar`
--

/*!40000 ALTER TABLE `user_avatar` DISABLE KEYS */;
/*!40000 ALTER TABLE `user_avatar` ENABLE KEYS */;

--
-- Table structure for table `user_llm_usage`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_llm_usage` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `usage_date` date NOT NULL,
  `requests` int NOT NULL DEFAULT '0',
  `tokens` bigint NOT NULL DEFAULT '0',
  `updated_at` datetime(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_llm_usage_day` (`user_id`,`usage_date`),
  KEY `idx_user_llm_usage_date` (`usage_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_llm_usage`
--

/*!40000 ALTER TABLE `user_llm_usage` DISABLE KEYS */;
/*!40000 ALTER TABLE `user_llm_usage` ENABLE KEYS */;

--
-- Table structure for table `user_memory`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `content` varchar(200) NOT NULL COMMENT '一条偏好，单句',
  `category` varchar(32) NOT NULL DEFAULT 'HABIT' COMMENT 'ENV / STYLE / HABIT',
  `source_session_id` bigint DEFAULT NULL,
  `enabled` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL,
  `updated_at` datetime NOT NULL,
  `team_id` bigint DEFAULT NULL COMMENT '所属运维组，NULL 为个人画像',
  `host_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_user_memory` (`user_id`,`enabled`,`updated_at`),
  KEY `idx_user_memory_team` (`team_id`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户画像条目';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_memory`
--

/*!40000 ALTER TABLE `user_memory` DISABLE KEYS */;
/*!40000 ALTER TABLE `user_memory` ENABLE KEYS */;

--
-- Table structure for table `user_punishment`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_punishment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `operator` varchar(64) NOT NULL COMMENT '执行处罚的管理员',
  `kind` varchar(16) NOT NULL COMMENT 'BAN=封禁 / LIMIT=降权',
  `reason` varchar(500) DEFAULT NULL,
  `prev_value` varchar(64) DEFAULT NULL COMMENT '处罚前的状态，解除时恢复',
  `start_at` datetime NOT NULL,
  `expire_at` datetime DEFAULT NULL COMMENT '到期时间；NULL 表示永久',
  `active` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_punish_user` (`user_id`,`active`),
  KEY `idx_punish_expire` (`active`,`expire_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户封禁与处罚';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_punishment`
--

/*!40000 ALTER TABLE `user_punishment` DISABLE KEYS */;
/*!40000 ALTER TABLE `user_punishment` ENABLE KEYS */;

--
-- Table structure for table `vm_iso`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `vm_iso` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  `host_id` bigint NOT NULL COMMENT '所属主机',
  `name` varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '展示名称',
  `type` varchar(40) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '发行版标识，debian/ubuntu/centos 等',
  `source` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'server' COMMENT '来源：server / upload / download',
  `path` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '目标机上的绝对路径',
  `status` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'ready' COMMENT 'ready / transferring / failed / pending',
  `size_bytes` bigint NOT NULL DEFAULT '0' COMMENT '文件大小；0 表示尚未探测',
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '描述',
  `error` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '失败原因',
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '创建人',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_vm_iso_path` (`path`(700)),
  KEY `idx_vm_iso_host` (`host_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='虚拟机镜像库（记录 + 目标机路径）';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `vm_iso`
--

/*!40000 ALTER TABLE `vm_iso` DISABLE KEYS */;
/*!40000 ALTER TABLE `vm_iso` ENABLE KEYS */;

--
-- Table structure for table `vm_template`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `vm_template` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `xml` mediumtext COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_vm_template_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `vm_template`
--

/*!40000 ALTER TABLE `vm_template` DISABLE KEYS */;
/*!40000 ALTER TABLE `vm_template` ENABLE KEYS */;

--
-- Table structure for table `website`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `website` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '站点 ID',
  `host_id` bigint NOT NULL COMMENT '所属主机',
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '站点名（配置文件 aiops-{name}.conf）',
  `domains` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '域名，逗号分隔',
  `type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'static' COMMENT 'static 静态站点 / proxy 反向代理',
  `root_path` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '静态站点根目录（反代为 NULL）',
  `upstream` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '反代上游 host:port（静态为 NULL）',
  `port` int NOT NULL DEFAULT '80' COMMENT '监听端口',
  `ssl_enabled` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否已切到 HTTPS（自签证书）',
  `created_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '创建人账号',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_website_host_name` (`host_id`,`name`),
  KEY `idx_website_host` (`host_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台托管的 nginx 站点';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `website`
--

/*!40000 ALTER TABLE `website` DISABLE KEYS */;
/*!40000 ALTER TABLE `website` ENABLE KEYS */;

--
-- Table structure for table `workspace`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `workspace` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(64) NOT NULL,
  `owner_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_workspace_owner_name` (`owner_id`,`name`),
  KEY `idx_workspace_owner` (`owner_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `workspace`
--

/*!40000 ALTER TABLE `workspace` DISABLE KEYS */;
/*!40000 ALTER TABLE `workspace` ENABLE KEYS */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

-- Dump completed
