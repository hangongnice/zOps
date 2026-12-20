package com.aiops.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.Map;

/**
 * 启动时检查数据库表结构是否完整。
 *
 * <p>应用是 ddl-auto:none，Hibernate 每条 SELECT 都会带上实体映射的全部列。
 * 漏执行任一 sql/ 脚本，要等到有人用到那张表才报 500。这里在启动时就把缺的库对象
 * 连同对应的脚本编号一起报出来，并拒绝启动。
 *
 * <p>清单与 CI 的「关键表与关键列存在性断言」保持一致；新增迁移脚本时两边同步加。
 * 测试用的 H2 内存库由 Hibernate 自动建表，不需要检查，直接跳过。
 */
@Component
@org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
public class SchemaStartupCheck {

    private static final Logger log = LoggerFactory.getLogger(SchemaStartupCheck.class);

    /** 表 → 必须存在的列（空列表表示只检查表本身）。值里的编号是提示用的。 */
    static final Map<String, Required> REQUIRED = new LinkedHashMap<>();

    record Required(String script, List<String> columns) {}

    static {
        put("sys_user", "006/011/017/030/044/045/068/095",
            "email", "role", "last_login_at", "must_change_password", "pwd_version", "max_permission_mode", "file_access", "file_perms",
            "default_team_id", "team_selection_required");
        put("registration_invitation", "095", "code_hash", "code_suffix", "created_by", "created_at", "used_by", "used_at", "revoked_at");
        put("team_join_request", "095", "team_id", "user_id", "status", "created_at", "reviewed_by", "reviewed_at", "pending_slot");
        put("revoked_token", "049", "token_hash", "expires_at");
        // 056 新增资产字段，但 002/009 的 password_enc / created_by 不能因为清单重写而漏检。
        // 069 新增 team_id：企业版共享主机。
        put("host", "002/009/056/069/114/124", "name", "host", "port", "username", "password_enc",
            "os_desc", "host_key_type", "host_key_fp", "note", "created_by", "created_at", "updated_at",
            "env", "room", "tags", "owner", "spec_cpu", "spec_mem_mb", "spec_disk_gb",
            "expire_at", "status", "last_check_at", "last_check_error", "team_id", "probe_failures", "auth_type", "private_key_enc", "passphrase_enc", "ssh_verified_at", "ssh_verified_config");
        put("host_metric", "057/066/086", "host_id", "collected_at", "cpu_pct", "mem_pct",
            "disk_pct", "load1", "net_rx_bytes", "net_tx_bytes",
            "load5", "load15", "mem_total_bytes", "mem_used_bytes", "mem_available_bytes",
            "swap_total_bytes", "swap_used_bytes", "disk_total_bytes", "disk_used_bytes",
            "cpu_model", "cpu_cores", "disk_read_bytes", "disk_write_bytes", "disk_reads", "disk_writes",
            "net_json", "disk_json");
        put("alert_diagnosis", "100", "user_id", "alert_id", "status", "session_id", "summary");
        put("alert_rule", "058", "name", "metric", "comparator", "threshold", "duration_count",
            "level", "scope", "target_ids", "enabled", "created_by", "created_at", "updated_at");
        put("ops_alert", "058/060/088", "rule_id", "rule_name", "host_id", "host_name", "metric",
            "value", "threshold", "level", "status", "fire_count", "first_at", "last_at",
            "resolved_at", "ack_by", "ack_at", "note", "active_slot", "alert_scope", "scope_owner_id", "scope_team_id");
        put("db_instance", "059", "name", "host_id", "engine", "port", "db_user",
            "password_enc", "note", "created_by", "created_at");
        put("db_catalog", "061", "instance_id", "db_name", "description", "created_at");
        put("file_share", "076", "host_id", "kind", "name", "path", "readonly", "account",
            "created_by", "created_at");
        put("runtime_instance", "075", "host_id", "name", "type", "version", "path",
            "created_by", "created_at");
        put("script_library", "062/083/115", "name_scope", "team_id", "owner_id", "name", "description", "group_name", "is_system",
            "script", "created_by", "created_at", "updated_at");
        put("vm_template", "063", "name", "description", "xml", "created_by", "created_at");
        put("vm_iso", "080/127", "host_id", "name", "type", "source", "path", "status",
            "size_bytes", "description", "error", "created_by", "created_at");
        // 081/082：文件管理页的备注与收藏夹。漏执行时文件管理页加载即 500。
        put("file_remark", "081", "host_id", "path", "remark", "updated_by", "updated_at");
        put("file_favorite", "082", "username", "host_id", "path", "name", "created_at");
        put("website", "077", "host_id", "name", "domains", "type", "root_path", "upstream",
            "port", "ssl_enabled", "created_by", "created_at");
        put("compose_template", "064/115", "name_scope", "team_id", "owner_id", "name", "description", "content", "created_by", "created_at", "updated_at");
        put("container_record", "078", "host_id", "name", "image", "ports", "volumes", "env",
            "created_by", "created_at", "note");
        // 079 补 UA / 设备 / 归属地：漏执行时登录写入会 Unknown column 直接 500，
        // 而这是「登录即全站不可用」的级别，必须进自检。
        put("login_log", "065/079", "username", "ip", "user_agent", "ua_name", "address",
            "success", "reason", "created_at");
        put("agent_session", "016/018/039/046/097", "task_mode", "collab_mode", "active_expert_key", "workspace_id", "message_format", "next_message_seq");
        put("agent_message", "097", "session_id", "seq", "role", "message_json");
        put("workspace", "046", "name", "owner_id", "created_at", "updated_at");
        put("command_audit", "002/035/070/090", "source", "prev_hash", "entry_hash", "team_id", "hash_version");
        put("deploy_grant", "017/034", "scope", "host_ids");
        put("inspection_policy", "026/048", "created_by", "creation_key", "creation_fingerprint");
        put("inspection_run", "026/040/042", "problem_key", "recovery_pending");
        put("mail_outbox", "096", "source_type", "source_id", "source_host_id", "source_team_id", "source_host_owner", "cancel_reason", "user_id", "event_type", "subject_enc", "body_enc", "status", "attempts", "next_attempt_at", "created_at", "finished_at");
        put("fault_memory", "027/038/051/092/101", "owner_id", "verified", "verification_note", "team_id",
            "applicability", "learning_steps", "evidence", "revision", "row_version");
        put("memory_event", "101", "memory_id", "user_id", "team_id", "session_id", "revision", "action", "note", "snapshot", "event_key", "created_at");
        put("user_memory", "027/092/102", "team_id", "host_id");
        put("security_alert", "029");
        put("user_punishment", "031");
        put("team_announcement","128","team_id","author_id","fingerprint","title","content","required_ack","created_at","revoked_at","revoked_by","request_id");
        put("team_announcement_recipient","128","post_id","user_id","member_id","opened_at","confirmed_at");
        put("notification", "096/128", "event_code","ref_type","ref_id","actor_user_id", "content_format", "announcement_id", "team_id", "scope");
        put("team", "067/089", "name", "description", "owner_id", "created_at", "updated_at", "dissolved_at");
        put("team_member", "067", "team_id", "user_id", "role", "joined_at", "invited_by");
        put("team_invitation", "073/087", "team_id", "inviter_id", "invitee_id", "role",
            "status", "created_at", "responded_at", "pending_slot");
        put("distributed_task_lease", "118", "lease_key", "owner_id", "lease_until", "fencing_token", "updated_at");
        put("audit_chain_head", "118", "scope_key", "last_audit_id", "last_hash", "updated_at");
        put("kube_cluster", "120", "version", "owner_id", "team_id", "name", "scope_name", "endpoint",
            "token_enc", "ca_pem", "policy", "node_read", "write_allowed", "logs_allowed", "active", "binding");
        put("kube_scale", "120", "cluster_id", "actor_id", "request_key", "namespace", "name", "uid",
            "resource_version", "binding", "original_replicas", "desired", "observed_replicas", "previous_id",
            "reason", "operator_name", "approver", "status", "detail", "created_at", "accepted_at", "accepted_generation");
        put("kube_case_record", "120", "cluster_id", "actor_id", "request_key", "namespace", "name", "kind",
            "uid", "window_start", "binding", "session_id");
        put("kube_evidence", "120", "case_id", "fingerprint", "kind", "name", "uid", "source_label", "sampled_at", "evidence_text");
        put("kube_workload", "122", "cluster_id", "actor_id", "request_key", "binding", "namespace", "name", "kind",
            "draft", "marker", "resource_uid", "status", "detail", "operator", "approver", "created_at", "accepted_at");
        put("website_template", "123", "owner_id", "name", "remark", "html", "updated_at");
        put("team_work_change", "125", "team_id", "host_id", "alert_id", "owner_id", "state", "revision", "updated_at");
        put("team_work_event", "125", "change_id", "kind", "actor_id", "ref_id", "audit_id", "created_at");
        put("k3s_install_job", "121/126", "controller_id", "plan_hash", "network_version", "network_mode", "join_endpoint", "tls_sans");
        put("k3s_install_node", "121/126", "host_id", "address", "interface_name", "external_address", "external_source", "network_state");
        put("team_knowledge_proposal", "125", "team_id", "change_id", "previous_id", "author_id", "state", "reviewer_id", "memory_id");
        put("team_handoff_change", "115", "handoff_id", "old_recipient_id", "old_recipient_name", "old_status", "old_accepted_at", "new_recipient_id", "new_recipient_name", "operator_id", "changed_at");
        put("team_handoff", "091", "team_id", "host_id", "host_name", "sender_id", "sender_name",
            "recipient_id", "recipient_name", "session_id", "report_id", "root_cause", "evidence_json",
            "next_step", "status", "created_at", "accepted_at", "reviewed_at");
        // 074 之前漏登记：漏执行时应用能正常启动，直到有人打开审批中心才报 SQL 错误
        put("team_approval", "074", "team_id", "applicant_id", "applicant_name", "host_id",
            "host_name", "command", "reason", "risk", "status", "created_at");
        put("resource_lock", "072", "resource_type", "resource_id", "user_id", "username",
            "action", "locked_at", "expires_at");
        put("scheduled_task", "022/084/117", "group_name", "active_run_id");
        put("schedule_run", "117", "task_id", "started_at", "finished_at", "trigger_type", "state", "result");
        put("batch_host_result", "004/117", "batch_id", "host_id", "run_state");
        put("release_project", "106", "scope_key", "kind");
        put("release_target", "106", "host_binding", "last_good");
        put("release_package", "106", "digest", "size_bytes", "available");
        put("release_run", "106", "scheduled_ms", "active_target", "recovery");
        put("release_review", "107", "immediate_request", "reviewer_id", "reviewed_ms");
        put("release_website_cluster", "108", "project_id", "group_id", "gateway_binding", "gateway_slot",
            "listen_port", "node_port", "domain", "current_request", "active_request");
        put("release_website_request", "108", "cluster_id", "package_id", "operation", "status", "request_hash",
            "actor_id", "reviewer_id", "updated_ms");
        put("release_website_node", "108", "request_id", "target_id", "host_id", "address", "health_path", "run_id",
            "status", "cleanup_request", "cleanup_due", "relay_removed");
        put("terminal_recording", "033");
        put("agent_session_event", "037", "session_id", "event_type", "payload");
        put("remediation_task", "037", "session_id", "report_id", "stage");
        put("upload_session", "054/055", "content_hash", "result_json", "owner_id", "purpose", "file_name", "file_size",
            "chunk_size", "total_chunks", "received_bitmap", "status", "created_at", "updated_at", "expires_at");
        put("agent_attachment", "054/055", "upload_id", "owner_id", "file_name", "content_type", "size",
            "stored_path", "char_count", "page_count", "parse_status", "created_at");
        put("message_gateway_channel", "103/110", "owner_id", "provider", "app_id", "allowed_sender",
            "enabled", "generation", "status", "transport_mode", "notify_events");
        put("message_gateway_delivery", "116", "owner_id", "channel_id", "generation", "provider", "recipient", "category",
            "event_key", "host_id", "approval_id", "content", "state", "reason", "attempts", "created_ms", "updated_ms", "next_ms", "expires_ms");
        put("message_gateway_message", "103/110", "channel_id", "event_key", "generation", "inbound_id",
            "sender", "thread_id", "text_data", "state", "created_ms", "updated_ms", "media_json", "urgent");
        put("message_gateway_thread", "110", "channel_id", "generation", "sender", "thread_id",
            "agent_session_id", "host_id", "group_id", "task_mode", "last_alert_id", "last_alert_host_id",
            "last_alert_summary", "last_alert_ms", "updated_ms");
        put("full_auto_access_request", "111", "user_id", "username", "reason", "requested_hours",
            "status", "reviewer_id", "reviewer_name", "review_note", "reviewed_at", "expires_at",
            "created_at", "updated_at");
        put("team_approval_ai_policy", "112/113", "policy_revision", "team_id", "enabled", "evaluation_mode", "action_mode",
            "schedule_cron", "active_hours", "max_auto_risk", "policy_prompt", "allow_patterns",
            "block_patterns", "allowed_host_ids", "auto_approve_vm_quota", "vm_quota_rules",
            "notify_on_auto_approve", "notify_on_escalate", "delegate_admin_id", "delegate_admin_name",
            "last_run_at", "last_run_summary", "total_auto_approved", "total_escalated",
            "created_at", "updated_at");
        put("team_approval_ai_review", "112/113", "policy_revision", "team_id", "target_type", "target_id", "trigger_mode",
            "decision", "action_taken", "ai_risk", "matched_rule", "reason", "suggestion",
            "policy_version_at", "operator_id", "operator_name", "created_at");
    }

    private static void put(String table, String script, String... columns) {
        REQUIRED.put(table, new Required(script, List.of(columns)));
    }

    private final DataSource dataSource;

    public SchemaStartupCheck(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void check() {
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            if (meta.getURL() != null && meta.getURL().startsWith("jdbc:h2:")) {
                return;
            }
            List<String> missing = findMissing(conn);
            if (!missing.isEmpty()) {
                String msg = "数据库表结构不完整，有 sql/ 脚本没执行：\n  " + String.join("\n  ", missing)
                    + "\n请按编号顺序补执行对应脚本后再启动（脚本可重复执行）。";
                log.error(msg);
                throw new IllegalStateException(msg);
            }
            log.info("数据库表结构检查通过（{} 张关键表）", REQUIRED.size());
        } catch (SQLException e) {
            // 无法确认结构完整性时禁止对外进入可用状态。
            throw new IllegalStateException("无法校验数据库结构，拒绝启动", e);
        }
    }

    List<String> findMissing(Connection conn) throws SQLException {
        var schema = new SchemaSnapshot(conn);
        List<String> missing = new ArrayList<>();
        for (var entry : REQUIRED.entrySet()) {
            String table = entry.getKey();
            Required req = entry.getValue();
            if (!schema.exists(table, null)) {
                missing.add("缺表 " + table + "（脚本 " + req.script() + "）");
                continue;
            }
            for (String col : req.columns()) {
                if (!schema.exists(table, col)) {
                    missing.add("缺列 " + table + "." + col + "（脚本 " + req.script() + "）");
                }
            }
        }
        if (schema.exists("inspection_policy", "created_by")
                && schema.exists("inspection_policy", "creation_key")) {
            schema.requireIndex(missing, "inspection_policy", "048",
                "uk_inspection_policy_owner_request", true, "created_by", "creation_key");
        }
        // 056—060 的关键索引：列齐了但索引漏建时，性能与并发兜底都会失效。
        schema.requireIndex(missing, "host", "056",
            "idx_host_env_status", false, "env", "status");
        schema.requireIndex(missing, "host_metric", "057",
            "idx_host_metric_time", false, "host_id", "collected_at");
        schema.requireIndex(missing, "host_metric", "098",
            "idx_host_metric_cleanup_time", false, "collected_at");
        schema.requireIndex(missing, "alert_rule", "058",
            "idx_alert_rule_enabled", false, "enabled", "metric");
        schema.requireIndex(missing, "ops_alert", "058",
            "idx_alert_status", false, "status", "last_at");
        schema.requireIndex(missing, "ops_alert", "058",
            "idx_alert_rule_host", false, "rule_id", "host_id", "status");
        if (schema.exists("ops_alert", "active_slot")) {
            schema.requireIndex(missing, "ops_alert", "060",
                "uq_ops_alert_active", true, "rule_id", "host_id", "active_slot");
        }
        schema.requireIndex(missing, "db_instance", "059",
            "idx_db_instance_host", false, "host_id");
        schema.requireIndex(missing, "db_instance", "059",
            "idx_db_instance_owner", false, "created_by");
        // 075 的唯一索引是「同主机实例名不重复」的最后一道兜底（应用层先查后写有竞态）
        schema.requireIndex(missing, "runtime_instance", "075",
            "uk_runtime_instance_name", true, "host_id", "name");
        // 080：镜像路径唯一 + 按主机列镜像
        schema.requireIndex(missing, "vm_iso", "127",
            "uk_vm_iso_host_path", true, "host_id", "path");
        schema.requireIndex(missing, "vm_iso", "080",
            "idx_vm_iso_host", false, "host_id", "created_at");
        // 081/082：备注按主机唯一、收藏按「人 + 主机 + 路径」唯一，同样靠唯一键兜住并发
        schema.requireIndex(missing, "file_remark", "081",
            "uk_file_remark_path", true, "host_id", "path");
        schema.requireIndex(missing, "file_favorite", "082",
            "uk_file_favorite_path", true, "username", "host_id", "path");
        schema.requireIndex(missing, "file_favorite", "082",
            "idx_file_favorite_user", false, "username", "host_id", "created_at");
        // 企业版 067—072 的索引：团队唯一性、主机/审计/通知的团队筛选、锁过期清理。
        schema.requireIndex(missing, "team", "067",
            "uk_team_name", true, "name");
        schema.requireIndex(missing, "script_library", "115", "uq_script_library_scope_name", true, "name_scope", "name");
        schema.requireIndex(missing, "compose_template", "115", "uq_compose_template_scope_name", true, "name_scope", "name");
        schema.requireIndex(missing, "team_member", "067",
            "uk_team_user", true, "team_id", "user_id");
        schema.requireIndex(missing, "team_invitation", "087",
            "uk_pending_invitation", true, "team_id", "invitee_id", "pending_slot");
        schema.requireIndex(missing, "team_work_change", "125", "uq_work_alert", true, "alert_id");
        schema.requireIndex(missing, "team_work_event", "125", "uq_work_audit", true, "audit_id");
        schema.requireIndex(missing, "team_work_event", "125", "uq_work_ref", true, "kind", "ref_id");
        schema.requireIndex(missing, "team_knowledge_proposal", "125", "uq_proposal_previous", true, "previous_id");
        schema.requireIndex(missing, "team_handoff", "091",
            "idx_team_handoff_time", false, "team_id", "created_at");
        schema.requireIndex(missing, "fault_memory", "092",
            "idx_fault_memory_team", false, "team_id", "updated_at");
        schema.requireIndex(missing, "user_memory", "092",
            "idx_user_memory_team", false, "team_id", "updated_at");
        schema.requireIndex(missing, "host", "069",
            "idx_host_team", false, "team_id");
        schema.requireIndex(missing, "command_audit", "070",
            "idx_audit_team", false, "team_id");
        schema.requireIndex(missing, "notification", "071",
            "idx_notification_team", false, "team_id");
        schema.requireIndex(missing, "resource_lock", "072",
            "uk_resource", true, "resource_type", "resource_id");
        schema.requireIndex(missing, "resource_lock", "072",
            "idx_lock_expires", false, "expires_at");
        return missing;
    }

    /** 只读当前库的实体表，避免逐列 JDBC 查询和下划线被解释为单字符通配符。 */
    private static final class SchemaSnapshot {
        private record IndexKey(String table, String name) {}
        private record Index(boolean unique, Map<Integer, String> columns) {}
        private final Map<String, Set<String>> tables = new HashMap<>();
        private final Map<IndexKey, Index> indexes = new HashMap<>();

        SchemaSnapshot(Connection connection) throws SQLException {
            boolean h2 = "H2".equals(connection.getMetaData().getDatabaseProductName());
            String scope = h2 ? "CURRENT_SCHEMA" : "DATABASE()";
            String physical = "SELECT table_name FROM information_schema.tables WHERE table_type='BASE TABLE' AND table_schema=" + scope;
            String columns = "SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=" + scope;
            String keys = h2
                ? "SELECT table_name,index_name,is_unique,ordinal_position,column_name FROM information_schema.index_columns WHERE table_schema=CURRENT_SCHEMA"
                : "SELECT table_name,index_name,non_unique=0,seq_in_index,column_name FROM information_schema.statistics WHERE table_schema=DATABASE()";
            try (var statement = connection.createStatement()) {
                try (var rs = statement.executeQuery(physical)) {
                    while (rs.next()) tables.put(rs.getString(1), new TreeSet<>(String.CASE_INSENSITIVE_ORDER));
                }
                try (var rs = statement.executeQuery(columns)) {
                    while (rs.next()) {
                        var names = tables.get(rs.getString(1));
                        if (names != null) names.add(rs.getString(2));
                    }
                }
                try (var rs = statement.executeQuery(keys)) {
                    while (rs.next()) {
                        var key = new IndexKey(rs.getString(1), rs.getString(2).toLowerCase(java.util.Locale.ROOT));
                        boolean unique = rs.getBoolean(3);
                        indexes.computeIfAbsent(key, k -> new Index(unique, new TreeMap<>()))
                            .columns().put(rs.getInt(4), rs.getString(5));
                    }
                }
            }
        }

        boolean exists(String table, String column) {
            var columns = tables.get(table);
            return columns != null && (column == null || columns.contains(column));
        }

        void requireIndex(List<String> missing, String table, String script, String name,
                          boolean unique, String... expected) {
            if (!tables.containsKey(table)) return;
            var index = indexes.get(new IndexKey(table, name.toLowerCase(java.util.Locale.ROOT)));
            boolean match = index != null && (!unique || index.unique()) && index.columns().size() == expected.length;
            for (int i = 0; match && i < expected.length; i++) {
                match = expected[i].equalsIgnoreCase(index.columns().get(i + 1));
            }
            if (!match) missing.add("缺少索引 " + table + "." + name
                + "(" + String.join(",", expected) + ")（脚本 " + script + "）");
        }
    }
}
